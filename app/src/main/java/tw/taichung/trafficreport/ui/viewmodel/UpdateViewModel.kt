package tw.taichung.trafficreport.ui.viewmodel

import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tw.taichung.trafficreport.BuildConfig
import tw.taichung.trafficreport.TrafficReportApp
import tw.taichung.trafficreport.engine.update.ReleaseInfo
import tw.taichung.trafficreport.engine.update.UpdateCheckResult
import java.io.File

data class UpdateUiState(
    val currentVersion: String = BuildConfig.VERSION_NAME,
    val autoCheckEnabled: Boolean = true,
    val isChecking: Boolean = false,
    val availableRelease: ReleaseInfo? = null,
    val showDialog: Boolean = false,
    val isDownloading: Boolean = false,
    val downloadProgress: Float = 0f,
    val downloadedApkFile: File? = null,
    val needsInstallPermissionPrompt: Boolean = false,
    val statusMessage: String? = null
)

class UpdateViewModel(private val app: TrafficReportApp) : ViewModel() {

    private val _uiState = MutableStateFlow(UpdateUiState())
    val uiState: StateFlow<UpdateUiState> = _uiState.asStateFlow()

    private var startupChecked = false
    private var downloadJob: Job? = null

    init {
        viewModelScope.launch {
            app.updatePrefsStore.prefsFlow.collect { prefs ->
                _uiState.update { it.copy(autoCheckEnabled = prefs.autoCheckEnabled) }
            }
        }
    }

    /**
     * Silently checks GitHub Releases on app startup (at most once every 6 hours).
     */
    fun checkOnStartupIfDue() {
        if (startupChecked) return
        startupChecked = true
        viewModelScope.launch {
            val prefs = app.updatePrefsStore.getOnce()
            if (!prefs.autoCheckEnabled) return@launch
            val elapsed = System.currentTimeMillis() - prefs.lastCheckedAtMillis
            if (prefs.lastCheckedAtMillis > 0L && elapsed in 0L until AUTO_CHECK_INTERVAL_MS) {
                return@launch
            }
            performCheck(isManual = false, ignoredTag = prefs.ignoredTag)
        }
    }

    fun checkNowManual() {
        viewModelScope.launch {
            app.updatePrefsStore.clearIgnoredTag()
            performCheck(isManual = true, ignoredTag = "")
        }
    }

    private suspend fun performCheck(isManual: Boolean, ignoredTag: String) {
        if (_uiState.value.isChecking) return
        _uiState.update { it.copy(isChecking = true, statusMessage = if (isManual) "正在連線 GitHub 檢查最新版本..." else null) }

        val result = app.updateChecker.checkLatestRelease()
        app.updatePrefsStore.recordCheckTimestamp()

        when (result) {
            is UpdateCheckResult.UpdateAvailable -> {
                val shouldPopup = isManual || !result.release.tagName.equals(ignoredTag, ignoreCase = true)
                _uiState.update {
                    it.copy(
                        isChecking = false,
                        availableRelease = result.release,
                        showDialog = shouldPopup,
                        statusMessage = if (isManual) "發現新版本 ${result.release.tagName}！" else null
                    )
                }
            }
            is UpdateCheckResult.UpToDate -> {
                _uiState.update {
                    it.copy(
                        isChecking = false,
                        availableRelease = null,
                        statusMessage = if (isManual) "目前已經是最新版本 (v${BuildConfig.VERSION_NAME})" else null
                    )
                }
            }
            is UpdateCheckResult.Error -> {
                _uiState.update {
                    it.copy(
                        isChecking = false,
                        statusMessage = if (isManual) result.message else null
                    )
                }
            }
        }
    }

    fun setAutoCheckEnabled(enabled: Boolean) {
        viewModelScope.launch {
            app.updatePrefsStore.setAutoCheckEnabled(enabled)
        }
    }

    fun openUpdateDialog() {
        if (_uiState.value.availableRelease != null) {
            _uiState.update { it.copy(showDialog = true) }
        }
    }

    fun dismissDialog() {
        if (!_uiState.value.isDownloading) {
            _uiState.update { it.copy(showDialog = false, needsInstallPermissionPrompt = false) }
        }
    }

    fun ignoreAvailableRelease() {
        val tag = _uiState.value.availableRelease?.tagName ?: return
        viewModelScope.launch {
            app.updatePrefsStore.ignoreTag(tag)
            _uiState.update { it.copy(showDialog = false, availableRelease = null) }
        }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    fun downloadAndPrepareInstall(onLaunchIntent: (Intent) -> Unit) {
        val release = _uiState.value.availableRelease ?: return
        if (_uiState.value.isDownloading) return

        // If already downloaded for this release, trigger install directly
        val existing = _uiState.value.downloadedApkFile
        if (existing != null && existing.exists()) {
            triggerInstall(existing, onLaunchIntent)
            return
        }

        downloadJob?.cancel()
        downloadJob = viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isDownloading = true,
                    downloadProgress = 0.02f,
                    needsInstallPermissionPrompt = false,
                    statusMessage = null
                )
            }
            try {
                val apkFile = app.apkDownloader.downloadApk(release) { progress ->
                    _uiState.update { it.copy(downloadProgress = progress) }
                }
                _uiState.update {
                    it.copy(
                        isDownloading = false,
                        downloadProgress = 1f,
                        downloadedApkFile = apkFile
                    )
                }
                triggerInstall(apkFile, onLaunchIntent)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                _uiState.update {
                    it.copy(
                        isDownloading = false,
                        downloadProgress = 0f,
                        statusMessage = "下載更新失敗：${e.message ?: "請稍後重試"}"
                    )
                }
            }
        }
    }

    fun cancelDownload() {
        downloadJob?.cancel()
        downloadJob = null
        _uiState.update { it.copy(isDownloading = false, downloadProgress = 0f) }
    }

    fun retryInstallDownloaded(onLaunchIntent: (Intent) -> Unit) {
        val file = _uiState.value.downloadedApkFile ?: return
        if (file.exists()) {
            triggerInstall(file, onLaunchIntent)
        }
    }

    private fun triggerInstall(apkFile: File, onLaunchIntent: (Intent) -> Unit) {
        if (!app.apkDownloader.canRequestPackageInstalls()) {
            _uiState.update { it.copy(needsInstallPermissionPrompt = true) }
            onLaunchIntent(app.apkDownloader.buildInstallPermissionSettingsIntent())
            return
        }
        _uiState.update { it.copy(needsInstallPermissionPrompt = false) }
        onLaunchIntent(app.apkDownloader.buildInstallApkIntent(apkFile))
    }

    companion object {
        private const val AUTO_CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L // 6 hours
    }

    class Factory(private val app: TrafficReportApp) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return UpdateViewModel(app) as T
        }
    }
}
