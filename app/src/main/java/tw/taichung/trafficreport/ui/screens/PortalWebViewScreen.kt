package tw.taichung.trafficreport.ui.screens

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import kotlinx.coroutines.launch
import org.json.JSONObject
import tw.taichung.trafficreport.TrafficReportApp
import tw.taichung.trafficreport.data.model.CaseStatus
import tw.taichung.trafficreport.data.model.ReportCase
import tw.taichung.trafficreport.data.model.ReporterProfile
import tw.taichung.trafficreport.data.model.ViolationCatalog
import tw.taichung.trafficreport.engine.portal.PortalAutofillScript
import tw.taichung.trafficreport.engine.portal.TaichungPortalConfig
import java.io.File

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun PortalWebViewScreen(
    app: TrafficReportApp,
    caseId: Long,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var reportCase by remember { mutableStateOf<ReportCase?>(null) }
    var profile by remember { mutableStateOf(ReporterProfile()) }
    var pageProgress by remember { mutableIntStateOf(0) }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var showCopySheet by remember { mutableStateOf(false) }
    var showMarkSubmittedDialog by remember { mutableStateOf(false) }
    var showFileAttachDialog by remember { mutableStateOf(false) }
    var pendingFileCallback by remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }

    LaunchedEffect(caseId) {
        reportCase = app.repository.getCaseById(caseId)
        profile = app.profileStore.getProfileOnce()
    }

    val systemFilePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        pendingFileCallback?.onReceiveValue(uris.toTypedArray())
        pendingFileCallback = null
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("臺中交通違規檢舉官網", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Text(
                            reportCase?.fullPlate?.ifBlank { "tvrweb.police.taichung.gov.tw" } ?: "",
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
                    IconButton(onClick = { webViewRef?.reload() }) {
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
                            val js = PortalAutofillScript.buildAutofillJs(currentCase, profile)
                            webViewRef?.evaluateJavascript(js) { rawResult ->
                                val msg = runCatching {
                                    // evaluateJavascript returns a JSON-encoded string of our JSON string
                                    val unquoted = JSONObject("{\"v\":$rawResult}").getString("v")
                                    val obj = JSONObject(unquoted)
                                    val count = obj.optInt("count", 0)
                                    if (count > 0) {
                                        "已自動帶入 $count 個欄位！請確認下拉選單、勾選聲明與輸入驗證碼。"
                                    } else {
                                        "此頁面尚無可帶入欄位（請先進入「交通違規檢舉」填表頁再點一次）"
                                    }
                                }.getOrElse { "已送出帶入指令，請確認頁面欄位" }
                                Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                            }
                        },
                        modifier = Modifier.weight(1.3f)
                    ) {
                        Icon(Icons.Default.AutoFixHigh, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text("一鍵帶入欄位")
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
                                val host = request?.url?.host.orEmpty()
                                // Keep Taichung police domains inside WebView, open unrelated links externally
                                if (host.endsWith("police.taichung.gov.tw") || host.endsWith("taichung.gov.tw")) {
                                    return false
                                }
                                request?.url?.let { externalUri ->
                                    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, externalUri)) }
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
                                val cur = reportCase
                                val hasPreparedFiles = cur != null &&
                                    (cur.exportedVideoPath.isNotBlank() || cur.snapshotPaths.isNotEmpty())
                                if (hasPreparedFiles) {
                                    showFileAttachDialog = true
                                } else {
                                    systemFilePicker.launch(arrayOf("video/*", "image/*"))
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

    // One-tap attach prepared case evidence files to the portal <input type="file">!
    if (showFileAttachDialog) {
        val current = reportCase
        val preparedFiles = buildList {
            if (current != null && current.exportedVideoPath.isNotBlank()) {
                val f = File(current.exportedVideoPath)
                if (f.exists()) add(f)
            }
            current?.snapshotPaths?.forEach { p ->
                val f = File(p)
                if (f.exists()) add(f)
            }
        }
        AlertDialog(
            onDismissRequest = {
                showFileAttachDialog = false
                pendingFileCallback?.onReceiveValue(null)
                pendingFileCallback = null
            },
            title = { Text("選擇要上傳的檢舉佐證檔案") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("已為您備妥本案剪輯影片與截圖（共 ${preparedFiles.size} 個檔案）：")
                    preparedFiles.forEach { file ->
                        Text("• ${file.name} (${"%.1f".format(file.length() / (1024.0 * 1024.0))} MB)", style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    showFileAttachDialog = false
                    val authority = "${context.packageName}.fileprovider"
                    val uris = preparedFiles.mapNotNull { f ->
                        runCatching { FileProvider.getUriForFile(context, authority, f) }.getOrNull()
                    }.toTypedArray()
                    pendingFileCallback?.onReceiveValue(uris)
                    pendingFileCallback = null
                }) {
                    Text("一鍵帶入全部本案素材")
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    showFileAttachDialog = false
                    systemFilePicker.launch(arrayOf("video/*", "image/*"))
                }) {
                    Text("改從系統相簿挑選")
                }
            }
        )
    }

    // Quick copy bottom sheet for effortless manual fallback
    if (showCopySheet && reportCase != null) {
        val c = reportCase!!
        val vTitle = ViolationCatalog.findById(c.violationItemId)?.title.orEmpty()
        val copyItems = listOf(
            "車牌前段 (車牌1)" to c.platePart1,
            "車牌後段 (車牌2)" to c.platePart2,
            "完整車牌" to c.fullPlate,
            "違規日期" to c.violationDate,
            "違規時間 (HHmm)" to c.violationTimeHHmm,
            "行政區" to c.district,
            "路段" to c.road,
            "門牌/路口備註" to c.locationNote.ifBlank { c.crossRoad.ifBlank { c.number } },
            "違規項目" to vTitle,
            "違規事實說明" to c.violationDescription,
            "檢舉人姓名" to profile.fullName,
            "身分證字號" to profile.nationalId,
            "聯絡電話" to profile.phone,
            "Email" to profile.email,
            "通訊地址" to profile.address
        ).filter { it.second.isNotBlank() }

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
                    copyItems.forEach { (label, value) ->
                        AssistChip(
                            onClick = { copyToClipboard(context, label, value) },
                            label = { Text("$label：${value.take(18)}") }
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
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(onClick = {
                    val updated = reportCase!!.copy(
                        status = CaseStatus.SUBMITTED,
                        portalCaseNumber = caseNo.trim(),
                        portalQueryPassword = queryPwd.trim()
                    )
                    scope.launch {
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

private fun copyToClipboard(context: Context, label: String, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(context, "已複製 $label", Toast.LENGTH_SHORT).show()
}
