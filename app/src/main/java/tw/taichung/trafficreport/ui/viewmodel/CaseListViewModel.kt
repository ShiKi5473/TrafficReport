package tw.taichung.trafficreport.ui.viewmodel

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tw.taichung.trafficreport.TrafficReportApp
import tw.taichung.trafficreport.data.model.ReportCase
import tw.taichung.trafficreport.data.model.ReporterProfile
import tw.taichung.trafficreport.data.model.VideoMoment

class CaseListViewModel(private val app: TrafficReportApp) : ViewModel() {

    val cases: StateFlow<List<ReportCase>> = app.repository.observeAllCases()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val profile: StateFlow<ReporterProfile> = app.profileStore.profileFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ReporterProfile())

    fun createCaseFromVideo(
        videoUri: Uri,
        isTemporaryShare: Boolean = false,
        moment: VideoMoment? = null,
        onCreated: (Long) -> Unit
    ) {
        viewModelScope.launch {
            val displayName = withContext(Dispatchers.IO) {
                app.dashcamAnalyzer.queryDisplayName(videoUri)
            }
            val initialCase = ReportCase(
                sourceVideoUri = videoUri.toString(),
                sourceVideoName = displayName
            ).withMoment(moment)
            val id = app.repository.saveCase(initialCase)

            // ACTION_SEND grants are temporary and expire on process restart; copy to app-private storage
            if (isTemporaryShare) {
                val ext = displayName.substringAfterLast('.', "mp4")
                val copied = app.evidencePackager.persistSharedSourceVideo(videoUri, id, ext)
                if (copied != null) {
                    app.repository.saveCase(
                        initialCase.copy(
                            id = id,
                            sourceVideoUri = Uri.fromFile(copied).toString()
                        )
                    )
                }
            }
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
