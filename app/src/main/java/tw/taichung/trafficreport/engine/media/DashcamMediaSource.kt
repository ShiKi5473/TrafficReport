package tw.taichung.trafficreport.engine.media

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.extractor.DefaultExtractorsFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * Dashcam .TS files carry a clock value only about every 1.5 MB (measured in Recora). Media3 looks through 0.1 MB by
 * default, finds none, and then treats the file as having no length: no seeking, and no clip that starts after 0.
 */
private const val TS_TIMESTAMP_SEARCH_BYTES = 8 * 1024 * 1024

/** How this app opens videos, for playing and for exporting alike. */
@OptIn(UnstableApi::class)
fun dashcamMediaSourceFactory(context: Context): MediaSource.Factory =
    DefaultMediaSourceFactory(
        DefaultDataSource.Factory(context),
        DefaultExtractorsFactory().setTsExtractorTimestampSearchBytes(TS_TIMESTAMP_SEARCH_BYTES)
    )

/**
 * The length of a video as the player sees it, without decoding anything; null when it cannot tell either. For .TS
 * recordings that the system reports no length for.
 */
@OptIn(UnstableApi::class)
suspend fun probeDurationMs(context: Context, uri: Uri, timeoutMs: Long = 10_000L): Long? = withContext(Dispatchers.Main) {
    val player = ExoPlayer.Builder(context, dashcamMediaSourceFactory(context)).build()
    try {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
            .build()
        withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                player.addListener(object : Player.Listener {
                    override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                        if (timeline.isEmpty || !cont.isActive) return
                        val window = timeline.getWindow(0, Timeline.Window())
                        if (!window.isPlaceholder && window.durationUs != C.TIME_UNSET) cont.resume(window.durationMs)
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        if (cont.isActive) cont.resume(null)
                    }
                })
                player.setMediaItem(MediaItem.fromUri(uri))
                player.prepare()
            }
        }
    } finally {
        player.release()
    }
}
