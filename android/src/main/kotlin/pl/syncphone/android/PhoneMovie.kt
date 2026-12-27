package pl.syncphone.android

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.view.SurfaceView
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import pl.syncphone.ui.Movie
import pl.syncphone.ui.shrink
import java.io.File

/** Film w telefonie. Zatrzymuje się sam, gdy ktoś dzwoni, gra inna aplikacja albo odłączą się słuchawki. */
@OptIn(UnstableApi::class)
class PhoneMovie(c: Context, path: String) : Movie {
    override var playing by mutableStateOf(true); private set
    override var ended by mutableStateOf(false); private set
    override var failed by mutableStateOf(false); private set
    override var shape by mutableStateOf(0f); private set
    override var length by mutableStateOf(0L); private set
    override var volume: Float? get() = null; set(_) {}

    // Gdy telefon nie radzi sobie z filmem swoim układem, próbuje innego dekodera.
    private val player = ExoPlayer.Builder(c, DefaultRenderersFactory(c).setEnableDecoderFallback(true))
        .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
        .setHandleAudioBecomingNoisy(true).build()
    private var closed = false

    init {
        player.addListener(object : Player.Listener {
            override fun onPlayWhenReadyChanged(on: Boolean, reason: Int) { playing = on && !ended && !failed }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY && player.duration != C.TIME_UNSET) length = player.duration
                ended = state == Player.STATE_ENDED; playing = player.playWhenReady && !ended && !failed
            }
            override fun onVideoSizeChanged(s: VideoSize) { if (s.width > 0 && s.height > 0) shape = s.width * s.pixelWidthHeightRatio / s.height }
            // Bez tego film z nieznanym obrazem grałby sam dźwięk na czarnym ekranie.
            override fun onTracksChanged(t: Tracks) { if (!t.isEmpty && !t.isTypeSupported(C.TRACK_TYPE_VIDEO)) fail() }
            override fun onPlayerError(e: PlaybackException) = fail()
        })
        player.setMediaItem(MediaItem.fromUri(Uri.fromFile(File(path)))); player.playWhenReady = true; player.prepare()
    }
    private fun fail() { failed = true; playing = false; player.stop() }

    override fun at() = if (closed) 0 else player.currentPosition.coerceAtLeast(0)
    override fun play() { if (closed || failed) return; if (ended) player.seekTo(0); player.play() }
    override fun pause() { if (!closed) player.pause() }
    override fun seek(ms: Long, rough: Boolean) {
        if (closed || failed) return
        player.setSeekParameters(if (rough) SeekParameters.CLOSEST_SYNC else SeekParameters.EXACT); player.seekTo(if (length > 0) ms.coerceIn(0, length) else maxOf(0, ms))
    }
    override fun close() { closed = true; player.release() }

    @Composable
    override fun Picture(modifier: Modifier) = Box(modifier, Alignment.Center) {
        // Osobna warstwa zamiast zwykłego widoku: oszczędza baterię i pokazuje prawdziwy HDR.
        AndroidView({ SurfaceView(it).also(player::setVideoSurfaceView) }, if (shape > 0f) Modifier.aspectRatio(shape) else Modifier.matchParentSize(), onRelease = { if (!closed) player.clearVideoSurfaceView(it) })
    }
}

/** Obraz do miniatury: z początku filmu, a w długim trochę dalej, bo początek bywa czarny. */
fun still(path: String, px: Int): Bitmap? {
    val r = MediaMetadataRetriever()
    try {
        r.setDataSource(path)
        fun n(k: Int) = r.extractMetadata(k)?.toIntOrNull() ?: 0
        val w = n(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH); val h = n(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT); if (w <= 0 || h <= 0) return null
        val long = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0; val k = shrink(w, h, px)
        // Wymiary są sprzed obrotu, a system sam dopasowuje obrócony obraz do ramki, więc ramka musi być kwadratowa.
        val side = maxOf(1, (maxOf(w, h) * k).toInt())
        return r.getScaledFrameAtTime(if (long > 60_000) long * 100 else 0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, side, side)
    } finally { r.release() }
}
