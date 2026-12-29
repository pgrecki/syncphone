package pl.syncphone.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import pl.syncphone.ui.Movie
import pl.syncphone.ui.shrink

/** Film w telefonie, odtwarzany przez samego Androida. Zatrzymuje się, gdy ktoś dzwoni, gra inna aplikacja albo odłączą się słuchawki. */
class PhoneMovie(private val c: Context, path: String) : Movie {
    override var playing by mutableStateOf(true); private set
    override var ended by mutableStateOf(false); private set
    override var failed by mutableStateOf(false); private set
    override var shape by mutableStateOf(0f); private set
    override var length by mutableStateOf(0L); private set
    override var volume: Float? get() = null; set(_) {}

    private val player = MediaPlayer()
    private var ready = false
    private var closed = false
    /** Cel przewijania, dopóki odtwarzacz tam nie dotrze; bez tego suwak na chwilę by się cofał. */
    private var target: Long? = null

    private val sound = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build()
    private val audio = c.getSystemService(AudioManager::class.java)
    /** Film zatrzymany przez rozmowę rusza po niej dalej, a zatrzymany przez inną aplikację już nie. */
    private var held = false
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(sound).setOnAudioFocusChangeListener { x ->
        when (x) {
            AudioManager.AUDIOFOCUS_GAIN -> if (held) play()
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> if (playing) { halt(); held = true }
            AudioManager.AUDIOFOCUS_LOSS -> pause()
        }
    }.build()
    private val unplugged = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) = pause() }

    init {
        c.registerReceiver(unplugged, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
        player.setOnPreparedListener { ready = true; length = maxOf(0, it.duration).toLong(); target?.let { t -> seek(t) }; if (playing) play() }
        player.setOnVideoSizeChangedListener { _, w, h -> if (w > 0 && h > 0) shape = w.toFloat() / h }
        player.setOnSeekCompleteListener { target = null }
        player.setOnCompletionListener { if (!failed) { ended = true; playing = false } }
        // Bez tego film z nieznanym obrazem grałby sam dźwięk na czarnym ekranie.
        player.setOnInfoListener { _, what, _ -> if (what == MediaPlayer.MEDIA_INFO_VIDEO_NOT_PLAYING) fail(); false }
        player.setOnErrorListener { _, _, _ -> fail(); true }
        try { player.setAudioAttributes(sound); player.setDataSource(path); player.prepareAsync() } catch (_: java.io.IOException) { fail() } catch (_: IllegalArgumentException) { fail() }
    }
    private fun fail() { failed = true; playing = false; ready = false; if (!closed) player.reset() }
    private fun halt() { playing = false; if (ready && !closed) player.pause() }

    override fun at() = target ?: if (ended) length else if (ready && !closed) maxOf(0, player.currentPosition).toLong() else 0
    override fun play() {
        if (closed || failed) return
        held = false
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) { halt(); return }
        if (ended) seek(0)
        playing = true; if (ready) player.start()
    }
    override fun pause() { held = false; halt() }
    override fun seek(ms: Long, rough: Boolean) {
        if (closed || failed) return
        val to = if (length > 0) ms.coerceIn(0, length) else maxOf(0, ms); target = to; ended = false
        if (ready) player.seekTo(to, if (rough) MediaPlayer.SEEK_CLOSEST_SYNC else MediaPlayer.SEEK_CLOSEST)
    }
    /** Pokazuje od nowa bieżącą klatkę. Za ostatnią klatką nie ma już obrazu, więc koniec filmu to chwila przed nim. */
    private fun redraw() { if (ended) player.seekTo(maxOf(0, length - 300), MediaPlayer.SEEK_CLOSEST) else seek(at()) }
    override fun close() { if (closed) return; closed = true; c.unregisterReceiver(unplugged); audio.abandonAudioFocusRequest(focus); player.release() }

    @Composable
    override fun Picture(modifier: Modifier) = Box(modifier, Alignment.Center) {
        // Osobna warstwa zamiast zwykłego widoku: oszczędza baterię i pokazuje prawdziwy HDR.
        AndroidView({ x -> SurfaceView(x).also { it.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(h: SurfaceHolder) {
                if (closed) return
                player.setDisplay(h)
                // Zatrzymany film sam nie narysuje obrazu na nowej warstwie, np. po obróceniu telefonu.
                if (ready && !playing) redraw()
            }
            override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, t: Int) {}
            override fun surfaceDestroyed(h: SurfaceHolder) { if (!closed) player.setDisplay(null) }
        }) } }, if (shape > 0f) Modifier.aspectRatio(shape) else Modifier.matchParentSize())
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
