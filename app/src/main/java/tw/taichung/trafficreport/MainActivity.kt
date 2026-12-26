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

/** One or more videos another app shared with us, and the moment it was showing if it told us. */
data class SharedVideo(
    val uri: Uri,
    val extraUris: List<Uri> = emptyList(),
    val moment: VideoMoment? = null
)

class MainActivity : ComponentActivity() {

    private val pendingSharedVideo = mutableStateOf<SharedVideo?>(null)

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
                    sharedVideo = pendingSharedVideo.value,
                    onSharedVideoHandled = { pendingSharedVideo.value = null }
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
                    pendingSharedVideo.value = SharedVideo(uri, emptyList(), readMoment(intent))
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
                val uris = rawList.orEmpty().filterNotNull().take(ReportCase.MAX_PORTAL_FILES)
                if (uris.isNotEmpty()) {
                    pendingSharedVideo.value = SharedVideo(uris.first(), uris.drop(1), readMoment(intent))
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
