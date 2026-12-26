package tw.taichung.trafficreport

import android.app.Application
import tw.taichung.trafficreport.data.local.AppDatabase
import tw.taichung.trafficreport.data.local.ReporterProfileStore
import tw.taichung.trafficreport.data.local.UpdatePreferencesStore
import tw.taichung.trafficreport.data.repository.ReportRepository
import tw.taichung.trafficreport.engine.dashcam.DashcamAnalyzer
import tw.taichung.trafficreport.engine.geo.ReverseGeocoderService
import tw.taichung.trafficreport.engine.media.EvidencePackager
import tw.taichung.trafficreport.engine.media.VideoTrimmerEngine
import tw.taichung.trafficreport.engine.plate.VideoOcrAnalyzer
import tw.taichung.trafficreport.engine.update.ApkDownloader
import tw.taichung.trafficreport.engine.update.GitHubUpdateChecker

class TrafficReportApp : Application() {

    lateinit var database: AppDatabase
        private set
    lateinit var repository: ReportRepository
        private set
    lateinit var profileStore: ReporterProfileStore
        private set
    lateinit var updatePrefsStore: UpdatePreferencesStore
        private set
    lateinit var updateChecker: GitHubUpdateChecker
        private set
    lateinit var apkDownloader: ApkDownloader
        private set
    lateinit var ocrAnalyzer: VideoOcrAnalyzer
        private set
    lateinit var geocoderService: ReverseGeocoderService
        private set
    lateinit var dashcamAnalyzer: DashcamAnalyzer
        private set
    lateinit var videoTrimmer: VideoTrimmerEngine
        private set
    lateinit var evidencePackager: EvidencePackager
        private set

    override fun onCreate() {
        super.onCreate()
        database = AppDatabase.getInstance(this)
        repository = ReportRepository(database.reportCaseDao(), this)
        profileStore = ReporterProfileStore(this)
        updatePrefsStore = UpdatePreferencesStore(this)
        updateChecker = GitHubUpdateChecker(
            owner = BuildConfig.GITHUB_OWNER,
            repo = BuildConfig.GITHUB_REPO,
            currentVersionName = BuildConfig.VERSION_NAME
        )
        apkDownloader = ApkDownloader(this)
        ocrAnalyzer = VideoOcrAnalyzer(this)
        geocoderService = ReverseGeocoderService(this)
        dashcamAnalyzer = DashcamAnalyzer(this, ocrAnalyzer, geocoderService)
        videoTrimmer = VideoTrimmerEngine(this)
        evidencePackager = EvidencePackager(this)
    }
}
