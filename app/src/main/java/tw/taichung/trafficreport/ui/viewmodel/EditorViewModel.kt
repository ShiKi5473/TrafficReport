package tw.taichung.trafficreport.ui.viewmodel

import android.graphics.RectF
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tw.taichung.trafficreport.TrafficReportApp
import tw.taichung.trafficreport.data.model.CaseStatus
import tw.taichung.trafficreport.data.model.GpsTrackPoint
import tw.taichung.trafficreport.data.model.PlateCandidate
import tw.taichung.trafficreport.data.model.ReportCase
import tw.taichung.trafficreport.data.model.ReporterProfile
import tw.taichung.trafficreport.data.model.VehicleType
import tw.taichung.trafficreport.data.model.ViolationCatalog
import tw.taichung.trafficreport.engine.dashcam.Mp4GpsExtractor
import tw.taichung.trafficreport.engine.dashcam.NmeaParser
import tw.taichung.trafficreport.engine.geo.TaichungAddressParser
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

data class EditorUiState(
    val reportCase: ReportCase = ReportCase(),
    val profile: ReporterProfile = ReporterProfile(),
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

    init {
        viewModelScope.launch {
            val profile = app.profileStore.getProfileOnce()
            val loaded = app.repository.getCaseById(caseId) ?: ReportCase(id = caseId)
            _uiState.update {
                it.copy(
                    reportCase = loaded,
                    profile = profile,
                    isLoading = false
                )
            }
            // Automatically run full dashcam analysis on freshly imported videos
            if (loaded.sourceVideoUri.isNotBlank() && loaded.videoDurationMs == 0L) {
                runAutoAnalysis()
            }
        }
    }

    fun dismissBanner() {
        _uiState.update { it.copy(bannerMessage = null) }
    }

    fun updateCase(transform: (ReportCase) -> ReportCase) {
        val updated = transform(_uiState.value.reportCase)
        _uiState.update { it.copy(reportCase = updated) }
        viewModelScope.launch {
            app.repository.saveCase(updated)
        }
    }

    fun attachNewVideo(uri: Uri) {
        val name = app.dashcamAnalyzer.queryDisplayName(uri)
        updateCase {
            it.copy(
                sourceVideoUri = uri.toString(),
                sourceVideoName = name,
                videoDurationMs = 0L,
                exportedVideoPath = "",
                exportedVideoSizeBytes = 0L
            )
        }
        runAutoAnalysis()
    }

    fun runAutoAnalysis(anchorOverrideMs: Long? = null) {
        val current = _uiState.value.reportCase
        if (current.sourceVideoUri.isBlank()) return
        val videoUri = Uri.parse(current.sourceVideoUri)

        viewModelScope.launch {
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
                    onStageUpdate = { stage ->
                        _uiState.update { it.copy(analyzeStage = stage) }
                    }
                )

                val profile = _uiState.value.profile
                val padMs = profile.defaultTrimPaddingSeconds * 1000L
                val duration = result.durationMs
                val anchor = (anchorOverrideMs ?: current.violationAnchorMs.takeIf { it > 0L } ?: (duration / 2L))
                    .coerceIn(0L, duration.coerceAtLeast(0L))
                val defaultStart = if (current.trimEndMs > current.trimStartMs) {
                    current.trimStartMs
                } else {
                    (anchor - padMs).coerceAtLeast(0L)
                }
                val defaultEnd = if (current.trimEndMs > current.trimStartMs) {
                    current.trimEndMs
                } else {
                    (anchor + padMs).coerceAtMost(duration.coerceAtLeast(1000L))
                }

                val topPlate = result.plateCandidates.firstOrNull()
                val addr = result.address

                updateCase { old ->
                    val ts = result.extractedTimestamp?.dateTime
                    val nextDate = if (old.violationDate.isBlank() && ts != null) ts.format(dateFmt) else old.violationDate
                    val nextTime = if (old.violationTimeHHmm.isBlank() && ts != null) ts.format(hhmmFmt) else old.violationTimeHHmm
                    val nextSec = if (old.violationTimeHHmm.isBlank() && ts != null) ts.second else old.violationSecond
                    val nextTsSource = result.extractedTimestamp?.source ?: old.timestampSource

                    val nextP1 = if (old.platePart1.isBlank() && topPlate != null) topPlate.part1 else old.platePart1
                    val nextP2 = if (old.platePart2.isBlank() && topPlate != null) topPlate.part2 else old.platePart2
                    val nextVType = if (old.platePart1.isBlank() && topPlate != null) topPlate.inferredVehicleType else old.vehicleType

                    old.copy(
                        videoDurationMs = duration,
                        violationAnchorMs = anchor,
                        trimStartMs = defaultStart,
                        trimEndMs = defaultEnd,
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

    /**
     * Syncs timestamp watermark OCR AND GPS track coordinate to the exact video playback moment.
     */
    fun syncTimeAndGpsAtPosition(positionMs: Long) {
        val state = _uiState.value
        val uriStr = state.reportCase.sourceVideoUri
        if (uriStr.isBlank()) return
        val uri = Uri.parse(uriStr)

        viewModelScope.launch {
            _uiState.update { it.copy(isGeocoding = true) }
            val padMs = state.profile.defaultTrimPaddingSeconds * 1000L
            val dur = state.reportCase.videoDurationMs.coerceAtLeast(1000L)
            val newStart = (positionMs - padMs).coerceAtLeast(0L)
            val newEnd = (positionMs + padMs).coerceAtMost(dur)

            val (wmTs, wmGps) = runCatching {
                app.ocrAnalyzer.readWatermarkAtTime(uri, positionMs)
            }.getOrDefault(null to null)

            val trackPoint = Mp4GpsExtractor.findClosestPoint(state.gpsTrack, positionMs) ?: wmGps
            val geocoded = if (trackPoint != null) {
                app.geocoderService.reverseGeocode(trackPoint.latitude, trackPoint.longitude)
            } else {
                null
            }

            updateCase { old ->
                val dt: LocalDateTime? = wmTs?.dateTime ?: trackPoint?.utcTime
                old.copy(
                    violationAnchorMs = positionMs,
                    trimStartMs = newStart,
                    trimEndMs = newEnd,
                    violationDate = dt?.format(dateFmt) ?: old.violationDate,
                    violationTimeHHmm = dt?.format(hhmmFmt) ?: old.violationTimeHHmm,
                    violationSecond = dt?.second ?: old.violationSecond,
                    timestampSource = wmTs?.source ?: trackPoint?.let { "GPS 軌跡同步時間" } ?: old.timestampSource,
                    latitude = trackPoint?.latitude ?: old.latitude,
                    longitude = trackPoint?.longitude ?: old.longitude,
                    gpsSource = trackPoint?.source ?: old.gpsSource,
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

            _uiState.update {
                it.copy(
                    isGeocoding = false,
                    isInTaichungWarning = geocoded != null && !geocoded.isInTaichung,
                    bannerMessage = "已鎖定違規時刻（${formatMs(positionMs)}），並更新時間、剪輯區間與地點！"
                )
            }
        }
    }

    /**
     * Runs zoomed contrast-enhanced OCR on a user-drawn bounding box on the current video frame.
     */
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
        viewModelScope.launch {
            _uiState.update { it.copy(isGeocoding = true) }
            val name = app.dashcamAnalyzer.queryDisplayName(uri)
            val ext = name.substringAfterLast('.', "nmea")
            val text = withContext(Dispatchers.IO) {
                runCatching {
                    app.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                }.getOrNull()
            }
            if (text.isNullOrBlank()) {
                _uiState.update { it.copy(isGeocoding = false, bannerMessage = "無法讀取外掛軌跡檔") }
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

    fun reverseGeocodeCoordinate(lat: Double, lon: Double) {
        viewModelScope.launch {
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
        if (current.snapshotPaths.size >= 4) {
            _uiState.update { it.copy(bannerMessage = "已達 4 張截圖上限（保留 1 個名額給影片，符合臺中 5 檔限制）") }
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
                _uiState.update { it.copy(bannerMessage = "已擷取未修圖原始截圖（${formatMs(timeMs)}）") }
            } else {
                _uiState.update { it.copy(bannerMessage = "擷取截圖失敗，請換一個影格再試") }
            }
        }
    }

    fun removeSnapshot(path: String) {
        runCatching { File(path).delete() }
        updateCase { old -> old.copy(snapshotPaths = old.snapshotPaths.filterNot { it == path }) }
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
                    current.snapshotPaths.forEachIndexed { idx, snapPath ->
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
