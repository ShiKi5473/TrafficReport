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
    val isSavedToast: Boolean = false
)

class SettingsViewModel(private val app: TrafficReportApp) : ViewModel() {

    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            app.profileStore.profileFlow.collect { loaded ->
                _uiState.update { it.copy(profile = loaded) }
            }
        }
    }

    fun updateDraft(transform: (ReporterProfile) -> ReporterProfile) {
        _uiState.update { it.copy(profile = transform(it.profile), isSavedToast = false) }
    }

    fun save() {
        viewModelScope.launch {
            app.profileStore.saveProfile(_uiState.value.profile)
            _uiState.update { it.copy(isSavedToast = true) }
        }
    }

    fun clearPii() {
        viewModelScope.launch {
            app.profileStore.clearPersonalInfo()
            _uiState.update {
                it.copy(
                    profile = it.profile.copy(
                        fullName = "",
                        nationalId = "",
                        phone = "",
                        email = "",
                        address = ""
                    ),
                    isSavedToast = true
                )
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
