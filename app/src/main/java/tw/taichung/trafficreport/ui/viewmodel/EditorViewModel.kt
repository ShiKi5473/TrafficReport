package tw.taichung.trafficreport.ui.viewmodel

import android.graphics.RectF
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tw.taichung.trafficreport.TrafficReportApp
import tw.taichung.trafficreport.data.model.CaseStatus
import tw.taichung.trafficreport.data.model.ExtractedTimestamp
import tw.taichung.trafficreport.data.model.GpsTrackPoint
import tw.taichung.trafficreport.data.model.PlateCandidate
import tw.taichung.trafficreport.data.model.ReportCase
import tw.taichung.trafficreport.data.model.ReporterProfile
import tw.taichung.trafficreport.data.model.StructuredTaichungAddress
import tw.taichung.trafficreport.engine.dashcam.DashcamAnalyzer
import tw.taichung.trafficreport.engine.dashcam.Mp4GpsExtractor
import tw.taichung.trafficreport.engine.dashcam.NmeaParser
import tw.taichung.trafficreport.engine.geo.TaichungAddressParser
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

data class EditorUiState(
    val reportCase: ReportCase = ReportCase(),
    val profile: ReporterProfile = ReporterProfile(),
    val totalPackageBytes: Long = 0L,
    val isLoading: Boolean = true,
    val isAnalyzing: Boolean = false,
    val analyzeStage: String = "",
    val isTrimming: Boolean = false,
    val trimProgress: Float = 0f,
    val isGeocoding: Boolean = false,
    val isRunningCropOcr: Boolean = false,
    val gpsTrack: List<GpsTrackPoint> = emptyList(),
    val plateCandidates: List<PlateCandidate> = emptyList(),
    val diagnosticLogs: List<String> = emptyList(),
    val isInTaichungWarning: Boolean = false,
    val bannerMessage: String? = null
)

class EditorViewModel(
    private val app: TrafficReportApp,
    private val caseId: Long
) : ViewModel() {

    private val _uiState = MutableStateFlow(EditorUiState())
    val uiState: StateFlow<EditorUiState> = _uiState.asStateFlow()

    private val dateFmt = DateTimeFormatter.ofPattern("yyyy-MM-dd")
    private val hhmmFmt = DateTimeFormatter.ofPattern("HHmm")

    // Single-consumer conflated save queue guarantees ordered Room persistence with no write storms
    private val saveChannel = Channel<ReportCase>(Channel.CONFLATED)
    @Volatile
    private var lastDirtyCase: ReportCase? = null
    private var analysisJob: Job? = null
    private var syncJob: Job? = null
    private var geocodeJob: Job? = null

    init {
        // Serialized persistence consumer
        viewModelScope.launch {
            for (pending in saveChannel) {
                delay(150L) // gentle coalescing for fast typing
                val latest = saveChannel.tryReceive().getOrNull() ?: pending
                runCatching { app.repository.saveCase(latest) }
                if (lastDirtyCase === latest) lastDirtyCase = null
            }
        }

        // Observe external Room updates (e.g. PortalWebViewScreen marking case SUBMITTED + case number)
        viewModelScope.launch {
            app.repository.observeCaseById(caseId).collect { dbCase ->
                if (dbCase != null && !_uiState.value.isLoading) {
                    _uiState.update { st ->
                        val cur = st.reportCase
                        if (cur.status != dbCase.status ||
                            cur.portalCaseNumber != dbCase.portalCaseNumber ||
                            cur.portalQueryPassword != dbCase.portalQueryPassword
                        ) {
                            st.copy(
                                reportCase = cur.copy(
                                    status = dbCase.status,
                                    portalCaseNumber = dbCase.portalCaseNumber,
                                    portalQueryPassword = dbCase.portalQueryPassword
                                )
                            )
                        } else {
                            st
                        }
                    }
                }
            }
        }

        viewModelScope.launch {
            val profile = app.profileStore.getProfileOnce()
            val loaded = app.repository.getCaseById(caseId) ?: ReportCase(id = caseId)
            val totalBytes = withContext(Dispatchers.IO) {
                app.evidencePackager.calculateTotalPackageBytes(
                    videoPath = loaded.exportedVideoPath,
                    snapshotPaths = loaded.snapshotPaths,
                    sourceVideoUri = loaded.sourceVideoUri,
                    extraVideoPaths = loaded.extraVideoPaths
                )
            }
            _uiState.update {
                it.copy(
                    reportCase = loaded,
                    profile = profile,
                    totalPackageBytes = totalBytes,
                    isLoading = false
                )
            }
            if (loaded.sourceVideoUri.isNotBlank() && loaded.videoDurationMs == 0L) {
                runAutoAnalysis()
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        saveChannel.close()
        val pending = lastDirtyCase
        if (pending != null) {
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                runCatching { app.repository.saveCase(pending) }
            }
        }
    }

    fun dismissBanner() {
        _uiState.update { it.copy(bannerMessage = null) }
    }

    fun updateCase(transform: (ReportCase) -> ReportCase) {
        val nextState = _uiState.updateAndGet { st ->
            st.copy(reportCase = transform(st.reportCase))
        }
        lastDirtyCase = nextState.reportCase
        saveChannel.trySend(nextState.reportCase)
    }

    private fun refreshTotalPackageBytes() {
        val cur = _uiState.value.reportCase
        viewModelScope.launch(Dispatchers.IO) {
            val bytes = app.evidencePackager.calculateTotalPackageBytes(
                videoPath = cur.exportedVideoPath,
                snapshotPaths = cur.snapshotPaths,
                sourceVideoUri = cur.sourceVideoUri,
                extraVideoPaths = cur.extraVideoPaths
            )
            _uiState.update { it.copy(totalPackageBytes = bytes) }
        }
    }

    fun attachNewVideo(uri: Uri) {
        analysisJob?.cancel()
        syncJob?.cancel()
        viewModelScope.launch {
            val name = withContext(Dispatchers.IO) {
                app.dashcamAnalyzer.queryDisplayName(uri)
            }
            updateCase {
                it.copy(
                    sourceVideoUri = uri.toString(),
                    sourceVideoName = name,
                    videoDurationMs = 0L,
                    violationAnchorMs = 0L,
                    trimStartMs = 0L,
                    trimEndMs = 0L,
                    exportedVideoPath = "",
                    exportedVideoSizeBytes = 0L
                )
            }
            refreshTotalPackageBytes()
            runAutoAnalysis()
        }
    }

    fun runAutoAnalysis(anchorOverrideMs: Long? = null) {
        val current = _uiState.value.reportCase
        if (current.sourceVideoUri.isBlank()) return
        val videoUri = Uri.parse(current.sourceVideoUri)
        // First analysis of a video handed over with a position: its coordinate belongs to that position
        val handedOver = current.videoDurationMs == 0L && current.violationAnchorMs > 0L && anchorOverrideMs == null
        val knownCoordinate = if (handedOver && current.latitude != null && current.longitude != null) {
            GpsTrackPoint(current.violationAnchorMs, current.latitude, current.longitude, source = current.gpsSource)
        } else {
            null
        }

        analysisJob?.cancel()
        analysisJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isAnalyzing = true,
                    analyzeStage = "啟動行車記錄器全自動解析..."
                )
            }
            try {
                val result = app.dashcamAnalyzer.analyze(
                    videoUri = videoUri,
                    displayName = current.sourceVideoName,
                    anchorMs = anchorOverrideMs ?: current.violationAnchorMs.takeIf { it > 0L },
                    knownCoordinate = knownCoordinate,
                    onStageUpdate = { stage ->
                        _uiState.update { it.copy(analyzeStage = stage) }
                    }
                )

                val profile = _uiState.value.profile
                val padMs = profile.defaultTrimPaddingSeconds * 1000L
                val duration = result.durationMs
                val topPlate = result.plateCandidates.firstOrNull()
                val addr = result.address

                updateCase { old ->
                    val anchor = DashcamAnalyzer.resolveAnchorMs(
                        duration,
                        anchorOverrideMs ?: old.violationAnchorMs.takeIf { it > 0L }
                    )

                    val (nextStart, nextEnd) = if (duration <= 0L) {
                        old.trimStartMs to old.trimEndMs
                    } else {
                        val maxEnd = duration.coerceAtLeast(1000L)
                        if (old.trimEndMs > old.trimStartMs && old.trimEndMs <= maxEnd) {
                            old.trimStartMs.coerceIn(0L, (maxEnd - 1000L).coerceAtLeast(0L)) to
                                old.trimEndMs.coerceIn(1000L, maxEnd)
                        } else {
                            val s = (anchor - padMs).coerceAtLeast(0L)
                            val e = (anchor + padMs).coerceAtMost(maxEnd).coerceAtLeast((s + 1000L).coerceAtMost(maxEnd))
                            s to e
                        }
                    }

                    val ts = result.extractedTimestamp?.dateTime
                    val nextDate = if (old.violationDate.isBlank() && ts != null) ts.format(dateFmt) else old.violationDate
                    val nextTime = if (old.violationTimeHHmm.isBlank() && ts != null) ts.format(hhmmFmt) else old.violationTimeHHmm
                    val nextSec = if (old.violationTimeHHmm.isBlank() && ts != null) ts.second else old.violationSecond
                    val nextTsSource = if (old.violationTimeHHmm.isBlank() && ts != null) result.extractedTimestamp.source else old.timestampSource

                    val nextP1 = if (old.platePart1.isBlank() && topPlate != null) topPlate.part1 else old.platePart1
                    val nextP2 = if (old.platePart2.isBlank() && topPlate != null) topPlate.part2 else old.platePart2
                    val nextVType = if (old.platePart1.isBlank() && topPlate != null) topPlate.inferredVehicleType else old.vehicleType

                    old.copy(
                        videoDurationMs = duration,
                        violationAnchorMs = anchor,
                        trimStartMs = nextStart,
                        trimEndMs = nextEnd,
                        violationDate = nextDate,
                        violationTimeHHmm = nextTime,
                        violationSecond = nextSec,
                        timestampSource = nextTsSource,
                        platePart1 = nextP1,
                        platePart2 = nextP2,
                        vehicleType = nextVType,
                        latitude = result.primaryCoordinate?.latitude ?: old.latitude,
                        longitude = result.primaryCoordinate?.longitude ?: old.longitude,
                        gpsSource = result.primaryCoordinate?.source ?: old.gpsSource,
                        district = if (old.district.isBlank() && addr != null) addr.district else old.district,
                        road = if (old.road.isBlank() && addr != null) addr.road else old.road,
                        lane = if (old.lane.isBlank() && addr != null) addr.lane else old.lane,
                        alley = if (old.alley.isBlank() && addr != null) addr.alley else old.alley,
                        number = if (old.number.isBlank() && addr != null) addr.number else old.number,
                        subNumber = if (old.subNumber.isBlank() && addr != null) addr.subNumber else old.subNumber,
                        kilometer = if (old.kilometer.isBlank() && addr != null) addr.kilometer else old.kilometer,
                        crossRoad = if (old.crossRoad.isBlank() && addr != null) addr.crossRoad else old.crossRoad,
                        locationNote = if (old.locationNote.isBlank() && addr != null) addr.locationNote else old.locationNote
                    )
                }

                val summaryParts = buildList {
                    if (result.extractedTimestamp != null) add("時間✓")
                    if (result.primaryCoordinate != null) add("GPS✓")
                    if (result.plateCandidates.isNotEmpty()) add("車牌 ${result.plateCandidates.size} 組✓")
                }

                _uiState.update {
                    it.copy(
                        isAnalyzing = false,
                        analyzeStage = "",
                        gpsTrack = result.gpsTrack,
                        plateCandidates = result.plateCandidates,
                        diagnosticLogs = result.diagnosticLogs,
                        isInTaichungWarning = addr != null && !addr.isInTaichung,
                        bannerMessage = if (summaryParts.isNotEmpty()) {
                            "自動解析完成：${summaryParts.joinToString(" · ")}"
                        } else {
                            "解析完成，可點選畫面框選車牌或手動微調欄位"
                        }
                    )
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                _uiState.update {
                    it.copy(
                        isAnalyzing = false,
                        analyzeStage = "",
                        bannerMessage = "自動解析遇到問題：${e.message ?: "請檢查檔案權限"}"
                    )
                }
            }
        }
    }

    fun syncTimeAndGpsAtPosition(positionMs: Long) {
        val state = _uiState.value
        val uriStr = state.reportCase.sourceVideoUri
        if (uriStr.isBlank()) return
        val uri = Uri.parse(uriStr)

        syncJob?.cancel()
        syncJob = viewModelScope.launch {
            _uiState.update { it.copy(isGeocoding = true) }
            val padMs = state.profile.defaultTrimPaddingSeconds * 1000L

            val (wmTs, wmGps) = runCatching {
                app.ocrAnalyzer.readWatermarkAtTime(uri, positionMs)
            }.getOrDefault(null to null)

            val trackPoint = Mp4GpsExtractor.findClosestPoint(_uiState.value.gpsTrack, positionMs) ?: wmGps
            val geocoded = if (trackPoint != null) {
                app.geocoderService.reverseGeocode(trackPoint.latitude, trackPoint.longitude)
            } else {
                null
            }

            val positionLabel = formatMs(positionMs)
            var outcomeBanner = "已鎖定違規時刻（$positionLabel）"
            updateCase { old ->
                val outcome = computeMomentSync(
                    old = old,
                    positionMs = positionMs,
                    positionLabel = positionLabel,
                    padMs = padMs,
                    wmTs = wmTs,
                    trackPoint = trackPoint,
                    geocoded = geocoded
                )
                outcomeBanner = outcome.bannerMessage
                outcome.updatedCase
            }

            _uiState.update {
                it.copy(
                    isGeocoding = false,
                    isInTaichungWarning = geocoded != null && !geocoded.isInTaichung,
                    bannerMessage = outcomeBanner
                )
            }
        }
    }

    fun runCustomCropPlateOcr(timeMs: Long, normalizedRect: RectF) {
        val uriStr = _uiState.value.reportCase.sourceVideoUri
        if (uriStr.isBlank()) return
        viewModelScope.launch {
            _uiState.update { it.copy(isRunningCropOcr = true) }
            val candidates = runCatching {
                app.ocrAnalyzer.recognizePlatesInCustomCrop(
                    videoUri = Uri.parse(uriStr),
                    timeMs = timeMs,
                    normalizedCrop = normalizedRect,
                    cacheDir = app.cacheDir
                )
            }.getOrDefault(emptyList())

            if (candidates.isNotEmpty()) {
                val best = candidates.first()
                applyPlateCandidate(best)
                val merged = (candidates + _uiState.value.plateCandidates)
                    .distinctBy { it.fullPlate }
                    .sortedByDescending { it.confidence }
                _uiState.update {
                    it.copy(
                        isRunningCropOcr = false,
                        plateCandidates = merged,
                        bannerMessage = "框選辨識成功：${best.fullPlate}（已自動帶入）"
                    )
                }
            } else {
                _uiState.update {
                    it.copy(
                        isRunningCropOcr = false,
                        bannerMessage = "框選區域未辨識到清楚車牌，建議微調影格再框選一次"
                    )
                }
            }
        }
    }

    fun applyPlateCandidate(candidate: PlateCandidate) {
        updateCase { old ->
            val updated = old.copy(
                platePart1 = candidate.part1,
                platePart2 = candidate.part2,
                vehicleType = candidate.inferredVehicleType
            )
            if (updated.violationItemId.isNotBlank()) {
                updated.copy(violationDescription = updated.generateDescription())
            } else {
                updated
            }
        }
    }

    fun selectViolationItem(itemId: String) {
        updateCase { old ->
            val withItem = old.copy(violationItemId = itemId)
            withItem.copy(violationDescription = withItem.generateDescription())
        }
    }

    fun regenerateDescription() {
        updateCase { it.copy(violationDescription = it.generateDescription()) }
    }

    fun importSidecarGpsFile(uri: Uri) {
        geocodeJob?.cancel()
        geocodeJob = viewModelScope.launch {
            _uiState.update { it.copy(isGeocoding = true) }
            val (ext, text) = withContext(Dispatchers.IO) {
                val name = app.dashcamAnalyzer.queryDisplayName(uri)
                val extension = name.substringAfterLast('.', "nmea")
                val content = runCatching { readBoundedUtf8(uri, maxBytes = 8 * 1024 * 1024) }.getOrNull()
                extension to content
            }
            if (text.isNullOrBlank()) {
                _uiState.update { it.copy(isGeocoding = false, bannerMessage = "無法讀取外掛軌跡檔（或檔案超過 8MB 上限）") }
                return@launch
            }
            val track = NmeaParser.parseSidecarText(text, ext)
            if (track.isEmpty()) {
                _uiState.update { it.copy(isGeocoding = false, bannerMessage = "檔案中未找到有效 GPS 座標") }
                return@launch
            }
            val anchor = _uiState.value.reportCase.violationAnchorMs
            val pt = Mp4GpsExtractor.findClosestPoint(track, anchor) ?: track.first()
            val addr = app.geocoderService.reverseGeocode(pt.latitude, pt.longitude)
            updateCase { old ->
                old.copy(
                    latitude = pt.latitude,
                    longitude = pt.longitude,
                    gpsSource = pt.source,
                    district = addr.district.ifBlank { old.district },
                    road = addr.road.ifBlank { old.road },
                    lane = addr.lane,
                    alley = addr.alley,
                    number = addr.number,
                    subNumber = addr.subNumber,
                    kilometer = addr.kilometer,
                    crossRoad = addr.crossRoad,
                    locationNote = addr.locationNote
                )
            }
            _uiState.update {
                it.copy(
                    isGeocoding = false,
                    gpsTrack = track,
                    isInTaichungWarning = !addr.isInTaichung,
                    bannerMessage = "已匯入 ${track.size} 筆軌跡點並自動解析地址！"
                )
            }
        }
    }

    private fun readBoundedUtf8(uri: Uri, maxBytes: Int): String? {
        val stream = app.contentResolver.openInputStream(uri) ?: return null
        return stream.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (total < maxBytes) {
                val n = input.read(buf, 0, minOf(buf.size, maxBytes - total))
                if (n <= 0) break
                out.write(buf, 0, n)
                total += n
            }
            out.toString(Charsets.UTF_8.name())
        }
    }

    fun reverseGeocodeCoordinate(lat: Double, lon: Double) {
        geocodeJob?.cancel()
        geocodeJob = viewModelScope.launch {
            _uiState.update { it.copy(isGeocoding = true) }
            val addr = app.geocoderService.reverseGeocode(lat, lon)
            updateCase { old ->
                old.copy(
                    latitude = lat,
                    longitude = lon,
                    gpsSource = "手動座標反查",
                    district = addr.district.ifBlank { old.district },
                    road = addr.road.ifBlank { old.road },
                    lane = addr.lane,
                    alley = addr.alley,
                    number = addr.number,
                    subNumber = addr.subNumber,
                    kilometer = addr.kilometer,
                    crossRoad = addr.crossRoad,
                    locationNote = addr.locationNote
                )
            }
            _uiState.update {
                it.copy(
                    isGeocoding = false,
                    isInTaichungWarning = !addr.isInTaichung,
                    bannerMessage = "已依座標更新臺中地址欄位"
                )
            }
        }
    }

    fun parsePastedAddress(rawAddress: String) {
        val parsed = TaichungAddressParser.parse(rawAddress)
        updateCase { old ->
            old.copy(
                district = parsed.district.ifBlank { old.district },
                road = parsed.road.ifBlank { old.road },
                lane = parsed.lane,
                alley = parsed.alley,
                number = parsed.number,
                subNumber = parsed.subNumber,
                kilometer = parsed.kilometer,
                crossRoad = parsed.crossRoad,
                locationNote = parsed.locationNote
            )
        }
        _uiState.update {
            it.copy(
                isInTaichungWarning = !parsed.isInTaichung,
                bannerMessage = "已智慧拆解地址至臺中檢舉欄位！"
            )
        }
    }

    fun captureSnapshotAt(timeMs: Long) {
        val current = _uiState.value.reportCase
        if (current.sourceVideoUri.isBlank()) return
        if (current.totalEvidenceFileCount() >= ReportCase.MAX_PORTAL_FILES) {
            _uiState.update { it.copy(bannerMessage = "已達臺中檢舉系統 ${ReportCase.MAX_PORTAL_FILES} 個檔案上限，請先移除部分影片或截圖") }
            return
        }
        viewModelScope.launch {
            val file = app.evidencePackager.captureEvidenceSnapshot(
                videoUri = Uri.parse(current.sourceVideoUri),
                timeMs = timeMs,
                caseId = current.id
            )
            if (file != null) {
                updateCase { old -> old.copy(snapshotPaths = old.snapshotPaths + file.absolutePath) }
                refreshTotalPackageBytes()
                _uiState.update { it.copy(bannerMessage = "已擷取未修圖原始截圖（${formatMs(timeMs)}）") }
            } else {
                _uiState.update { it.copy(bannerMessage = "擷取截圖失敗，請換一個影格再試") }
            }
        }
    }

    fun addExtraEvidenceVideos(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val current = _uiState.value.reportCase
        val remainingSlots = (ReportCase.MAX_PORTAL_FILES - current.totalEvidenceFileCount()).coerceAtLeast(0)
        if (remainingSlots <= 0) {
            _uiState.update { it.copy(bannerMessage = "已達臺中檢舉系統 ${ReportCase.MAX_PORTAL_FILES} 個檔案上限") }
            return
        }
        val selected = uris.take(remainingSlots)
        val skipped = uris.size - selected.size
        viewModelScope.launch {
            val addedPaths = withContext(Dispatchers.IO) {
                selected.mapNotNull { uri ->
                    val name = app.dashcamAnalyzer.queryDisplayName(uri)
                    app.evidencePackager.copyExtraEvidenceVideo(uri, current.id, name)?.absolutePath
                }
            }
            if (addedPaths.isEmpty()) {
                _uiState.update { it.copy(bannerMessage = "無法讀取所選影片，請再試一次") }
                return@launch
            }
            val updated = updateCaseAndReturn { old ->
                old.copy(extraVideoPaths = old.extraVideoPaths + addedPaths)
            }
            val totalBytes = withContext(Dispatchers.IO) {
                app.evidencePackager.calculateTotalPackageBytes(
                    videoPath = updated.exportedVideoPath,
                    snapshotPaths = updated.snapshotPaths,
                    sourceVideoUri = updated.sourceVideoUri,
                    extraVideoPaths = updated.extraVideoPaths
                )
            }
            val overLimit = totalBytes > ReportCase.MAX_PORTAL_TOTAL_BYTES
            val skipNote = if (skipped > 0) "（已略過 $skipped 檔以符合 5 檔上限）" else ""
            val sizeNote = if (overLimit) "，⚠ 合計超過 100MB 上限" else ""
            _uiState.update {
                it.copy(
                    totalPackageBytes = totalBytes,
                    bannerMessage = "已加入 ${addedPaths.size} 支佐證影片$skipNote$sizeNote"
                )
            }
        }
    }

    private fun updateCaseAndReturn(transform: (ReportCase) -> ReportCase): ReportCase {
        val nextState = _uiState.updateAndGet { st ->
            st.copy(reportCase = transform(st.reportCase))
        }
        lastDirtyCase = nextState.reportCase
        saveChannel.trySend(nextState.reportCase)
        return nextState.reportCase
    }

    fun removeExtraEvidenceVideo(path: String) {
        updateCase { old -> old.copy(extraVideoPaths = old.extraVideoPaths.filterNot { it == path }) }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { File(path).delete() }
            refreshTotalPackageBytes()
        }
    }

    fun removeSnapshot(path: String) {
        updateCase { old -> old.copy(snapshotPaths = old.snapshotPaths.filterNot { it == path }) }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { File(path).delete() }
            refreshTotalPackageBytes()
        }
    }

    fun exportTrimmedVideo(alsoSaveToGallery: Boolean = true) {
        val state = _uiState.value
        val current = state.reportCase
        if (current.sourceVideoUri.isBlank()) return
        if (state.isTrimming) return

        viewModelScope.launch {
            _uiState.update { it.copy(isTrimming = true, trimProgress = 0.02f) }
            try {
                val outDir = app.evidencePackager.caseEvidenceDir(current.id)
                val safePlate = current.fullPlate.replace(Regex("""[^A-Za-z0-9\-]"""), "").ifBlank { "CLIP" }
                val safeDate = current.violationDate.replace("-", "").ifBlank { "VIDEO" }
                val outFile = File(outDir, "TC_${safeDate}_${safePlate}.mp4")

                // Delete any previous exported clip with a different name so orphaned MP4s don't pile up
                val oldExportPath = current.exportedVideoPath
                if (oldExportPath.isNotBlank() && oldExportPath != outFile.absolutePath) {
                    withContext(Dispatchers.IO) { runCatching { File(oldExportPath).delete() } }
                }

                val res = app.videoTrimmer.trimVideo(
                    sourceUri = Uri.parse(current.sourceVideoUri),
                    startMs = current.trimStartMs,
                    endMs = current.trimEndMs,
                    outputFile = outFile,
                    targetMaxSizeMb = state.profile.targetMaxVideoSizeMb,
                    onProgress = { p -> _uiState.update { it.copy(trimProgress = p) } }
                )

                var gallerySaved = false
                if (alsoSaveToGallery) {
                    val savedVideoUri = app.evidencePackager.saveVideoToPublicGallery(
                        res.outputFile,
                        outFile.name
                    )
                    // Read fresh snapshot list in case user added/removed snapshots during export
                    val latestSnapshots = _uiState.value.reportCase.snapshotPaths
                    latestSnapshots.forEachIndexed { idx, snapPath ->
                        app.evidencePackager.saveImageToPublicGallery(
                            File(snapPath),
                            "TC_${safeDate}_${safePlate}_pic${idx + 1}.jpg"
                        )
                    }
                    gallerySaved = savedVideoUri != null
                }

                updateCase { old ->
                    old.copy(
                        exportedVideoPath = res.outputFile.absolutePath,
                        exportedVideoSizeBytes = res.fileSizeBytes,
                        status = if (old.status == CaseStatus.DRAFT) CaseStatus.READY_TO_SUBMIT else old.status
                    )
                }
                refreshTotalPackageBytes()

                val sizeText = app.evidencePackager.formatBytesReadable(res.fileSizeBytes)
                val galleryHint = if (gallerySaved) "，並已同步存入手機相簿/Movies/TaichungTrafficReport" else ""
                _uiState.update {
                    it.copy(
                        isTrimming = false,
                        trimProgress = 1f,
                        bannerMessage = "剪輯完成！檔案大小 $sizeText$galleryHint"
                    )
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                _uiState.update {
                    it.copy(
                        isTrimming = false,
                        trimProgress = 0f,
                        bannerMessage = "硬體剪輯失敗：${e.message ?: "未知錯誤"}"
                    )
                }
            }
        }
    }

    fun formatMs(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val min = totalSec / 60
        val sec = totalSec % 60
        val tenth = (ms % 1000L) / 100L
        return "%02d:%02d.%d".format(min, sec, tenth)
    }

    class Factory(
        private val app: TrafficReportApp,
        private val caseId: Long
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return EditorViewModel(app, caseId) as T
        }
    }
}

internal data class MomentSyncOutcome(
    val updatedCase: ReportCase,
    val bannerMessage: String
)

private val SYNC_DATE_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")
private val SYNC_HHMM_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("HHmm")
private const val RECORA_SOURCE_LABEL = "Recora 播放位置"
private const val SHIFTED_SUFFIX = "（依秒數差推算）"

internal fun computeMomentSync(
    old: ReportCase,
    positionMs: Long,
    positionLabel: String,
    padMs: Long,
    wmTs: ExtractedTimestamp?,
    trackPoint: GpsTrackPoint?,
    geocoded: StructuredTaichungAddress?
): MomentSyncOutcome {
    val (newStart, newEnd) = if (old.videoDurationMs > 0L) {
        val dur = old.videoDurationMs.coerceAtLeast(1000L)
        val s = (positionMs - padMs).coerceAtLeast(0L)
        val e = (positionMs + padMs).coerceAtMost(dur).coerceAtLeast((s + 1000L).coerceAtMost(dur))
        s to e
    } else {
        old.trimStartMs to old.trimEndMs
    }

    val moved = positionMs != old.violationAnchorMs
    val directDt: LocalDateTime? = wmTs?.dateTime ?: trackPoint?.utcTime
    val timeStatus: String
    val nextDate: String
    val nextTime: String
    val nextSec: Int
    val nextTsSource: String
    if (directDt != null) {
        nextDate = directDt.format(SYNC_DATE_FMT)
        nextTime = directDt.format(SYNC_HHMM_FMT)
        nextSec = directDt.second
        nextTsSource = wmTs?.source ?: "GPS 軌跡同步時間"
        timeStatus = "時間已更新"
    } else if (moved) {
        val shifted = parseCaseDateTime(old)?.let { prev ->
            runCatching { prev.plus(positionMs - old.violationAnchorMs, ChronoUnit.MILLIS) }.getOrNull()
        }
        if (shifted != null) {
            nextDate = shifted.format(SYNC_DATE_FMT)
            nextTime = shifted.format(SYNC_HHMM_FMT)
            nextSec = shifted.second
            nextTsSource = if (old.timestampSource.isBlank()) {
                SHIFTED_SUFFIX.trim('（', '）')
            } else if (old.timestampSource.endsWith(SHIFTED_SUFFIX)) {
                old.timestampSource
            } else {
                "${old.timestampSource}$SHIFTED_SUFFIX"
            }
            timeStatus = "時間已依秒數差推算"
        } else {
            nextDate = old.violationDate
            nextTime = old.violationTimeHHmm
            nextSec = old.violationSecond
            nextTsSource = old.timestampSource
            timeStatus = "時間未變動"
        }
    } else {
        nextDate = old.violationDate
        nextTime = old.violationTimeHHmm
        nextSec = old.violationSecond
        nextTsSource = old.timestampSource
        timeStatus = "時間未變動"
    }

    val clearStaleRecoraLocation = trackPoint == null && moved && old.gpsSource == RECORA_SOURCE_LABEL
    val locStatus: String
    val updated = when {
        trackPoint != null -> {
            locStatus = "地點已更新"
            old.copy(
                violationAnchorMs = positionMs,
                trimStartMs = newStart,
                trimEndMs = newEnd,
                violationDate = nextDate,
                violationTimeHHmm = nextTime,
                violationSecond = nextSec,
                timestampSource = nextTsSource,
                latitude = trackPoint.latitude,
                longitude = trackPoint.longitude,
                gpsSource = trackPoint.source,
                district = geocoded?.district?.ifBlank { old.district } ?: old.district,
                road = geocoded?.road?.ifBlank { old.road } ?: old.road,
                lane = geocoded?.lane ?: old.lane,
                alley = geocoded?.alley ?: old.alley,
                number = geocoded?.number ?: old.number,
                subNumber = geocoded?.subNumber ?: old.subNumber,
                kilometer = geocoded?.kilometer ?: old.kilometer,
                crossRoad = geocoded?.crossRoad ?: old.crossRoad,
                locationNote = geocoded?.locationNote ?: old.locationNote
            )
        }
        clearStaleRecoraLocation -> {
            locStatus = "新時刻無 GPS，已清除原 Recora 座標與地址"
            old.copy(
                violationAnchorMs = positionMs,
                trimStartMs = newStart,
                trimEndMs = newEnd,
                violationDate = nextDate,
                violationTimeHHmm = nextTime,
                violationSecond = nextSec,
                timestampSource = nextTsSource,
                latitude = null,
                longitude = null,
                gpsSource = "",
                district = "",
                road = "",
                lane = "",
                alley = "",
                number = "",
                subNumber = "",
                kilometer = "",
                crossRoad = "",
                locationNote = ""
            )
        }
        else -> {
            locStatus = "地點未變動"
            old.copy(
                violationAnchorMs = positionMs,
                trimStartMs = newStart,
                trimEndMs = newEnd,
                violationDate = nextDate,
                violationTimeHHmm = nextTime,
                violationSecond = nextSec,
                timestampSource = nextTsSource
            )
        }
    }

    val trimStatus = if (old.videoDurationMs > 0L) "剪輯區間已更新" else "未取得片長，保留原剪輯區間"
    return MomentSyncOutcome(
        updatedCase = updated,
        bannerMessage = "已鎖定違規時刻（$positionLabel）：$timeStatus、$trimStatus、$locStatus"
    )
}

private fun parseCaseDateTime(reportCase: ReportCase): LocalDateTime? {
    val date = reportCase.parseViolationLocalDate() ?: return null
    val digits = reportCase.violationTimeHHmm.filter { it in '0'..'9' }
    if (digits.length != 4) return null
    val hh = digits.take(2).toIntOrNull() ?: return null
    val mm = digits.drop(2).take(2).toIntOrNull() ?: return null
    return runCatching {
        LocalDateTime.of(date.year, date.monthValue, date.dayOfMonth, hh, mm, reportCase.violationSecond.coerceIn(0, 59))
    }.getOrNull()
}
