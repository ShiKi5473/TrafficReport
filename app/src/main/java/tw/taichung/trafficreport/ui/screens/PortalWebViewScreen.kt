package tw.taichung.trafficreport.ui.screens

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import tw.taichung.trafficreport.TrafficReportApp
import tw.taichung.trafficreport.data.model.CaseStatus
import tw.taichung.trafficreport.data.model.ReportCase
import tw.taichung.trafficreport.data.model.ReporterProfile
import tw.taichung.trafficreport.data.model.ViolationCatalog
import tw.taichung.trafficreport.engine.media.PortalUploadPackage
import tw.taichung.trafficreport.engine.portal.PortalAutofillScript
import tw.taichung.trafficreport.engine.portal.PortalAutofiller
import tw.taichung.trafficreport.engine.portal.PortalFillResult
import tw.taichung.trafficreport.engine.portal.TaichungPortalConfig
import java.io.File
import kotlin.coroutines.resume

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun PortalWebViewScreen(
    app: TrafficReportApp,
    caseId: Long,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    var reportCase by remember { mutableStateOf<ReportCase?>(null) }
    var profile by remember { mutableStateOf(ReporterProfile()) }
    var pageProgress by remember { mutableIntStateOf(0) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var showCopySheet by remember { mutableStateOf(false) }
    var showMarkSubmittedDialog by remember { mutableStateOf(false) }
    var showFileAttachDialog by remember { mutableStateOf(false) }
    var singleFileOnly by remember { mutableStateOf(false) }
    var pendingFileCallback by remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }
    var preparedUpload by remember { mutableStateOf(PortalUploadPackage()) }
    var autoAttachPendingUris by remember { mutableStateOf<Array<Uri>?>(null) }
    var isFilling by remember { mutableStateOf(false) }
    var fillJob by remember { mutableStateOf<Job?>(null) }
    var fillResult by remember { mutableStateOf<PortalFillResult.Filled?>(null) }

    LaunchedEffect(caseId) {
        val loaded = app.repository.getCaseById(caseId)
        reportCase = loaded
        profile = app.profileStore.getProfileOnce()
        if (loaded != null) {
            preparedUpload = app.evidencePackager.preparePortalUploadFiles(loaded)
        }
    }

    // Properly forward lifecycle events and destroy WebView + cancel pending file callbacks on leave
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> webViewRef?.onPause()
                Lifecycle.Event.ON_RESUME -> webViewRef?.onResume()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            pendingFileCallback?.onReceiveValue(null)
            pendingFileCallback = null
            webViewRef?.apply {
                stopLoading()
                webChromeClient = null
                webViewClient = WebViewClient()
                loadUrl("about:blank")
                clearFormData()
                removeAllViews()
                destroy()
            }
            webViewRef = null
        }
    }

    BackHandler {
        val wv = webViewRef
        if (wv != null && wv.canGoBack()) {
            wv.goBack()
        } else {
            onBack()
        }
    }

    val systemMultiFilePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        pendingFileCallback?.onReceiveValue(if (uris.isEmpty()) null else uris.toTypedArray())
        pendingFileCallback = null
    }

    val systemSingleFilePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        pendingFileCallback?.onReceiveValue(if (uri == null) null else arrayOf(uri))
        pendingFileCallback = null
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("臺中交通違規檢舉官網", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(
                            reportCase?.fullPlate?.ifBlank { TaichungPortalConfig.PORTAL_HOST } ?: "",
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(onClick = {
                        fillJob?.cancel()
                        fillJob = null
                        isFilling = false
                        webViewRef?.reload()
                    }) {
                        Icon(Icons.Default.Refresh, contentDescription = "重新整理")
                    }
                    IconButton(onClick = {
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(TaichungPortalConfig.PORTAL_REPORT_URL))
                        runCatching { context.startActivity(intent) }
                    }) {
                        Icon(Icons.Default.OpenInBrowser, contentDescription = "外部瀏覽器開啟")
                    }
                }
            )
        },
        bottomBar = {
            Surface(tonalElevation = 4.dp, shadowElevation = 8.dp) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = {
                            val currentCase = reportCase ?: return@Button
                            val wv = webViewRef ?: return@Button
                            // Strictly verify origin before injecting PII autofill script
                            val currentUri = Uri.parse(wv.url.orEmpty())
                            if (currentUri.scheme != "https" ||
                                !currentUri.host.equals(TaichungPortalConfig.PORTAL_HOST, ignoreCase = true)
                            ) {
                                Toast.makeText(
                                    context,
                                    "目前頁面非臺中警局檢舉官網，基於隱私安全已停止自動帶入。",
                                    Toast.LENGTH_LONG
                                ).show()
                                return@Button
                            }

                            fillJob?.cancel()
                            fillJob = scope.launch {
                                isFilling = true
                                try {
                                    when (val result = PortalAutofiller(wv::evaluateJson).fill(currentCase, profile)) {
                                        is PortalFillResult.Failed ->
                                            Toast.makeText(context, result.message, Toast.LENGTH_LONG).show()
                                        is PortalFillResult.Filled -> {
                                            val upload = app.evidencePackager.preparePortalUploadFiles(currentCase)
                                            preparedUpload = upload
                                            val files = upload.files
                                            val extraNotes = upload.leftOutNotes.map { "佐證檔案：$it" }.toMutableList()
                                            var attachedCount = 0
                                            if (files.isNotEmpty()) {
                                                val totalBytes = files.sumOf { it.sizeBytes }
                                                when {
                                                    files.size > TaichungPortalConfig.MAX_FILE_COUNT ->
                                                        extraNotes += "佐證檔案：目前共 ${files.size} 檔，超過官網 5 檔上限，請先回案件頁移除部分檔案"
                                                    totalBytes > ReportCase.MAX_PORTAL_TOTAL_BYTES ->
                                                        extraNotes += "佐證檔案：合計超過 100MB 上限，請先回案件頁剪輯壓縮或刪減檔案"
                                                    else -> {
                                                        autoAttachPendingUris = files.map { it.uri }.toTypedArray()
                                                        val trigger = wv.evaluateJson(PortalAutofillScript.TRIGGER_FILE_PICKER_JS)
                                                        when (trigger?.optString("state")) {
                                                            "already_attached" -> {
                                                                autoAttachPendingUris = null
                                                                val existing = trigger.optInt("count", 0)
                                                                extraNotes += "佐證檔案：官網已附加 $existing 個檔案，未重複上傳"
                                                            }
                                                            "ok" -> {
                                                                var consumed = false
                                                                repeat(10) {
                                                                    if (autoAttachPendingUris == null) {
                                                                        consumed = true
                                                                        return@repeat
                                                                    }
                                                                    delay(100L)
                                                                }
                                                                if (consumed) {
                                                                    attachedCount = files.size
                                                                } else {
                                                                    autoAttachPendingUris = null
                                                                    wv.evaluateJson(PortalAutofillScript.SCROLL_TO_UPLOAD_JS)
                                                                    extraNotes += "佐證檔案（共 ${files.size} 檔）：因網頁安全限制無法自動點擊上傳鈕，畫面已捲至「加入檔案」，點一下即可一鍵帶入全部本案影片與截圖"
                                                                }
                                                            }
                                                            else -> {
                                                                autoAttachPendingUris = null
                                                                extraNotes += "佐證檔案（共 ${files.size} 檔）：請滑至「檔案上傳 → 加入檔案」一鍵帶入本案影片與截圖"
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                            val allNotes = result.notes + extraNotes
                                            if (allNotes.isEmpty() && result.lawChoices.isEmpty()) {
                                                val attachText = if (attachedCount > 0) "，並已自動附加 $attachedCount 個佐證檔案" else ""
                                                Toast.makeText(context, "已帶入 ${result.count} 個欄位$attachText", Toast.LENGTH_LONG).show()
                                            } else {
                                                if (attachedCount > 0) {
                                                    Toast.makeText(context, "已自動附加 $attachedCount 個佐證檔案", Toast.LENGTH_SHORT).show()
                                                }
                                                fillResult = result.copy(notes = allNotes)
                                            }
                                        }
                                    }
                                } finally {
                                    isFilling = false
                                    fillJob = null
                                }
                            }
                        },
                        enabled = !isFilling && reportCase != null,
                        modifier = Modifier.weight(1.3f)
                    ) {
                        Icon(Icons.Default.AutoFixHigh, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text(if (isFilling) "帶入中…" else "一鍵帶入欄位")
                    }

                    FilledTonalButton(
                        onClick = { showCopySheet = true },
                        modifier = Modifier.weight(0.95f)
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text("複製助手")
                    }

                    OutlinedButton(
                        onClick = { showMarkSubmittedDialog = true },
                        modifier = Modifier.weight(0.85f)
                    ) {
                        Icon(Icons.Default.CheckCircle, contentDescription = null)
                        Spacer(Modifier.width(2.dp))
                        Text("已送件")
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.allowFileAccess = false
                        settings.allowContentAccess = true
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                        settings.useWideViewPort = true
                        settings.loadWithOverviewMode = true
                        settings.builtInZoomControls = true
                        settings.displayZoomControls = false

                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): Boolean {
                                val targetUri = request?.url ?: return true
                                val scheme = targetUri.scheme?.lowercase().orEmpty()
                                val host = targetUri.host?.lowercase().orEmpty()
                                // Allow ONLY HTTPS on verified Taichung government domain boundaries inside WebView
                                val isTrustedTaichungDomain = scheme == "https" &&
                                    (host == "taichung.gov.tw" || host.endsWith(".taichung.gov.tw"))
                                if (isTrustedTaichungDomain) {
                                    return false
                                }
                                // Only launch external browser for http/https links; block arbitrary schemes (intent:, tel:, etc.)
                                if (scheme == "https" || scheme == "http") {
                                    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, targetUri)) }
                                }
                                return true
                            }
                        }

                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                pageProgress = newProgress
                            }

                            override fun onShowFileChooser(
                                webView: WebView?,
                                filePathCallback: ValueCallback<Array<Uri>>?,
                                fileChooserParams: FileChooserParams?
                            ): Boolean {
                                pendingFileCallback?.onReceiveValue(null)
                                pendingFileCallback = filePathCallback
                                val isSingleMode = fileChooserParams?.mode == FileChooserParams.MODE_OPEN
                                singleFileOnly = isSingleMode

                                // Auto-attach triggered by our 「一鍵帶入欄位」 button (only for multi-file evidence input)
                                val pendingAuto = autoAttachPendingUris
                                if (!isSingleMode && pendingAuto != null) {
                                    autoAttachPendingUris = null
                                    pendingFileCallback?.onReceiveValue(pendingAuto)
                                    pendingFileCallback = null
                                    return true
                                }

                                if (isSingleMode) {
                                    // Single-file input is for ARC ID photo; never attach dashcam evidence videos here
                                    systemSingleFilePicker.launch(arrayOf("image/*"))
                                } else if (preparedUpload.files.isNotEmpty() || preparedUpload.leftOutNotes.isNotEmpty()) {
                                    showFileAttachDialog = true
                                } else {
                                    systemMultiFilePicker.launch(arrayOf("video/*", "image/*"))
                                }
                                return true
                            }
                        }

                        webViewRef = this
                        loadUrl(TaichungPortalConfig.PORTAL_REPORT_URL)
                    }
                }
            )

            if (pageProgress in 1..99) {
                LinearProgressIndicator(
                    progress = { pageProgress / 100f },
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                )
            }
        }
    }

    fillResult?.let { result ->
        AlertDialog(
            onDismissRequest = { fillResult = null },
            title = { Text("已帶入 ${result.count} 個欄位") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (result.lawChoices.isNotEmpty()) {
                        Text("「違規事實」有多個可能的條款，請選擇符合的一項：", fontWeight = FontWeight.Bold)
                        result.lawChoices.forEach { option ->
                            OutlinedButton(
                                onClick = {
                                    val wv = webViewRef ?: return@OutlinedButton
                                    scope.launch {
                                        if (PortalAutofiller(wv::evaluateJson).selectLaw(option)) {
                                            fillResult = result.copy(lawChoices = emptyList()).takeIf { it.notes.isNotEmpty() }
                                            Toast.makeText(context, "已選擇：${option.text}", Toast.LENGTH_SHORT).show()
                                        } else {
                                            Toast.makeText(context, "無法選擇，請直接在官網頁面選取", Toast.LENGTH_LONG).show()
                                        }
                                    }
                                },
                                modifier = Modifier.fillMaxWidth()
                            ) { Text(option.text) }
                        }
                    }
                    if (result.notes.isNotEmpty()) {
                        Text("以下項目請自行確認：", fontWeight = FontWeight.Bold)
                        result.notes.forEach { Text("• $it", style = MaterialTheme.typography.bodyMedium) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { fillResult = null }) { Text("知道了") } }
        )
    }

    // One-tap attach prepared case evidence files (primary video + extra videos + snapshots)
    if (showFileAttachDialog) {
        val preparedFiles = preparedUpload.files
        val totalBytes = preparedFiles.sumOf { it.sizeBytes }
        val exceedsCount = preparedFiles.size > TaichungPortalConfig.MAX_FILE_COUNT
        val exceeds100Mb = totalBytes > ReportCase.MAX_PORTAL_TOTAL_BYTES

        AlertDialog(
            onDismissRequest = {
                showFileAttachDialog = false
                pendingFileCallback?.onReceiveValue(null)
                pendingFileCallback = null
            },
            title = { Text("選擇要上傳的檢舉佐證檔案") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "已備妥本案素材（共 ${preparedFiles.size} / 5 檔，合計 ${"%.2f".format(totalBytes / (1024.0 * 1024.0))} MB）："
                    )
                    preparedUpload.leftOutNotes.forEach { note ->
                        Text(
                            "⚠ $note",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    if (exceedsCount) {
                        Text(
                            "⚠ 超過臺中 5 個檔案上限，請先返回案件頁移除部分影片或截圖！",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    if (exceeds100Mb) {
                        Text(
                            "⚠ 合計超過臺中 100MB 上限，請先返回降低影片容量或移除部分檔案！",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Bold
                        )
                    }
                    preparedFiles.forEach { item ->
                        val sizeMb = "%.2f".format(item.sizeBytes / (1024.0 * 1024.0))
                        val kind = if (item.isVideo) "影片" else "截圖"
                        Text("• [$kind] ${item.name} ($sizeMb MB)", style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !exceedsCount && !exceeds100Mb && preparedFiles.isNotEmpty(),
                    onClick = {
                        showFileAttachDialog = false
                        val uris = preparedFiles.map { it.uri }.toTypedArray()
                        pendingFileCallback?.onReceiveValue(if (uris.isEmpty()) null else uris)
                        pendingFileCallback = null
                    }
                ) {
                    Text("一鍵帶入全部本案素材（${preparedFiles.size} 檔）")
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    showFileAttachDialog = false
                    systemMultiFilePicker.launch(arrayOf("video/*", "image/*"))
                }) {
                    Text("改從系統相簿挑選")
                }
            }
        )
    }

    // Quick copy bottom sheet (masks National ID on screen & marks PII copies EXTRA_IS_SENSITIVE)
    if (showCopySheet && reportCase != null) {
        val c = reportCase!!
        val vTitle = ViolationCatalog.findById(c.violationItemId)?.title.orEmpty()
        data class CopyField(
            val label: String,
            val value: String,
            val displayValue: String = value,
            val isSensitive: Boolean = false
        )
        val maskedId = if (profile.nationalId.length >= 6) {
            profile.nationalId.take(3) + "****" + profile.nationalId.takeLast(3)
        } else {
            profile.nationalId
        }
        val copyItems = listOf(
            CopyField("車牌前段 (車牌1)", c.platePart1),
            CopyField("車牌後段 (車牌2)", c.platePart2),
            CopyField("完整車牌", c.fullPlate),
            CopyField("違規日期", c.violationDate),
            CopyField("違規時間 (HHmm)", c.violationTimeHHmm),
            CopyField("行政區", c.district),
            CopyField("路段", c.road),
            CopyField("門牌/路口備註", c.locationNote.ifBlank { c.crossRoad.ifBlank { c.number } }),
            CopyField("違規項目", vTitle),
            CopyField("違規事實說明", c.violationDescription),
            CopyField("檢舉人姓名", profile.fullName, isSensitive = true),
            CopyField("身分證字號", profile.nationalId, displayValue = maskedId, isSensitive = true),
            CopyField("聯絡電話", profile.phone, isSensitive = true),
            CopyField("Email", profile.email, isSensitive = true),
            CopyField("通訊地址", profile.address, isSensitive = true)
        ).filter { it.value.isNotBlank() }

        ModalBottomSheet(onDismissRequest = { showCopySheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("點一下即複製該欄位（貼到官網超快）", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    copyItems.forEach { item ->
                        AssistChip(
                            onClick = { copyToClipboard(context, item.label, item.value, item.isSensitive) },
                            label = { Text("${item.label}：${item.displayValue.take(18)}") }
                        )
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    if (showMarkSubmittedDialog && reportCase != null) {
        var caseNo by remember { mutableStateOf(reportCase!!.portalCaseNumber) }
        var queryPwd by remember { mutableStateOf(reportCase!!.portalQueryPassword) }
        AlertDialog(
            onDismissRequest = { showMarkSubmittedDialog = false },
            title = { Text("記錄臺中檢舉案號") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("送件成功後，可將畫面上的案件編號與查詢密碼記錄下來方便日後追蹤。", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(
                        value = caseNo,
                        onValueChange = { caseNo = it },
                        label = { Text("案件編號 (選填)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = queryPwd,
                        onValueChange = { queryPwd = it },
                        label = { Text("查詢密碼 (選填)") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(
                            autoCorrectEnabled = false,
                            keyboardType = KeyboardType.Ascii
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    scope.launch {
                        // The case may have changed since this screen opened
                        val updated = (app.repository.getCaseById(caseId) ?: reportCase!!).copy(
                            status = CaseStatus.SUBMITTED,
                            portalCaseNumber = caseNo.trim(),
                            portalQueryPassword = queryPwd.trim()
                        )
                        app.repository.saveCase(updated)
                        reportCase = updated
                        showMarkSubmittedDialog = false
                        Toast.makeText(context, "已標記為「已送件檢舉」！", Toast.LENGTH_SHORT).show()
                    }
                }) {
                    Text("儲存並標記已送件")
                }
            },
            dismissButton = {
                TextButton(onClick = { showMarkSubmittedDialog = false }) {
                    Text("取消")
                }
            }
        )
    }
}

/** Runs a script that returns a JSON string; null if it timed out or returned anything else. */
private suspend fun WebView.evaluateJson(js: String): JSONObject? = withTimeoutOrNull(5_000L) {
    suspendCancellableCoroutine { cont ->
        evaluateJavascript(js) { raw ->
            val json = runCatching { JSONObject(JSONObject("{\"v\":$raw}").getString("v")) }.getOrNull()
            if (cont.isActive) cont.resume(json)
        }
    }
}

private fun collectExistingPreparedFiles(reportCase: ReportCase?): List<File> {
    if (reportCase == null) return emptyList()
    return buildList {
        if (reportCase.exportedVideoPath.isNotBlank()) {
            val f = File(reportCase.exportedVideoPath)
            if (f.exists() && f.length() > 0L) add(f)
        }
        reportCase.snapshotPaths.forEach { p ->
            if (p.isNotBlank()) {
                val f = File(p)
                if (f.exists() && f.length() > 0L) add(f)
            }
        }
    }
}

private fun copyToClipboard(
    context: Context,
    label: String,
    text: String,
    isSensitive: Boolean = false
) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val clip = ClipData.newPlainText(label, text)
    if (isSensitive && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        clip.description.extras = PersistableBundle().apply {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
        }
    }
    cm.setPrimaryClip(clip)
    Toast.makeText(context, "已複製 $label", Toast.LENGTH_SHORT).show()
}
