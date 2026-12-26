package tw.taichung.trafficreport.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import tw.taichung.trafficreport.data.model.CaseStatus
import tw.taichung.trafficreport.data.model.ReportCase
import tw.taichung.trafficreport.data.model.ViolationCatalog
import tw.taichung.trafficreport.ui.viewmodel.CaseListViewModel
import tw.taichung.trafficreport.ui.viewmodel.UpdateUiState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    viewModel: CaseListViewModel,
    updateState: UpdateUiState = UpdateUiState(),
    onOpenUpdateDialog: () -> Unit = {},
    onOpenCase: (Long) -> Unit,
    onOpenSettings: () -> Unit
) {
    val context = LocalContext.current
    val cases by viewModel.cases.collectAsState()
    val profile by viewModel.profile.collectAsState()
    var showRulesDialog by remember { mutableStateOf(false) }
    var caseToDelete by remember { mutableStateOf<ReportCase?>(null) }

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
            viewModel.createCaseFromVideo(uri, onCreated = onOpenCase)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("臺中交通檢舉小幫手", fontWeight = FontWeight.Bold)
                        Text(
                            "行車記錄器自動解析 · 剪輯 · 臺中官網帶入",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.85f)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    titleContentColor = MaterialTheme.colorScheme.onPrimary,
                    actionIconContentColor = MaterialTheme.colorScheme.onPrimary
                ),
                actions = {
                    IconButton(onClick = { showRulesDialog = true }) {
                        Icon(Icons.Default.Info, contentDescription = "臺中檢舉規範")
                    }
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Default.Settings, contentDescription = "檢舉人資料設定")
                    }
                }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Optional New Version Available Banner
            updateState.availableRelease?.let { release ->
                item {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onOpenUpdateDialog)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Default.SystemUpdate,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onTertiaryContainer
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "發現新版本 ${release.tagName} 可下載更新",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onTertiaryContainer
                                )
                                Text(
                                    "點此查看更新內容並一鍵安裝（目前 v${updateState.currentVersion}）",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onTertiaryContainer
                                )
                            }
                        }
                    }
                }
            }

            // Hero import card
            item {
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer
                    ),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            "一鍵匯入行車記錄器影片",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Text(
                            "自動解析內嵌 GPS / 浮水印時間與座標、AI 離線辨識臺灣車牌、自動反查臺中行政區路段，並依 100MB 規範硬體加速剪輯。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = { videoPicker.launch(arrayOf("video/*")) },
                                modifier = Modifier.weight(1.4f)
                            ) {
                                Icon(Icons.Default.VideoFile, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text("選取影片自動解析")
                            }
                            OutlinedButton(
                                onClick = { viewModel.createBlankCase(onOpenCase) },
                                modifier = Modifier.weight(0.9f)
                            ) {
                                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("空白草稿")
                            }
                        }
                    }
                }
            }

            // Reporter profile readiness pill
            item {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = if (profile.isComplete()) {
                        MaterialTheme.colorScheme.secondaryContainer
                    } else {
                        MaterialTheme.colorScheme.tertiaryContainer
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(onClick = onOpenSettings)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = if (profile.isComplete()) Icons.Default.CheckCircle else Icons.Default.Person,
                            contentDescription = null,
                            tint = if (profile.isComplete()) {
                                MaterialTheme.colorScheme.onSecondaryContainer
                            } else {
                                MaterialTheme.colorScheme.onTertiaryContainer
                            }
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = if (profile.isComplete()) {
                                    "檢舉人個資已加密備妥（${profile.fullName}）"
                                } else {
                                    "尚未設定檢舉人基本資料（建議先填一次）"
                                },
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "僅加密儲存在本機 Keystore，送件時可一鍵帶入臺中檢舉系統",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }

            // Section Header
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        "檢舉案件清單（${cases.size}）",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "官網受理 6 天內（含當日 7 日）",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }

            if (cases.isEmpty()) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 36.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                Icons.Default.DirectionsCar,
                                contentDescription = null,
                                modifier = Modifier.size(48.dp),
                                tint = MaterialTheme.colorScheme.outline
                            )
                            Text(
                                "還沒有檢舉案件",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                "點上方「選取影片自動解析」，或直接從相簿「分享影片」進來即可開始！",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.outline
                            )
                        }
                    }
                }
            } else {
                items(cases, key = { it.id }) { item ->
                    CaseSummaryCard(
                        reportCase = item,
                        onClick = { onOpenCase(item.id) },
                        onDelete = { caseToDelete = item }
                    )
                }
            }
        }
    }

    if (showRulesDialog) {
        AlertDialog(
            onDismissRequest = { showRulesDialog = false },
            title = { Text("臺中市交通違規檢舉須知 (2024新制)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("• 官網：tvrweb.police.taichung.gov.tw", fontWeight = FontWeight.SemiBold)
                    Text("• 上傳規範：合計上限 100MB，最多 5 個檔案（MP4/MOV/JPG/PNG）。")
                    Text("• 期限：違規終了日起含當日 7 日內（官網僅受理今天往前 6 天內），影片/截圖須保留清晰原始時間戳記。")
                    Spacer(Modifier.height(4.dp))
                    Text("以下微罪不開放網路檢舉（請撥 110）：", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.error)
                    ViolationCatalog.NON_REPORTABLE_REMINDERS.forEach { tip ->
                        Text("✗ $tip", style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showRulesDialog = false }) {
                    Text("知道了")
                }
            }
        )
    }

    caseToDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { caseToDelete = null },
            title = { Text("刪除檢舉案件？") },
            text = { Text("將刪除案件「${target.fullPlate.ifBlank { target.sourceVideoName.ifBlank { "未命名草稿" } }}」及其暫存剪輯檔案。") },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.deleteCase(target)
                    caseToDelete = null
                }) {
                    Text("刪除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { caseToDelete = null }) {
                    Text("取消")
                }
            }
        )
    }
}

@Composable
private fun CaseSummaryCard(
    reportCase: ReportCase,
    onClick: () -> Unit,
    onDelete: () -> Unit
) {
    val remainingDays = reportCase.remainingReportDays()
    val violationTitle = ViolationCatalog.findById(reportCase.violationItemId)?.title
        ?: "尚未選擇違規項目"

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(14.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = reportCase.fullPlate.ifBlank { "尚未辨識車牌" },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.ExtraBold,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f)
                )
                StatusBadge(reportCase.status)
                IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = "刪除",
                        tint = MaterialTheme.colorScheme.outline,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Text(
                text = violationTitle,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            Text(
                text = reportCase.fullAddressSummary.ifBlank { "地點尚未確認" },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = buildString {
                        append(reportCase.violationDate.ifBlank { "日期未填" })
                        if (reportCase.formattedTimeDisplay.isNotBlank()) {
                            append(" ").append(reportCase.formattedTimeDisplay)
                        }
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (remainingDays != null && reportCase.status != CaseStatus.SUBMITTED && reportCase.status != CaseStatus.ARCHIVED) {
                    val (bg, fg, label) = when {
                        remainingDays < 0 -> Triple(Color(0xFFFFEBEE), Color(0xFFC62828), "已逾受理期限")
                        remainingDays == 0L -> Triple(Color(0xFFFFF3E0), Color(0xFFE65100), "急！今日截止")
                        remainingDays <= 2 -> Triple(Color(0xFFFFF3E0), Color(0xFFE65100), "急！剩 $remainingDays 天")
                        else -> Triple(Color(0xFFE8F5E9), Color(0xFF1B5E20), "剩餘 $remainingDays 天")
                    }
                    Surface(color = bg, shape = RoundedCornerShape(8.dp)) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (remainingDays <= 2) {
                                Icon(Icons.Default.Warning, null, tint = fg, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(3.dp))
                            }
                            Text(label, color = fg, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                        }
                    }
                } else if (reportCase.portalCaseNumber.isNotBlank()) {
                    Text(
                        "案號：${reportCase.portalCaseNumber}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.secondary,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusBadge(status: CaseStatus) {
    val (bg, fg) = when (status) {
        CaseStatus.DRAFT -> MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
        CaseStatus.READY_TO_SUBMIT -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
        CaseStatus.SUBMITTED -> MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
        CaseStatus.ARCHIVED -> MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.outline
    }
    Surface(color = bg, shape = RoundedCornerShape(8.dp)) {
        Text(
            text = status.label,
            color = fg,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}
