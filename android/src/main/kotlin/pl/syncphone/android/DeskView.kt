package pl.syncphone.android

import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.view.Surface
import android.view.TextureView
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import pl.syncphone.core.Feed
import pl.syncphone.core.Live
import pl.syncphone.core.LiveMsg
import pl.syncphone.ui.DeskPicture
import java.nio.ByteBuffer

/**
 * Ekran laptopa na telefonie: H.264 dekodowany układem telefonu i od razu pokazywany.
 * Wszystko poza [shape] dzieje się w jednym wątku, więc nic nie wyprzedzi zamykania.
 */
object DeskView : DeskPicture, TextureView.SurfaceTextureListener {
    override var shape by mutableStateOf(0f); private set

    private class Frame(val key: Boolean, val time: Long, val data: ByteArray)
    private val hand by lazy { Handler(HandlerThread("ekran laptopa", Process.THREAD_PRIORITY_DISPLAY).apply { start() }.looper) }
    private var live: Live? = null
    private var texture: SurfaceTexture? = null; private var surface: Surface? = null
    private var codec: MediaCodec? = null; private var w = 0; private var h = 0
    private val free = ArrayDeque<Int>(); private val waiting = ArrayDeque<Frame>()
    private var needKey = true; private var asked = 0L; private var broken = 0

    @Composable
    override fun Picture(modifier: Modifier) = AndroidView({ TextureView(it).apply { isOpaque = false; surfaceTextureListener = this@DeskView } }, modifier)

    /** Obraz ruszył z laptopa [l] albo się skończył. */
    fun turn(l: Live, on: Boolean) { hand.post {
        if (!on && live !== l) return@post
        live = if (on) l else null; broken = 0; drop(); LivePhone.main.post { shape = 0f }
        if (on) ask()
    } }

    fun frame(l: Live, key: Boolean, time: Long, data: ByteArray) { hand.post { if (live === l) take(Frame(key, time, data)) } }

    private fun take(f: Frame) {
        val s = surface ?: return
        if (f.key && f.data.size > 4) {
            val nw = short(f.data, 0); val nh = short(f.data, 2)
            if (codec == null || nw != w || nh != h) { drop(); if (!open(s, nw, nh, f.data)) return }
            waiting.clear(); needKey = false
        } else if (needKey || codec == null) { ask(); return }
        // Dekoder nie nadąża: lepiej przeskoczyć do bieżącego obrazu, niż pokazywać coraz starszy.
        if (waiting.size > 20) { waiting.clear(); needKey = true; ask(); return }
        waiting += f; feed()
    }

    private fun open(s: Surface, nw: Int, nh: Int, first: ByteArray): Boolean {
        if (nw !in 16..8192 || nh !in 16..8192 || broken > 3) return false
        val plain = MediaFormat.createVideoFormat("video/avc", nw, nh)
        val name = try { MediaCodecList(MediaCodecList.REGULAR_CODECS).findDecoderForFormat(plain) } catch (_: IllegalArgumentException) { null }
        var c: MediaCodec? = null
        try {
            c = if (name != null) MediaCodec.createByCodecName(name) else MediaCodec.createDecoderByType("video/avc")
            c.setCallback(Pump(), hand)
            // Android 11 odrzuca całą konfigurację, gdy dekoder nie zna tego ustawienia.
            val quick = c.codecInfo.getCapabilitiesForType("video/avc").isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency)
            c.configure(plain.apply {
                if (quick) setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                setInteger(MediaFormat.KEY_PRIORITY, 0); setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, maxOf(nw * nh, 1 shl 20))
                head(first)?.let { setByteBuffer("csd-0", ByteBuffer.wrap(it)) }
            }, s, null, 0)
            c.start()
        } catch (e: Exception) { android.util.Log.w("SyncPhone", "dekoder ${nw}x$nh: $e"); broken++; c?.release(); return false }
        codec = c; w = nw; h = nh
        LivePhone.main.post { shape = nw.toFloat() / nh }
        return true
    }

    private fun feed() {
        val c = codec ?: return
        while (free.isNotEmpty() && waiting.isNotEmpty()) {
            val f = waiting.removeFirst(); val i = free.removeFirst(); val from = if (f.key) 4 else 0; val n = f.data.size - from
            try {
                val b = c.getInputBuffer(i) ?: continue
                if (b.capacity() < n) { needKey = true; c.queueInputBuffer(i, 0, 0, 0, 0); continue }
                b.clear(); b.put(f.data, from, n); c.queueInputBuffer(i, 0, n, f.time, if (f.key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
            } catch (e: IllegalStateException) { fail(c, e); return }
        }
    }

    private class Pump : MediaCodec.Callback() {
        override fun onInputBufferAvailable(c: MediaCodec, i: Int) { if (c === codec) { free += i; feed() } }
        override fun onOutputBufferAvailable(c: MediaCodec, i: Int, x: MediaCodec.BufferInfo) { if (c === codec) try { c.releaseOutputBuffer(i, x.size > 0); broken = 0 } catch (e: IllegalStateException) { fail(c, e) } }
        override fun onOutputFormatChanged(c: MediaCodec, f: MediaFormat) {}
        override fun onError(c: MediaCodec, e: MediaCodec.CodecException) = fail(c, e)
    }

    private fun fail(c: MediaCodec, e: Exception) { if (c !== codec) return; android.util.Log.w("SyncPhone", "dekoder: $e"); broken++; drop(); ask() }

    /** Prosi laptop o pełną klatkę, od której da się zacząć. */
    private fun ask() {
        val l = live ?: return; val n = System.currentTimeMillis()
        if (surface == null || n - asked < 400) return
        asked = n; l.send(LiveMsg("key", Feed.DESKTOP))
    }

    private fun drop() {
        codec?.let { try { it.stop() } catch (_: IllegalStateException) {}; it.release() }
        codec = null; free.clear(); waiting.clear(); needKey = true; asked = 0
    }

    override fun onSurfaceTextureAvailable(t: SurfaceTexture, a: Int, b: Int) { hand.post { drop(); clear(); texture = t; surface = Surface(t); ask() } }
    override fun onSurfaceTextureSizeChanged(t: SurfaceTexture, a: Int, b: Int) {}
    override fun onSurfaceTextureUpdated(t: SurfaceTexture) {}
    /** Dekoder musi skończyć przed powierzchnią, więc zwalniamy ją sami. */
    override fun onSurfaceTextureDestroyed(t: SurfaceTexture): Boolean { hand.post { if (texture === t) { drop(); clear() } else t.release() }; return false }
    private fun clear() { surface?.release(); texture?.release(); surface = null; texture = null }

    private fun short(d: ByteArray, i: Int) = (d[i].toInt() and 255 shl 8) or (d[i + 1].toInt() and 255)
}

/** Opis obrazu (SPS i PPS) z początku pełnej klatki, za czterema bajtami rozmiaru; niektóre dekodery chcą go dostać osobno. */
internal fun head(d: ByteArray): ByteArray? {
    var i = 4; var seen = 0
    while (i + 3 < d.size) {
        if (d[i] == 0.toByte() && d[i + 1] == 0.toByte() && d[i + 2] == 1.toByte()) {
            when (d[i + 3].toInt() and 31) { 7 -> seen = seen or 1; 8 -> seen = seen or 2; 1, 5, 6 -> return if (seen == 3) d.copyOfRange(4, if (d[i - 1] == 0.toByte() && i > 4) i - 1 else i) else null }
            i += 3
        } else i++
    }
    return null
}
