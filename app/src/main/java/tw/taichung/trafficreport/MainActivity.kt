package tw.taichung.trafficreport

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.mutableStateOf
import tw.taichung.trafficreport.ui.navigation.AppNavHost
import tw.taichung.trafficreport.ui.theme.TaichungTrafficTheme

class MainActivity : ComponentActivity() {

    private val pendingSharedVideo = mutableStateOf<Uri?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        handleIncomingIntent(intent)

        val app = application as TrafficReportApp
        setContent {
            TaichungTrafficTheme {
                AppNavHost(
                    app = app,
                    sharedVideoUri = pendingSharedVideo.value,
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
        if (intent?.action == Intent.ACTION_SEND && intent.type?.startsWith("video/") == true) {
            val uri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_STREAM)
            }
            if (uri != null) {
                pendingSharedVideo.value = uri
                // Clear consumed ACTION_SEND so config changes or restarts never recreate duplicate cases
                setIntent(Intent(Intent.ACTION_MAIN))
            }
        }
    }
}
