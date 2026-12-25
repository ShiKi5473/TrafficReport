package tw.taichung.trafficreport.ui.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tw.taichung.trafficreport.TrafficReportApp
import tw.taichung.trafficreport.data.model.ReporterProfile

data class SettingsUiState(
    val profile: ReporterProfile = ReporterProfile(),
    val piiEdited: Boolean = false,
    val snackbarMessage: String? = null
)

class SettingsViewModel(private val app: TrafficReportApp) : ViewModel() {

    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            val loaded = app.profileStore.getProfileOnce()
            _uiState.update { it.copy(profile = loaded, piiEdited = false) }
        }
    }

    fun updatePiiDraft(transform: (ReporterProfile) -> ReporterProfile) {
        _uiState.update { it.copy(profile = transform(it.profile), piiEdited = true) }
    }

    fun updatePreferenceDraft(transform: (ReporterProfile) -> ReporterProfile) {
        _uiState.update { it.copy(profile = transform(it.profile)) }
    }

    fun dismissSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    fun save() {
        val current = _uiState.value
        viewModelScope.launch {
            val result = runCatching {
                app.profileStore.saveProfile(current.profile, overwritePii = current.piiEdited)
            }
            _uiState.update {
                if (result.isSuccess) {
                    it.copy(piiEdited = false, snackbarMessage = "設定已加密儲存至本機！")
                } else {
                    it.copy(snackbarMessage = "儲存失敗：${result.exceptionOrNull()?.message ?: "Keystore 錯誤"}")
                }
            }
        }
    }

    fun clearPii() {
        viewModelScope.launch {
            val result = runCatching { app.profileStore.clearPersonalInfo() }
            _uiState.update {
                if (result.isSuccess) {
                    it.copy(
                        profile = it.profile.copy(
                            fullName = "",
                            nationalId = "",
                            phone = "",
                            email = "",
                            address = ""
                        ),
                        piiEdited = false,
                        snackbarMessage = "已清除本機儲存的檢舉人個資"
                    )
                } else {
                    it.copy(snackbarMessage = "清除個資失敗，請重試")
                }
            }
        }
    }

    class Factory(private val app: TrafficReportApp) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return SettingsViewModel(app) as T
        }
    }
}
