package tw.taichung.trafficreport.ui.viewmodel

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import tw.taichung.trafficreport.TrafficReportApp
import tw.taichung.trafficreport.data.model.ReportCase
import tw.taichung.trafficreport.data.model.ReporterProfile

class CaseListViewModel(private val app: TrafficReportApp) : ViewModel() {

    val cases: StateFlow<List<ReportCase>> = app.repository.observeAllCases()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val profile: StateFlow<ReporterProfile> = app.profileStore.profileFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ReporterProfile())

    fun createCaseFromVideo(videoUri: Uri, onCreated: (Long) -> Unit) {
        viewModelScope.launch {
            val displayName = app.dashcamAnalyzer.queryDisplayName(videoUri)
            val newCase = ReportCase(
                sourceVideoUri = videoUri.toString(),
                sourceVideoName = displayName
            )
            val id = app.repository.saveCase(newCase)
            onCreated(id)
        }
    }

    fun createBlankCase(onCreated: (Long) -> Unit) {
        viewModelScope.launch {
            val id = app.repository.saveCase(ReportCase())
            onCreated(id)
        }
    }

    fun deleteCase(reportCase: ReportCase) {
        viewModelScope.launch {
            app.repository.deleteCase(reportCase)
        }
    }

    class Factory(private val app: TrafficReportApp) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return CaseListViewModel(app) as T
        }
    }
}
