package tw.taichung.trafficreport.ui.components

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import tw.taichung.trafficreport.ui.viewmodel.UpdateUiState
import tw.taichung.trafficreport.ui.viewmodel.UpdateViewModel

@Composable
fun UpdateDialog(
    state: UpdateUiState,
    viewModel: UpdateViewModel
) {
    val release = state.availableRelease ?: return
    if (!state.showDialog) return
    val context = LocalContext.current

    val sizeMb = if (release.apkSizeBytes > 0L) {
        "（%.1f MB）".format(release.apkSizeBytes / (1024.0 * 1024.0))
    } else {
        ""
    }

    AlertDialog(
        onDismissRequest = { viewModel.dismissDialog() },
        title = {
            Column {
                Text("發現新版本 ${release.tagName}", fontWeight = FontWeight.Bold)
                Text(
                    "目前版本 v${state.currentVersion} → ${release.tagName}$sizeMb",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("更新內容：", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                Text(release.releaseNotes, style = MaterialTheme.typography.bodySmall)

                if (state.isDownloading) {
                    Spacer(Modifier.height(4.dp))
                    LinearProgressIndicator(
                        progress = { state.downloadProgress },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        "正在從 GitHub 安全下載更新檔... ${(state.downloadProgress * 100).toInt()}%",
                        style = MaterialTheme.typography.labelMedium
                    )
                }

                if (state.needsInstallPermissionPrompt) {
                    Text(
                        "請在系統設定中開啟「允許安裝未知應用程式」，返回後點擊下方「立即安裝」即可原地升級（保留所有案件與加密設定）。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        fontWeight = FontWeight.SemiBold
                    )
                }

                if (!state.statusMessage.isNullOrBlank() && state.statusMessage.contains("失敗")) {
                    Text(
                        state.statusMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            if (state.isDownloading) {
                OutlinedButton(onClick = { viewModel.cancelDownload() }) {
                    Text("取消下載")
                }
            } else if (state.downloadedApkFile != null && state.downloadedApkFile.exists()) {
                Button(onClick = {
                    viewModel.retryInstallDownloaded { intent ->
                        runCatching { context.startActivity(intent) }
                    }
                }) {
                    Text("立即安裝更新")
                }
            } else {
                Button(onClick = {
                    viewModel.downloadAndPrepareInstall { intent ->
                        runCatching { context.startActivity(intent) }
                    }
                }) {
                    Text("下載並安裝")
                }
            }
        },
        dismissButton = {
            if (!state.isDownloading) {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(release.htmlUrl)))
                        }
                    }) {
                        Text("GitHub")
                    }
                    TextButton(onClick = { viewModel.ignoreAvailableRelease() }) {
                        Text("略過此版")
                    }
                }
            }
        }
    )
}
