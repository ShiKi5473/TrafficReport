package tw.taichung.trafficreport.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Switch
import tw.taichung.trafficreport.BuildConfig
import tw.taichung.trafficreport.data.model.ReporterProfile
import tw.taichung.trafficreport.ui.viewmodel.SettingsViewModel
import tw.taichung.trafficreport.ui.viewmodel.UpdateViewModel
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    updateViewModel: UpdateViewModel,
    onBack: () -> Unit
) {
    val state by viewModel.uiState.collectAsState()
    val updateState by updateViewModel.uiState.collectAsState()
    val profile = state.profile
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(state.snackbarMessage) {
        val msg = state.snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.dismissSnackbar()
    }

    LaunchedEffect(updateState.statusMessage) {
        val msg = updateState.statusMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        updateViewModel.clearStatusMessage()
    }

    val idNotBlank = profile.nationalId.isNotBlank()
    val idValid = !idNotBlank || ReporterProfile.isValidTaiwanIdOrArc(profile.nationalId)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("檢舉人資料與剪輯設定") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
            ) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Default.Lock, contentDescription = null)
                    Text(
                        "臺中市檢舉系統採實名制。此處填寫的個人資料採用 Android Keystore AES-256-GCM 僅加密存於本機，絕不上傳任何第三方伺服器。",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }

            Text("檢舉人基本資料", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)

            OutlinedTextField(
                value = profile.fullName,
                onValueChange = { v -> viewModel.updatePiiDraft { it.copy(fullName = v) } },
                label = { Text("真實姓名") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = profile.nationalId,
                onValueChange = { v -> viewModel.updatePiiDraft { it.copy(nationalId = v.uppercase().take(10)) } },
                label = { Text("身分證字號 / 居留證號 (例：A123456789)") },
                isError = !idValid,
                supportingText = {
                    if (!idValid) {
                        Text("格式或檢查碼不正確，請確認 10 碼身分證字號")
                    }
                },
                keyboardOptions = KeyboardOptions(
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Ascii
                ),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = profile.phone,
                onValueChange = { v -> viewModel.updatePiiDraft { it.copy(phone = v) } },
                label = { Text("聯絡電話 / 手機") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = profile.email,
                onValueChange = { v -> viewModel.updatePiiDraft { it.copy(email = v) } },
                label = { Text("電子郵件 (接收警方處理結果通知)") },
                keyboardOptions = KeyboardOptions(
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Email
                ),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = profile.address,
                onValueChange = { v -> viewModel.updatePiiDraft { it.copy(address = v) } },
                label = { Text("通訊地址") },
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(Modifier.height(6.dp))
            Text("智慧剪輯預設參數", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)

            Column {
                val padVal = profile.defaultTrimPaddingSeconds.coerceIn(5, 30)
                Text(
                    "違規時刻前後自動保留秒數：前後 $padVal 秒（共 ${padVal * 2} 秒）",
                    style = MaterialTheme.typography.bodyMedium
                )
                Slider(
                    value = padVal.toFloat(),
                    onValueChange = { v ->
                        viewModel.updatePreferenceDraft { it.copy(defaultTrimPaddingSeconds = v.roundToInt()) }
                    },
                    valueRange = 5f..30f,
                    steps = 4
                )
            }

            Column {
                val mbVal = profile.targetMaxVideoSizeMb.coerceIn(20, 85)
                Text(
                    "單支影片壓縮容量上限：$mbVal MB（臺中總上限 100 MB）",
                    style = MaterialTheme.typography.bodyMedium
                )
                Slider(
                    value = mbVal.toFloat(),
                    onValueChange = { v ->
                        viewModel.updatePreferenceDraft { it.copy(targetMaxVideoSizeMb = v.roundToInt()) }
                    },
                    valueRange = 20f..85f,
                    steps = 12
                )
            }

            Button(
                onClick = { viewModel.save() },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("加密儲存設定")
            }

            OutlinedButton(
                onClick = { viewModel.clearPii() },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("清除本機檢舉人個資", color = MaterialTheme.colorScheme.error)
            }

            Spacer(Modifier.height(8.dp))
            HorizontalDivider()
            Spacer(Modifier.height(4.dp))

            Text("應用程式版本與自動更新", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("目前版本：v${updateState.currentVersion}", fontWeight = FontWeight.SemiBold)
                            Text(
                                "更新來源：GitHub (${BuildConfig.GITHUB_OWNER}/${BuildConfig.GITHUB_REPO})",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("啟動時自動檢查更新", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "每 6 小時自動檢查 GitHub Releases 是否有新版 APK",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = updateState.autoCheckEnabled,
                            onCheckedChange = { updateViewModel.setAutoCheckEnabled(it) }
                        )
                    }

                    FilledTonalButton(
                        onClick = { updateViewModel.checkNowManual() },
                        enabled = !updateState.isChecking,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (updateState.isChecking) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("檢查中...")
                        } else {
                            Icon(Icons.Default.SystemUpdate, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text("立即檢查 GitHub 新版本")
                        }
                    }
                }
            }
        }
    }
}
