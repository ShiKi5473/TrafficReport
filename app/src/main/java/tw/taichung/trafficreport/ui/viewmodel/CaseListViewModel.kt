package tw.taichung.trafficreport.ui.viewmodel

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import tw.taichung.trafficreport.SharedVideos
import tw.taichung.trafficreport.TrafficReportApp
import tw.taichung.trafficreport.data.model.ReportCase
import tw.taichung.trafficreport.data.model.ReporterProfile
import tw.taichung.trafficreport.engine.media.ImportException
import tw.taichung.trafficreport.engine.media.ImportProgress
import tw.taichung.trafficreport.engine.media.StagedVideos
import java.io.File

/** Bringing in videos another app shared. It lives here rather than in the screen, so rotating the phone keeps it. */
data class ImportUiState(
    val progress: ImportProgress? = null,
    /** The finished case, to be opened once. */
    val finishedCaseId: Long? = null,
    /** What went wrong, until the user has read it. */
    val notice: String? = null
)

class CaseListViewModel(private val app: TrafficReportApp) : ViewModel() {

    val cases: StateFlow<List<ReportCase>> = app.repository.observeAllCases()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val profile: StateFlow<ReporterProfile> = app.profileStore.profileFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ReporterProfile())

    private val _importState = MutableStateFlow(ImportUiState())
    val importState: StateFlow<ImportUiState> = _importState.asStateFlow()

    /** The running import, followed by the ones waiting for it. Only touched on the main thread. */
    private val imports = LinkedHashMap<SharedVideos, Job>()

    init {
        // Copies left behind when the app was killed during an import
        viewModelScope.launch {
            val foundCopies = app.evidencePackager.importMutex.withLock { app.evidencePackager.clearImportFolders() }
            if (foundCopies && imports.isEmpty()) {
                _importState.update { it.copy(notice = "上次匯入影片時 App 被關閉，沒有建立案件，請重新分享影片。") }
            }
        }
    }

    /** Starts a case from a video picked in this app, which stays readable where it is. */
    fun createCaseFromVideo(videoUri: Uri, onCreated: (Long) -> Unit) {
        viewModelScope.launch {
            val displayName = withContext(Dispatchers.IO) {
                app.dashcamAnalyzer.queryDisplayName(videoUri)
            }
            onCreated(app.repository.saveCase(ReportCase(sourceVideoUri = videoUri.toString(), sourceVideoName = displayName)))
        }
    }

    /**
     * Starts a case from videos shared by another app; the first one is the primary video. The case only appears once
     * all its files are copied, so nobody can open and edit a half-imported one.
     */
    fun importSharedVideos(shared: SharedVideos) {
        // The same share can arrive twice, for example after a double tap in the other app
        if (shared.uris.isEmpty() || shared in imports) return
        val packager = app.evidencePackager
        viewModelScope.launch {
            val job = coroutineContext.job
            imports[shared] = job
            if (imports.size == 1) _importState.update { it.copy(progress = waitingProgress(), notice = null) }
            try {
                packager.importMutex.withLock {
                    try {
                        val staged = packager.stageSharedVideos(shared.uris) { progress ->
                            // A cancelled copy may still report once more
                            _importState.update { if (job.isActive) it.copy(progress = progress) else it }
                        }
                        val id = app.repository.createCaseWithFiles(staged.dir) { dir ->
                            ReportCase(
                                sourceVideoUri = Uri.fromFile(File(dir, staged.mainFile)).toString(),
                                sourceVideoName = staged.mainDisplayName,
                                extraVideoPaths = staged.extraFiles.map { File(dir, it).absolutePath }
                            ).withMoment(shared.moment)
                        }
                        _importState.update { it.copy(finishedCaseId = id, notice = missingVideosNotice(staged, shared) ?: it.notice) }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        val reason = if (e is ImportException) e.message else "請確認手機儲存空間後再試一次"
                        _importState.update { it.copy(notice = "匯入失敗，沒有建立案件。\n$reason") }
                    } finally {
                        // Whatever did not become a case; a finished one has taken its folder over
                        withContext(NonCancellable) { packager.clearImportFolders() }
                    }
                }
            } finally {
                imports -= shared
                _importState.update { it.copy(progress = waitingProgress()) }
            }
        }
    }

    /** Shown until the next import has its turn; null when there is none. */
    private fun waitingProgress(): ImportProgress? =
        imports.keys.firstOrNull()?.let { ImportProgress(current = 0, count = it.uris.size, fraction = null) }

    private fun missingVideosNotice(staged: StagedVideos, shared: SharedVideos): String? {
        val reasons = buildList {
            if (staged.failedExtras.isNotEmpty()) add("以下影片無法讀取，沒有加入：\n${staged.failedExtras.joinToString("\n")}")
            if (shared.skippedCount > 0) add("一件最多 ${ReportCase.MAX_PORTAL_FILES} 個檔案，另外 ${shared.skippedCount} 支影片沒有加入。")
        }
        return if (reasons.isEmpty()) null else "案件已建立。\n${reasons.joinToString("\n")}"
    }

    fun cancelImport() {
        imports.values.firstOrNull()?.cancel()
    }

    fun onImportedCaseOpened() {
        _importState.update { it.copy(finishedCaseId = null) }
    }

    fun dismissImportNotice() {
        _importState.update { it.copy(notice = null) }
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
