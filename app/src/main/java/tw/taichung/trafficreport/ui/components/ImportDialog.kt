package tw.taichung.trafficreport.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import tw.taichung.trafficreport.ui.viewmodel.ImportUiState

/** Progress of videos coming in from another app, and what went wrong with them. */
@Composable
fun ImportDialog(
    state: ImportUiState,
    onCancel: () -> Unit,
    onDismissNotice: () -> Unit
) {
    val progress = state.progress
    if (progress != null) {
        AlertDialog(
            onDismissRequest = {},
            // A stray tap must not throw away a long copy
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
            title = { Text("正在匯入影片") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (progress.fraction != null) {
                        LinearProgressIndicator(progress = { progress.fraction }, modifier = Modifier.fillMaxWidth())
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    val percent = progress.fraction?.let { " · ${(it * 100).toInt()}%" }.orEmpty()
                    Text(if (progress.current == 0) "準備中…" else "第 ${progress.current} / ${progress.count} 支$percent")
                    Text("完成後會自動開啟案件，請先停留在這個畫面。")
                }
            },
            confirmButton = { TextButton(onClick = onCancel) { Text("取消匯入") } }
        )
    } else if (state.notice != null) {
        AlertDialog(
            onDismissRequest = onDismissNotice,
            title = { Text("影片匯入") },
            text = { Text(state.notice) },
            confirmButton = { TextButton(onClick = onDismissNotice) { Text("知道了") } }
        )
    }
}
