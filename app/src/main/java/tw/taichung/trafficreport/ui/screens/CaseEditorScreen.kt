package tw.taichung.trafficreport.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Outline
import android.graphics.RectF
import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentCut
import androidx.compose.material.icons.filled.CropFree
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import kotlinx.coroutines.delay
import java.time.LocalDate
import java.time.LocalTime
import tw.taichung.trafficreport.R
import tw.taichung.trafficreport.data.model.PlateCandidate
import tw.taichung.trafficreport.data.model.ReportCase
import tw.taichung.trafficreport.data.model.TaichungDistricts
import tw.taichung.trafficreport.data.model.VehicleType
import tw.taichung.trafficreport.data.model.ViolationCatalog
import tw.taichung.trafficreport.data.model.ViolationCategory
import tw.taichung.trafficreport.engine.media.ExportStep
import tw.taichung.trafficreport.engine.media.VideoTrimmerEngine
import tw.taichung.trafficreport.engine.media.dashcamMediaSourceFactory
import tw.taichung.trafficreport.ui.viewmodel.EditorUiState
import tw.taichung.trafficreport.ui.viewmodel.EditorViewModel
import java.io.File
import kotlin.math.max
import kotlin.math.min

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CaseEditorScreen(
    viewModel: EditorViewModel,
    onBack: () -> Unit,
    onOpenPortal: (Long) -> Unit
) {
    val state by viewModel.uiState.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val tabs = listOf("影片與截圖", "車牌與違規", "時間與地點", "檢核與送件")

    LaunchedEffect(state.bannerMessage) {
        val msg = state.bannerMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.dismissBanner()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            state.reportCase.fullPlate.ifBlank { "編輯檢舉案件" },
                            fontWeight = FontWeight.Bold
                        )
                        if (state.reportCase.sourceVideoName.isNotBlank()) {
                            Text(
                                state.reportCase.sourceVideoName,
                                style = MaterialTheme.typography.labelSmall,
                                maxLines = 1
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (state.reportCase.sourceVideoUri.isNotBlank()) {
                        IconButton(
                            onClick = { viewModel.runAutoAnalysis() },
                            enabled = !state.isAnalyzing
                        ) {
                            Icon(Icons.Default.AutoAwesome, contentDescription = "重新自動解析")
                        }
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        if (state.isLoading) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.Center
            ) {
                CircularProgressIndicator()
            }
            return@Scaffold
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            // Live auto-analysis progress strip
            if (state.isAnalyzing || state.isGeocoding || state.isRunningCropOcr || state.videoCopyStage.isNotBlank()) {
                Surface(color = MaterialTheme.colorScheme.primaryContainer) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text(
                            text = when {
                                state.videoCopyStage.isNotBlank() -> state.videoCopyStage
                                state.isAnalyzing -> state.analyzeStage.ifBlank { "AI 自動解析影片中..." }
                                state.isRunningCropOcr -> "放大框選區域辨識臺灣車牌中..."
                                else -> "正在同步 GPS 與反查臺中路段門牌..."
                            },
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                        )
                    }
                }
            }

            TabRow(selectedTabIndex = selectedTab) {
                tabs.forEachIndexed { idx, title ->
                    Tab(
                        selected = selectedTab == idx,
                        onClick = { selectedTab = idx },
                        text = { Text(title, maxLines = 1, style = MaterialTheme.typography.labelMedium) }
                    )
                }
            }

            when (selectedTab) {
                0 -> VideoAndTrimTab(state = state, viewModel = viewModel)
                1 -> PlateAndViolationTab(state = state, viewModel = viewModel)
                2 -> TimeAndLocationTab(state = state, viewModel = viewModel)
                3 -> ReviewAndSubmitTab(
                    state = state,
                    viewModel = viewModel,
                    onOpenPortal = { onOpenPortal(state.reportCase.id) }
                )
            }
        }
    }
}

@Composable
private fun VideoAndTrimTab(
    state: EditorUiState,
    viewModel: EditorViewModel
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val reportCase = state.reportCase

    val videoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            viewModel.attachNewVideo(uri)
        }
    }

    val extraVideoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.addExtraEvidenceVideos(uris)
        }
    }

    var currentPosMs by rememberSaveable(reportCase.sourceVideoUri) { mutableLongStateOf(reportCase.violationAnchorMs) }
    var isPlaying by remember { mutableStateOf(false) }
    var playerDurationMs by remember(reportCase.sourceVideoUri) { mutableLongStateOf(reportCase.videoDurationMs) }
    var cropMode by remember { mutableStateOf(false) }
    var dragStart by remember { mutableStateOf<Offset?>(null) }
    var dragEnd by remember { mutableStateOf<Offset?>(null) }
    var previewSize by remember { mutableStateOf(IntSize.Zero) }
    var zoomScale by remember(reportCase.sourceVideoUri) { mutableFloatStateOf(1f) }
    var zoomOffset by remember(reportCase.sourceVideoUri) { mutableStateOf(Offset.Zero) }
    var playerViewRef by remember { mutableStateOf<PlayerView?>(null) }

    fun clampZoomOffset(raw: Offset, scale: Float): Offset {
        val surface = playerViewRef?.videoSurfaceView
        val w = surface?.width?.takeIf { it > 0 } ?: previewSize.width
        val h = surface?.height?.takeIf { it > 0 } ?: previewSize.height
        val maxX = ((scale - 1f) * w / 2f).coerceAtLeast(0f)
        val maxY = ((scale - 1f) * h / 2f).coerceAtLeast(0f)
        return Offset(raw.x.coerceIn(-maxX, maxX), raw.y.coerceIn(-maxY, maxY))
    }

    fun resetZoom() {
        zoomScale = 1f
        zoomOffset = Offset.Zero
    }

    fun transformZoom(centroid: Offset, pan: Offset, zoomFactor: Float) {
        val newScale = (zoomScale * zoomFactor).coerceIn(1f, 5f)
        val c = centroid - Offset(previewSize.width / 2f, previewSize.height / 2f)
        val raw = c - (c - zoomOffset) * (newScale / zoomScale) + pan
        if (newScale <= 1.01f) {
            resetZoom()
        } else {
            zoomScale = newScale
            zoomOffset = clampZoomOffset(raw, newScale)
        }
    }

    val exoPlayer = remember(reportCase.sourceVideoUri) {
        ExoPlayer.Builder(context, dashcamMediaSourceFactory(context)).build().apply {
            if (reportCase.sourceVideoUri.isNotBlank()) {
                setMediaItem(MediaItem.fromUri(Uri.parse(reportCase.sourceVideoUri)))
                prepare()
                if (currentPosMs > 0L) seekTo(currentPosMs)
            }
        }
    }

    DisposableEffect(exoPlayer, lifecycleOwner) {
        val playerListener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
                currentPosMs = exoPlayer.currentPosition.coerceAtLeast(0L)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    val d = exoPlayer.duration
                    if (d > 0L) playerDurationMs = d
                }
            }
        }
        val lifeObserver = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                exoPlayer.pause()
            }
        }
        exoPlayer.addListener(playerListener)
        lifecycleOwner.lifecycle.addObserver(lifeObserver)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(lifeObserver)
            exoPlayer.removeListener(playerListener)
            exoPlayer.release()
        }
    }

    // Only poll playback position while actively playing (eliminates idle recompositions)
    LaunchedEffect(exoPlayer, isPlaying) {
        while (isPlaying) {
            currentPosMs = exoPlayer.currentPosition.coerceAtLeast(0L)
            delay(150L)
        }
    }

    val effectiveDurationMs = max(
        playerDurationMs.takeIf { it > 0L } ?: 0L,
        reportCase.videoDurationMs
    ).coerceAtLeast(2000L)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (reportCase.sourceVideoUri.isBlank()) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Default.VideoFile, null, modifier = Modifier.size(44.dp))
                    Text("尚未匯入行車記錄器影片", fontWeight = FontWeight.Bold)
                    Button(onClick = { videoPicker.launch(arrayOf("video/*")) }) {
                        Text("選擇影片並自動解析")
                    }
                }
            }
            return@Column
        }

        // Video Player + Pinch/Double-Tap Zoom + Touch-Drag Plate Crop Overlay
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(12.dp))
                .background(Color.Black)
                .onSizeChanged { previewSize = it }
                .then(
                    if (!cropMode) {
                        Modifier
                            .pointerInput(Unit) {
                                awaitEachGesture {
                                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                                    do {
                                        val event = awaitPointerEvent(PointerEventPass.Initial)
                                        val fingers = event.changes.count { it.pressed }
                                        if (fingers >= 2 || (fingers == 1 && zoomScale > 1.01f)) {
                                            val z = event.calculateZoom()
                                            val p = event.calculatePan()
                                            if (z != 1f || p != Offset.Zero) {
                                                transformZoom(event.calculateCentroid(useCurrent = true), p, z)
                                                event.changes.forEach { if (it.positionChanged()) it.consume() }
                                            }
                                        }
                                    } while (event.changes.any { it.pressed })
                                }
                            }
                            .pointerInput(Unit) {
                                detectTapGestures(
                                    onDoubleTap = { at ->
                                        if (zoomScale > 1.01f) resetZoom() else transformZoom(at, Offset.Zero, 2.5f)
                                    }
                                )
                            }
                    } else {
                        Modifier
                    }
                )
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    (LayoutInflater.from(ctx).inflate(R.layout.player_view_texture, null) as PlayerView).apply {
                        player = exoPlayer
                        useController = false
                        val cornerRadiusPx = 12f * ctx.resources.displayMetrics.density
                        clipChildren = true
                        clipToPadding = true
                        clipToOutline = true
                        outlineProvider = object : ViewOutlineProvider() {
                            override fun getOutline(view: View, outline: Outline) {
                                outline.setRoundRect(0, 0, view.width, view.height, cornerRadiusPx)
                            }
                        }
                        playerViewRef = this
                    }
                },
                update = { view ->
                    if (view.player !== exoPlayer) view.player = exoPlayer
                    view.videoSurfaceView?.apply {
                        scaleX = zoomScale
                        scaleY = zoomScale
                        translationX = zoomOffset.x
                        translationY = zoomOffset.y
                    }
                }
            )

            // Interactive Plate Zoom-Crop OCR overlay
            if (cropMode) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.25f))
                        .pointerInput(Unit) {
                            detectDragGestures(
                                onDragStart = { offset ->
                                    exoPlayer.pause()
                                    dragStart = offset
                                    dragEnd = offset
                                },
                                onDrag = { change, _ ->
                                    change.consume()
                                    dragEnd = change.position
                                },
                                onDragEnd = {
                                    val s = dragStart
                                    val e = dragEnd
                                    if (s != null && e != null && previewSize.width > 0 && previewSize.height > 0) {
                                        val left = (min(s.x, e.x) / previewSize.width).coerceIn(0f, 1f)
                                        val top = (min(s.y, e.y) / previewSize.height).coerceIn(0f, 1f)
                                        val right = (max(s.x, e.x) / previewSize.width).coerceIn(0f, 1f)
                                        val bottom = (max(s.y, e.y) / previewSize.height).coerceIn(0f, 1f)
                                        if ((right - left) > 0.03f && (bottom - top) > 0.02f) {
                                            viewModel.runCustomCropPlateOcr(
                                                timeMs = exoPlayer.currentPosition,
                                                normalizedRect = RectF(left, top, right, bottom)
                                            )
                                            cropMode = false
                                        }
                                    }
                                    dragStart = null
                                    dragEnd = null
                                }
                            )
                        }
                ) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val s = dragStart
                        val e = dragEnd
                        if (s != null && e != null) {
                            val topLeft = Offset(min(s.x, e.x), min(s.y, e.y))
                            val boxSize = Size(kotlin.math.abs(e.x - s.x), kotlin.math.abs(e.y - s.y))
                            drawRect(
                                color = Color(0xFFFFD600),
                                topLeft = topLeft,
                                size = boxSize,
                                style = Stroke(width = 6f)
                            )
                        }
                    }
                    Surface(
                        color = Color(0xCC000000),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(8.dp)
                    ) {
                        Text(
                            "請直接在車牌周圍拖曳框選，放開即放大辨識",
                            color = Color(0xFFFFD600),
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }
            }

            // Current timestamp badge
            Surface(
                color = Color(0xAA000000),
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(8.dp)
            ) {
                Text(
                    text = "${viewModel.formatMs(currentPosMs)} / ${viewModel.formatMs(reportCase.videoDurationMs)}",
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                )
            }

            // Zoom badge / reset pill
            if (!cropMode) {
                Surface(
                    color = Color(0xAA000000),
                    shape = RoundedCornerShape(6.dp),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                        .then(if (zoomScale > 1.01f) Modifier.clickable { resetZoom() } else Modifier)
                ) {
                    Text(
                        text = if (zoomScale > 1.01f) "${"%.1f".format(zoomScale)}× 還原" else "雙指 / 點兩下放大",
                        color = Color.White,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }
        }

        // Precision Frame Scrub Controls
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(onClick = {
                val target = (exoPlayer.currentPosition - 5000L).coerceAtLeast(0L)
                exoPlayer.seekTo(target)
                currentPosMs = target
            }) { Text("-5s") }
            OutlinedButton(onClick = {
                val target = (exoPlayer.currentPosition - 500L).coerceAtLeast(0L)
                exoPlayer.seekTo(target)
                currentPosMs = target
            }) { Text("-0.5s") }
            Button(onClick = {
                if (exoPlayer.isPlaying) exoPlayer.pause() else exoPlayer.play()
            }) {
                Icon(if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, null)
            }
            OutlinedButton(onClick = {
                val target = (exoPlayer.currentPosition + 500L).coerceAtMost(effectiveDurationMs)
                exoPlayer.seekTo(target)
                currentPosMs = target
            }) { Text("+0.5s") }
            OutlinedButton(onClick = {
                val target = (exoPlayer.currentPosition + 5000L).coerceAtMost(effectiveDurationMs)
                exoPlayer.seekTo(target)
                currentPosMs = target
            }) { Text("+5s") }
        }

        // Key Action Row: Lock Violation Moment + Crop Plate OCR + Snapshot
        Button(
            onClick = {
                exoPlayer.pause()
                viewModel.syncTimeAndGpsAtPosition(exoPlayer.currentPosition)
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Default.GpsFixed, null)
            Spacer(Modifier.width(6.dp))
            Text("鎖定此秒為違規點（同步時間 / GPS 地址 / 前後剪輯）")
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilledTonalButton(
                onClick = {
                    exoPlayer.pause()
                    if (!cropMode) resetZoom()
                    cropMode = !cropMode
                },
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.CropFree, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text(if (cropMode) "取消框選" else "框選放大辨識車牌")
            }

            FilledTonalButton(
                onClick = {
                    exoPlayer.pause()
                    viewModel.captureSnapshotAt(exoPlayer.currentPosition)
                },
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.CameraAlt, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(4.dp))
                Text("擷取原始截圖 (${reportCase.snapshotPaths.size}，總檔 ${reportCase.totalEvidenceFileCount()}/5)")
            }
        }

        // Captured Evidence Snapshots Strip
        if (reportCase.snapshotPaths.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                reportCase.snapshotPaths.forEach { path ->
                    Box(
                        modifier = Modifier
                            .size(width = 128.dp, height = 74.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp))
                    ) {
                        AsyncImage(
                            model = File(path),
                            contentDescription = "違規截圖",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                        IconButton(
                            onClick = { viewModel.removeSnapshot(path) },
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .size(24.dp)
                                .background(Color(0x99000000), RoundedCornerShape(12.dp))
                        ) {
                            Icon(Icons.Default.Close, null, tint = Color.White, modifier = Modifier.size(14.dp))
                        }
                    }
                }
            }
        }

        // Video Trimmer Card
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val safeDuration = effectiveDurationMs.toFloat()
                val persistedStart = reportCase.trimStartMs.toFloat().coerceIn(0f, (safeDuration - 1000f).coerceAtLeast(0f))
                val persistedEnd = reportCase.trimEndMs.toFloat().coerceIn(persistedStart + 1000f, safeDuration)
                var sliderRange by remember(persistedStart, persistedEnd, safeDuration) {
                    mutableStateOf(persistedStart..persistedEnd)
                }
                val clipDurationMs = (sliderRange.endInclusive - sliderRange.start).toLong().coerceAtLeast(1000L)
                val cutVideoCount = state.packageStatus.cutVideoCount
                val budgetMb = state.packageStatus.budgetPerVideoMb(state.profile.targetMaxVideoSizeMb)
                val estMb = cutVideoCount * VideoTrimmerEngine.estimateFileSizeBytes(clipDurationMs, budgetMb) / (1024.0 * 1024.0)
                val estTotalBytes = state.packageStatus.estimatedBytesAfterExport(clipDurationMs, state.profile.targetMaxVideoSizeMb)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("影片剪輯區間", fontWeight = FontWeight.Bold)
                    Text(
                        "長度 ${clipDurationMs / 1000} 秒 · 預估 ${"%.1f".format(estMb)} MB" +
                            if (cutVideoCount > 1) "（$cutVideoCount 支）" else "",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                RangeSlider(
                    value = sliderRange,
                    onValueChange = { range ->
                        val maxStart = (safeDuration - 1000f).coerceAtLeast(0f)
                        val s = range.start.coerceIn(0f, maxStart)
                        val e = range.endInclusive.coerceIn(s + 1000f, safeDuration)
                        sliderRange = s..e
                    },
                    onValueChangeFinished = {
                        viewModel.updateCase {
                            it.copy(
                                trimStartMs = sliderRange.start.toLong(),
                                trimEndMs = sliderRange.endInclusive.toLong()
                            )
                        }
                    },
                    valueRange = 0f..safeDuration
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("起點：${viewModel.formatMs(sliderRange.start.toLong())}", style = MaterialTheme.typography.labelSmall)
                    Text("終點：${viewModel.formatMs(sliderRange.endInclusive.toLong())}", style = MaterialTheme.typography.labelSmall)
                }

                // Quick Trim Presets
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            val c = exoPlayer.currentPosition
                            val s = (c - 10_000L).coerceAtLeast(0L)
                            val e = (c + 10_000L).coerceAtMost(safeDuration.toLong())
                            viewModel.updateCase { it.copy(trimStartMs = s, trimEndMs = e) }
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("前後10秒", style = MaterialTheme.typography.labelSmall) }
                    OutlinedButton(
                        onClick = {
                            val c = exoPlayer.currentPosition
                            val s = (c - 15_000L).coerceAtLeast(0L)
                            val e = (c + 15_000L).coerceAtMost(safeDuration.toLong())
                            viewModel.updateCase { it.copy(trimStartMs = s, trimEndMs = e) }
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("前後15秒", style = MaterialTheme.typography.labelSmall) }
                    OutlinedButton(
                        onClick = {
                            viewModel.updateCase { it.copy(trimStartMs = 0L, trimEndMs = safeDuration.toLong()) }
                        },
                        modifier = Modifier.weight(1f)
                    ) { Text("全段", style = MaterialTheme.typography.labelSmall) }
                }

                if (cutVideoCount > 1) {
                    Text(
                        "前後鏡頭是同一段錄影，會一起剪成相同區間",
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                if (estTotalBytes > ReportCase.MAX_PORTAL_TOTAL_BYTES) {
                    Text(
                        "⚠ 剪輯後全部檔案預估 ${"%.1f".format(estTotalBytes / (1024.0 * 1024.0))} MB，超過官網 100 MB 上限，請縮短區間或移除部分檔案",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }

                if (state.isTrimming) {
                    LinearProgressIndicator(
                        progress = { state.trimProgress },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        "硬體加速編碼剪輯中... ${state.trimStage}${(state.trimProgress * 100).toInt()}%（完成前請留在本案件）",
                        style = MaterialTheme.typography.labelMedium
                    )
                }

                Button(
                    onClick = { viewModel.exportTrimmedVideo(alsoSaveToGallery = true) },
                    enabled = !state.isTrimming,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.ContentCut, null)
                    Spacer(Modifier.width(6.dp))
                    Text("硬體加速剪輯 MP4")
                }

                if (reportCase.exportedVideoPath.isNotBlank()) {
                    val mb = reportCase.exportedVideoSizeBytes / (1024.0 * 1024.0)
                    Text(
                        "✓ 已匯出：${File(reportCase.exportedVideoPath).name}（${"%.2f".format(mb)} MB）",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.secondary,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }

        // Case Evidence File List Card (primary + extra videos + snapshots, <= 5 files / 100 MB)
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val totalCount = reportCase.totalEvidenceFileCount()
                val totalMb = state.packageStatus.totalBytes / (1024.0 * 1024.0)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("本案佐證檔案清單", fontWeight = FontWeight.Bold)
                    Text(
                        "$totalCount / ${ReportCase.MAX_PORTAL_FILES} 檔 · ${"%.1f".format(totalMb)} / 100 MB",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (totalCount > ReportCase.MAX_PORTAL_FILES || state.packageStatus.totalBytes > ReportCase.MAX_PORTAL_TOTAL_BYTES) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        }
                    )
                }

                if (reportCase.exportedVideoPath.isNotBlank()) {
                    val mb = reportCase.exportedVideoSizeBytes / (1024.0 * 1024.0)
                    Text(
                        "• 主影片（已剪輯）：${File(reportCase.exportedVideoPath).name}（${"%.2f".format(mb)} MB）",
                        style = MaterialTheme.typography.bodySmall
                    )
                } else if (reportCase.sourceVideoUri.isNotBlank()) {
                    val needsExport = state.packageStatus.main?.isPortalReady == false
                    val note = if (needsExport) "原檔，官網不接受此格式，請先剪輯" else "原檔，未剪輯可直接上傳"
                    Text(
                        "• 主影片（$note）：${reportCase.sourceVideoName.ifBlank { "原始影片" }}",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (needsExport) MaterialTheme.colorScheme.error else Color.Unspecified
                    )
                }

                reportCase.extraVideoPaths.forEach { path ->
                    val video = state.packageStatus.extras[path]
                    val mb = (video?.sizeBytes ?: 0L) / (1024.0 * 1024.0)
                    val note = when {
                        video == null -> ""
                        video.isClip && video.exportStep == ExportStep.CUT_WITH_MAIN -> "（另一鏡頭，已剪輯）"
                        video.isClip -> "（已轉成 MP4）"
                        video.exportStep == ExportStep.CUT_WITH_MAIN -> "（另一鏡頭，剪輯時會一起剪）"
                        video.exportStep == ExportStep.CONVERT_WHOLE -> "（官網不接受此格式，剪輯時會轉成 MP4）"
                        else -> ""
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            "• 其他影片$note：${video?.name ?: File(path).name}（${"%.2f".format(mb)} MB）",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (video?.isPortalReady == false) MaterialTheme.colorScheme.error else Color.Unspecified,
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = { viewModel.removeExtraEvidenceVideo(path) },
                            modifier = Modifier.size(28.dp)
                        ) {
                            Icon(Icons.Default.Close, contentDescription = "移除影片", modifier = Modifier.size(16.dp))
                        }
                    }
                }

                if (reportCase.snapshotPaths.isNotEmpty()) {
                    Text(
                        "• 違規截圖：${reportCase.snapshotPaths.size} 張",
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                OutlinedButton(
                    onClick = { extraVideoPicker.launch(arrayOf("video/*")) },
                    enabled = totalCount < ReportCase.MAX_PORTAL_FILES,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("加入其他佐證影片（可多選）")
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun PlateAndViolationTab(
    state: EditorUiState,
    viewModel: EditorViewModel
) {
    val reportCase = state.reportCase
    var vehicleMenuExpanded by remember { mutableStateOf(false) }
    val initialCategory = remember(reportCase.violationItemId) {
        ViolationCatalog.findById(reportCase.violationItemId)?.category
            ?: ViolationCategory.SIGNALS_AND_LANES
    }
    var selectedCategory by remember(initialCategory) { mutableStateOf(initialCategory) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // AI Detected Plate Candidates
        if (state.plateCandidates.isNotEmpty()) {
            Text("AI 偵測到的候選車牌（點選即帶入）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                state.plateCandidates.forEach { candidate ->
                    PlateCandidateCard(
                        candidate = candidate,
                        isSelected = reportCase.fullPlate.equals(candidate.fullPlate, ignoreCase = true),
                        onClick = { viewModel.applyPlateCandidate(candidate) }
                    )
                }
            }
        }

        // Plate 1 + Plate 2 (Matches Taichung tvrweb split inputs!)
        Text("違規車號與車種（對應臺中官網兩段式車牌欄位）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = reportCase.platePart1,
                onValueChange = { v ->
                    viewModel.updateCase { it.copy(platePart1 = v.uppercase().filter { ch -> ch.isLetterOrDigit() }.take(4)) }
                },
                label = { Text("車牌1 (前段)") },
                placeholder = { Text("ABC") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            Text("—", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            OutlinedTextField(
                value = reportCase.platePart2,
                onValueChange = { v ->
                    viewModel.updateCase { it.copy(platePart2 = v.uppercase().filter { ch -> ch.isLetterOrDigit() }.take(5)) }
                },
                label = { Text("車牌2 (後段)") },
                placeholder = { Text("1234") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
        }

        // Vehicle Type Dropdown
        ExposedDropdownMenuBox(
            expanded = vehicleMenuExpanded,
            onExpandedChange = { vehicleMenuExpanded = !vehicleMenuExpanded }
        ) {
            OutlinedTextField(
                value = reportCase.vehicleType.label,
                onValueChange = {},
                readOnly = true,
                label = { Text("違規車種") },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = vehicleMenuExpanded) },
                modifier = Modifier
                    .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                    .fillMaxWidth()
            )
            ExposedDropdownMenu(
                expanded = vehicleMenuExpanded,
                onDismissRequest = { vehicleMenuExpanded = false }
            ) {
                VehicleType.entries.forEach { vt ->
                    DropdownMenuItem(
                        text = { Text(vt.label) },
                        onClick = {
                            viewModel.updateCase { it.copy(vehicleType = vt) }
                            vehicleMenuExpanded = false
                        }
                    )
                }
            }
        }

        HorizontalDivider()

        // 2024+ Reportable Violation Picker
        Text("選擇違規項目（2024新制可檢舉清單）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            ViolationCategory.entries.forEach { cat ->
                FilterChip(
                    selected = selectedCategory == cat,
                    onClick = { selectedCategory = cat },
                    label = { Text(cat.displayName, style = MaterialTheme.typography.labelSmall) }
                )
            }
        }

        val itemsInCat = remember(selectedCategory) {
            ViolationCatalog.REPORTABLE_ITEMS.filter { it.category == selectedCategory }
        }
        itemsInCat.forEach { item ->
            val isSelected = reportCase.violationItemId == item.id
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { viewModel.selectViolationItem(item.id) },
                colors = CardDefaults.cardColors(
                    containerColor = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
                )
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(item.title, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                        Text(item.lawArticle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    }
                    Text(item.evidenceTip, style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        // Violation Description
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("違規事實說明（${reportCase.violationDescription.length}/200）", fontWeight = FontWeight.Bold)
            FilledTonalButton(onClick = { viewModel.regenerateDescription() }) {
                Text("自動產生文字", style = MaterialTheme.typography.labelSmall)
            }
        }

        OutlinedTextField(
            value = reportCase.violationDescription,
            onValueChange = { v -> viewModel.updateCase { it.copy(violationDescription = v) } },
            minLines = 3,
            maxLines = 5,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun PlateCandidateCard(
    candidate: PlateCandidate,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .width(156.dp)
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(
            containerColor = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (!candidate.cropPreviewPath.isNullOrBlank()) {
                AsyncImage(
                    model = File(candidate.cropPreviewPath),
                    contentDescription = candidate.fullPlate,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp)
                        .clip(RoundedCornerShape(6.dp))
                )
            }
            Text(
                candidate.fullPlate,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.ExtraBold,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                "信心 ${(candidate.confidence * 100).toInt()}% · ${candidate.inferredVehicleType.portalKeyword}",
                style = MaterialTheme.typography.labelSmall
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimeAndLocationTab(
    state: EditorUiState,
    viewModel: EditorViewModel
) {
    val context = LocalContext.current
    val reportCase = state.reportCase
    var districtExpanded by remember { mutableStateOf(false) }
    var pastedAddress by remember { mutableStateOf("") }

    val sidecarPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) viewModel.importSidecarGpsFile(uri)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Date & Time Section
        Text("違規發生時間（對應臺中官網格式）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        if (reportCase.timestampSource.isNotBlank()) {
            Text(
                "自動來源：${reportCase.timestampSource}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.secondary
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = reportCase.violationDate,
                onValueChange = { v -> viewModel.updateCase { it.copy(violationDate = v) } },
                label = { Text("違規日期 (YYYY-MM-DD)") },
                placeholder = { Text("2026-12-25") },
                singleLine = true,
                modifier = Modifier.weight(1.2f)
            )
            OutlinedTextField(
                value = reportCase.violationTimeHHmm,
                onValueChange = { v ->
                    viewModel.updateCase { it.copy(violationTimeHHmm = v.filter { ch -> ch.isDigit() }.take(4)) }
                },
                label = { Text("24h 時間 (HHmm)") },
                placeholder = { Text("1432") },
                singleLine = true,
                modifier = Modifier.weight(0.9f)
            )
        }

        val rem = reportCase.remainingReportDays()
        if (rem != null) {
            val isExpired = rem < 0
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = if (isExpired) Color(0xFFFFEBEE) else MaterialTheme.colorScheme.secondaryContainer
                )
            ) {
                Text(
                    text = when {
                        isExpired -> "⚠ 警告：此日期已超過官網受理期限（今天往前 6 天內，已逾期 ${-rem} 天），無法送件。"
                        rem == 0L -> "⚠ 提醒：今日為最後檢舉期限（含違規日共 7 日），請於今日 23:59 前完成送件！"
                        else -> "✓ 符合檢舉期限（官網受理今天往前 6 天內，尚餘 $rem 天可送件）"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isExpired) Color(0xFFC62828) else MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }

        HorizontalDivider()

        // GPS Coordinate & Sidecar Track Section
        Text("GPS 軌跡與地圖定位", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (reportCase.latitude != null && reportCase.longitude != null) {
                    Text(
                        "座標：%.6f, %.6f".format(reportCase.latitude, reportCase.longitude),
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        "來源：${reportCase.gpsSource.ifBlank { "影片解析" }}（軌跡點數：${state.gpsTrack.size}）",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(
                            onClick = {
                                val geoUri = Uri.parse(
                                    "geo:${reportCase.latitude},${reportCase.longitude}?q=${reportCase.latitude},${reportCase.longitude}(違規地點)"
                                )
                                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, geoUri)) }
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Map, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Google地圖確認")
                        }
                        OutlinedButton(
                            onClick = { viewModel.reverseGeocodeCoordinate(reportCase.latitude, reportCase.longitude) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("重新反查門牌")
                        }
                    }
                } else {
                    Text(
                        "影片未內嵌 GPS 軌跡。若您的行車記錄器另存 .nmea / .gpx / .srt 檔，可直接匯入；或直接貼上 Google Maps 地址自動拆解。",
                        style = MaterialTheme.typography.bodySmall
                    )
                }

                OutlinedButton(
                    onClick = { sidecarPicker.launch(arrayOf("*/*")) },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.UploadFile, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("匯入外掛 GPS 軌跡檔 (.nmea / .gpx / .srt)")
                }
            }
        }

        if (state.isInTaichungWarning) {
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF3E0))) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Default.Warning, null, tint = Color(0xFFE65100))
                    Text(
                        "提醒：偵測到的地點似乎非臺中市轄區，請確認是否須改至發生地縣市警察局檢舉。",
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFE65100)
                    )
                }
            }
        }

        // Quick Paste Address Smart Splitter
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = pastedAddress,
                onValueChange = { pastedAddress = it },
                label = { Text("貼上完整地址自動拆解（如 Google 地圖複製）") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            FilledTonalButton(
                onClick = {
                    if (pastedAddress.isNotBlank()) {
                        viewModel.parsePastedAddress(pastedAddress)
                    }
                }
            ) { Text("拆解") }
        }

        // Structured Taichung Portal Address Fields
        Text("臺中檢舉系統地點欄位", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)

        ExposedDropdownMenuBox(
            expanded = districtExpanded,
            onExpandedChange = { districtExpanded = !districtExpanded }
        ) {
            OutlinedTextField(
                value = reportCase.district.ifBlank { "請選擇臺中市行政區" },
                onValueChange = {},
                readOnly = true,
                label = { Text("行政區 (臺中 29 區)") },
                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = districtExpanded) },
                modifier = Modifier
                    .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                    .fillMaxWidth()
            )
            ExposedDropdownMenu(
                expanded = districtExpanded,
                onDismissRequest = { districtExpanded = false }
            ) {
                TaichungDistricts.ALL.forEach { d ->
                    DropdownMenuItem(
                        text = { Text(d) },
                        onClick = {
                            viewModel.updateCase { it.copy(district = d) }
                            districtExpanded = false
                        }
                    )
                }
            }
        }

        OutlinedTextField(
            value = reportCase.road,
            onValueChange = { v -> viewModel.updateCase { it.copy(road = v) } },
            label = { Text("違規路段（例：臺灣大道三段、文心路二段、台74線）") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(
                value = reportCase.lane,
                onValueChange = { v -> viewModel.updateCase { it.copy(lane = v) } },
                label = { Text("巷") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = reportCase.alley,
                onValueChange = { v -> viewModel.updateCase { it.copy(alley = v) } },
                label = { Text("弄") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = reportCase.number,
                onValueChange = { v -> viewModel.updateCase { it.copy(number = v) } },
                label = { Text("號") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = reportCase.subNumber,
                onValueChange = { v -> viewModel.updateCase { it.copy(subNumber = v) } },
                label = { Text("之") },
                singleLine = true,
                modifier = Modifier.weight(0.8f)
            )
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = reportCase.crossRoad,
                onValueChange = { v -> viewModel.updateCase { it.copy(crossRoad = v) } },
                label = { Text("交叉路口（例：朝富路）") },
                singleLine = true,
                modifier = Modifier.weight(1.3f)
            )
            OutlinedTextField(
                value = reportCase.kilometer,
                onValueChange = { v -> viewModel.updateCase { it.copy(kilometer = v) } },
                label = { Text("公里數 (如 14.5)") },
                singleLine = true,
                modifier = Modifier.weight(0.9f)
            )
        }

        OutlinedTextField(
            value = reportCase.locationNote,
            onValueChange = { v -> viewModel.updateCase { it.copy(locationNote = v) } },
            label = { Text("地點備註（如：往沙鹿方向快車道、東向匝道口）") },
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun ReviewAndSubmitTab(
    state: EditorUiState,
    viewModel: EditorViewModel,
    onOpenPortal: () -> Unit
) {
    val context = LocalContext.current
    val reportCase = state.reportCase
    val todayTaipei = LocalDate.now(ReportCase.TAIPEI_ZONE)
    val nowTaipei = LocalTime.now(ReportCase.TAIPEI_ZONE)
    val issues = remember(reportCase, state.packageStatus, todayTaipei) {
        reportCase.validateForTaichungPortal(
            today = todayTaipei,
            nowTime = nowTaipei,
            totalPackageBytesOverride = state.packageStatus.totalBytes,
            videosToExport = state.packageStatus.videosToExport,
            uncutVideos = state.packageStatus.uncutVideos,
            unavailableVideos = state.packageStatus.unavailableVideos
        )
    }
    val blockingIssues = issues.filter { it.isBlocking }
    val warningIssues = issues.filterNot { it.isBlocking }
    var showBlockingWarningDialog by remember { mutableStateOf(false) }
    val reviewExtraVideoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.addExtraEvidenceVideos(uris)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("臺中檢舉系統送件前檢核", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)

        if (issues.isEmpty()) {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Default.CheckCircle, null, tint = MaterialTheme.colorScheme.secondary)
                    Text(
                        "所有臺中警局檢舉必填欄位與檔案規範皆已通過！可直接開啟官網送件。",
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        } else {
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF8E1))) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    blockingIssues.forEach { issue ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Default.Error, null, tint = Color(0xFFC62828), modifier = Modifier.size(18.dp))
                            Text("${issue.field}：${issue.message}", style = MaterialTheme.typography.bodySmall, color = Color(0xFFC62828))
                        }
                    }
                    warningIssues.forEach { issue ->
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Icon(Icons.Default.Warning, null, tint = Color(0xFFE65100), modifier = Modifier.size(18.dp))
                            Text("${issue.field}：${issue.message}", style = MaterialTheme.typography.bodySmall, color = Color(0xFFE65100))
                        }
                    }
                }
            }
        }

        // Case Summary Preview Card
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("案件資料總覽", fontWeight = FontWeight.Bold)
                Text("• 車牌與車種：${reportCase.fullPlate.ifBlank { "未填" }}（${reportCase.vehicleType.label}）")
                Text("• 發生時間：${reportCase.violationDate} ${reportCase.formattedTimeDisplay}")
                Text("• 違規地點：${reportCase.fullAddressSummary.ifBlank { "未填" }}")
                Text("• 違規項目：${ViolationCatalog.findById(reportCase.violationItemId)?.title ?: "未選"}")
                Text("• 事實說明：${reportCase.violationDescription.ifBlank { "未填" }}")
                val fileCount = reportCase.totalEvidenceFileCount()
                val videoCount = reportCase.totalVideoFileCount()
                val totalMb = state.packageStatus.totalBytes / (1024.0 * 1024.0)
                Text("• 佐證素材：$fileCount / 5 檔（合計 ${"%.2f".format(totalMb)} / 100 MB：含 $videoCount 支影片與 ${reportCase.snapshotPaths.size} 張截圖）")
                if (reportCase.portalCaseNumber.isNotBlank()) {
                    Text(
                        "• 已記錄案號：${reportCase.portalCaseNumber}（密碼：${reportCase.portalQueryPassword}）",
                        color = MaterialTheme.colorScheme.secondary,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }

        val mainNeedsExport = state.packageStatus.main?.isPortalReady == false
        if (reportCase.sourceVideoUri.isNotBlank() &&
            (reportCase.exportedVideoPath.isBlank() || mainNeedsExport || state.packageStatus.hasPendingExtras)
        ) {
            FilledTonalButton(
                onClick = { viewModel.exportTrimmedVideo(alsoSaveToGallery = true) },
                enabled = !state.isTrimming,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.ContentCut, null)
                Spacer(Modifier.width(6.dp))
                Text(
                    when {
                        state.isTrimming -> "剪輯中… ${state.trimStage}${(state.trimProgress * 100).toInt()}%"
                        state.packageStatus.hasPendingExtras -> "剪輯 MP4（含其他影片）"
                        mainNeedsExport -> "剪輯 MP4（官網不接受原檔格式）"
                        else -> "剪輯縮短主影片（原檔也可直接上傳）"
                    }
                )
            }
        }

        if (reportCase.totalEvidenceFileCount() < ReportCase.MAX_PORTAL_FILES) {
            OutlinedButton(
                onClick = { reviewExtraVideoPicker.launch(arrayOf("video/*")) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.Add, null)
                Spacer(Modifier.width(6.dp))
                Text("加入其他佐證影片（${reportCase.totalEvidenceFileCount()}/5 檔）")
            }
        }

        Button(
            onClick = {
                if (blockingIssues.isNotEmpty()) {
                    showBlockingWarningDialog = true
                } else {
                    onOpenPortal()
                }
            },
            // The portal would get whatever is finished at that moment
            enabled = !state.isTrimming && state.videoCopyStage.isBlank(),
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
        ) {
            Icon(Icons.AutoMirrored.Filled.Send, null)
            Spacer(Modifier.width(8.dp))
            Text(
                when {
                    state.isTrimming -> "剪輯完成後即可開啟官網"
                    state.videoCopyStage.isNotBlank() -> "影片加入完成後即可開啟官網"
                    else -> "開啟臺中警局檢舉官網（內建一鍵帶入）"
                },
                fontWeight = FontWeight.Bold
            )
        }

        if (showBlockingWarningDialog) {
            AlertDialog(
                onDismissRequest = { showBlockingWarningDialog = false },
                title = { Text("尚有 ${blockingIssues.size} 項必填欄位未完成") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("仍可先開啟臺中官網，但送件前須補齊以下項目：", style = MaterialTheme.typography.bodySmall)
                        blockingIssues.take(5).forEach { issue ->
                            Text("• ${issue.field}：${issue.message}", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                },
                confirmButton = {
                    Button(onClick = {
                        showBlockingWarningDialog = false
                        onOpenPortal()
                    }) { Text("仍然開啟官網") }
                },
                dismissButton = {
                    TextButton(onClick = { showBlockingWarningDialog = false }) { Text("先回去補填") }
                }
            )
        }

        OutlinedButton(
            onClick = {
                val summary = buildString {
                    appendLine("【臺中交通違規檢舉摘要】")
                    appendLine("車牌：${reportCase.fullPlate} (${reportCase.vehicleType.portalKeyword})")
                    appendLine("日期：${reportCase.violationDate}  時間：${reportCase.violationTimeHHmm}")
                    appendLine("地點：${reportCase.fullAddressSummary}")
                    appendLine("違規：${ViolationCatalog.findById(reportCase.violationItemId)?.title.orEmpty()}")
                    appendLine("說明：${reportCase.violationDescription}")
                }
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("檢舉摘要", summary))
                Toast.makeText(context, "已複製完整案件摘要", Toast.LENGTH_SHORT).show()
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(Icons.Default.ContentCopy, null)
            Spacer(Modifier.width(6.dp))
            Text("複製完整文字摘要（供其他瀏覽器貼上）")
        }

        if (state.diagnosticLogs.isNotEmpty()) {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("自動解析日誌", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    state.diagnosticLogs.forEach { log ->
                        Text("· $log", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}
