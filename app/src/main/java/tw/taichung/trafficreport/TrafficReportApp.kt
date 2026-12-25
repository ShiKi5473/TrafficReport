package tw.taichung.trafficreport

import android.app.Application
import tw.taichung.trafficreport.data.local.AppDatabase
import tw.taichung.trafficreport.data.local.ReporterProfileStore
import tw.taichung.trafficreport.data.repository.ReportRepository
import tw.taichung.trafficreport.engine.dashcam.DashcamAnalyzer
import tw.taichung.trafficreport.engine.geo.ReverseGeocoderService
import tw.taichung.trafficreport.engine.media.EvidencePackager
import tw.taichung.trafficreport.engine.media.VideoTrimmerEngine
import tw.taichung.trafficreport.engine.plate.VideoOcrAnalyzer

class TrafficReportApp : Application() {

    lateinit var database: AppDatabase
        private set
    lateinit var repository: ReportRepository
        private set
    lateinit var profileStore: ReporterProfileStore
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
        ocrAnalyzer = VideoOcrAnalyzer(this)
        geocoderService = ReverseGeocoderService(this)
        dashcamAnalyzer = DashcamAnalyzer(this, ocrAnalyzer, geocoderService)
        videoTrimmer = VideoTrimmerEngine(this)
        evidencePackager = EvidencePackager(this)
    }
}
