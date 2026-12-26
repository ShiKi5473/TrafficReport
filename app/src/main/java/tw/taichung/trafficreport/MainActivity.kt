package tw.taichung.trafficreport

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import tw.taichung.trafficreport.data.model.ReportCase
import tw.taichung.trafficreport.data.model.VideoMoment
import tw.taichung.trafficreport.ui.navigation.AppNavHost
import tw.taichung.trafficreport.ui.theme.TaichungTrafficTheme

/** One or more videos another app shared with us (the first is the primary one), and the moment it was showing. */
data class SharedVideos(
    val uris: List<Uri>,
    val moment: VideoMoment?,
    /** Shared videos left out because a report only takes [ReportCase.MAX_PORTAL_FILES] files. */
    val skippedCount: Int = 0
)

class MainActivity : ComponentActivity() {

    private val pendingSharedVideos = mutableStateOf<SharedVideos?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (shouldHandleOnCreateIntent(savedInstanceState == null, intent?.flags ?: 0)) {
            handleIncomingIntent(intent)
        }

        val app = application as TrafficReportApp
        setContent {
            TaichungTrafficTheme {
                AppNavHost(
                    app = app,
                    sharedVideos = pendingSharedVideos.value,
                    onSharedVideosHandled = { pendingSharedVideos.value = null }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent?.type?.startsWith("video/") != true) return
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val uri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_STREAM)
                }
                if (uri != null) {
                    pendingSharedVideos.value = SharedVideos(listOf(uri), readMoment(intent))
                    // Clear consumed ACTION_SEND so config changes or restarts never recreate duplicate cases
                    setIntent(Intent(Intent.ACTION_MAIN))
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val rawList: ArrayList<Uri>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
                }
                val allUris = rawList.orEmpty().filterNotNull().distinct()
                val uris = allUris.take(ReportCase.MAX_PORTAL_FILES)
                if (uris.isNotEmpty()) {
                    pendingSharedVideos.value = SharedVideos(uris, readMoment(intent), skippedCount = allUris.size - uris.size)
                    setIntent(Intent(Intent.ACTION_MAIN))
                }
            }
        }
    }

    private fun readMoment(intent: Intent): VideoMoment? {
        fun has(name: String) = intent.hasExtra(name)
        return VideoMoment.fromExtras(
            positionMs = if (has(VideoMoment.EXTRA_POSITION_MS)) intent.getLongExtra(VideoMoment.EXTRA_POSITION_MS, -1L) else null,
            recordedAt = intent.getStringExtra(VideoMoment.EXTRA_RECORDED_AT),
            latitude = if (has(VideoMoment.EXTRA_LATITUDE)) intent.getDoubleExtra(VideoMoment.EXTRA_LATITUDE, Double.NaN) else null,
            longitude = if (has(VideoMoment.EXTRA_LONGITUDE)) intent.getDoubleExtra(VideoMoment.EXTRA_LONGITUDE, Double.NaN) else null
        )
    }

    internal companion object {
        fun shouldHandleOnCreateIntent(savedInstanceStateNull: Boolean, intentFlags: Int): Boolean =
            savedInstanceStateNull && (intentFlags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0)
    }
}
