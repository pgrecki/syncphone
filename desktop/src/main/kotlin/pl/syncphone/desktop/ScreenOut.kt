package pl.syncphone.desktop

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import org.bytedeco.ffmpeg.avcodec.AVCodecContext
import org.bytedeco.ffmpeg.avcodec.AVPacket
import org.bytedeco.ffmpeg.avformat.AVFormatContext
import org.bytedeco.ffmpeg.avformat.AVInputFormat
import org.bytedeco.ffmpeg.avutil.AVDictionary
import org.bytedeco.ffmpeg.avutil.AVFrame
import org.bytedeco.ffmpeg.global.avcodec.*
import org.bytedeco.ffmpeg.global.avdevice.avdevice_register_all
import org.bytedeco.ffmpeg.global.avformat.*
import org.bytedeco.ffmpeg.global.avutil.*
import org.bytedeco.ffmpeg.global.swscale.*
import org.bytedeco.ffmpeg.swscale.SwsContext
import org.bytedeco.javacpp.BytePointer
import org.bytedeco.javacpp.DoublePointer
import org.bytedeco.javacpp.IntPointer
import org.bytedeco.javacpp.PointerPointer
import pl.syncphone.core.Live
import java.awt.Rectangle

/** Ekran, który można pokazać: strumień PipeWire albo prostokąt na pulpicie X11. */
class Shown(val node: Int, val area: Rectangle)

/**
 * Obraz ekranu dla telefonu: zmniejsza klatki, koduje je jako H.264 i oddaje do wysłania.
 * Koduje tylko wtedy, gdy coś się zmieniło, a potem jeszcze parę razy, żeby nieruchomy tekst był ostry.
 */
class ScreenOut(what: Shown, wayland: Boolean, private val ready: () -> Boolean, private val send: (key: Boolean, time: Long, data: ByteArray) -> Unit, private val log: (String) -> Unit, private val gone: () -> Unit) {
    private val lock = Object()
    private val start = System.nanoTime()
    private var sws: SwsContext? = null; private var from = Triple(0, 0, 0)
    /** Do [next] trafia świeży obraz, a [now] należy do kodera. */
    private var next: AVFrame? = null; private var now: AVFrame? = null
    private var fresh = false; private var key = true; private var closed = false
    private var rate = BEST; private var wantedRate = BEST; private var changedAt = 0L
    private var coder: AVCodecContext? = null
    private val packet: AVPacket = av_packet_alloc()
    private val thread = Thread(::run, "syncphone-koder").apply { isDaemon = true }
    private val source: AutoCloseable

    init {
        thread.start()
        source = try { if (wayland) PipeStream(what.node, ::take) { gone() } else XGrab(what.area, ::take, log) { gone() } } catch (e: Throwable) { stop(); throw e }
    }

    fun needKey() = synchronized(lock) { key = true; lock.notifyAll() }
    /** Sieć nie nadąża: mniej szczegółów zamiast opóźnienia, a potem powoli z powrotem. */
    fun slower() = synchronized(lock) { val n = System.nanoTime(); if (n - changedAt > 500_000_000L) { changedAt = n; wantedRate = maxOf(BEST / 10, wantedRate * 6 / 10) } }

    /** Wątek źródła: obraz jest ważny tylko tutaj, więc od razu go zmniejszamy. */
    private fun take(r: RawPicture) = synchronized(lock) {
        if (closed) return
        val fmt = when (r.format) { PipeStream.RGBX, PipeStream.RGBA -> AV_PIX_FMT_RGB0; else -> AV_PIX_FMT_BGR0 }
        val k = minOf(1.0, LONG.toDouble() / maxOf(r.w, r.h)); val w = maxOf(16, (r.w * k).toInt() / 2 * 2); val h = maxOf(16, (r.h * k).toInt() / 2 * 2)
        if (from != Triple(r.w, r.h, fmt) || sws == null) {
            sws?.let { sws_freeContext(it) }; from = Triple(r.w, r.h, fmt)
            sws = sws_getContext(r.w, r.h, fmt, w, h, AV_PIX_FMT_YUV420P, if (k < 1) SWS_AREA else SWS_BILINEAR, null, null, null as DoublePointer?)
            sws_setColorspaceDetails(sws, sws_getCoefficients(SWS_CS_DEFAULT), 1, sws_getCoefficients(SWS_CS_ITU709), 0, 0, 1 shl 16, 1 shl 16)
        }
        val f = next?.takeIf { it.width() == w && it.height() == h } ?: picture(w, h).also { next?.let { o -> av_frame_free(o) }; next = it }
        val src = PointerPointer<BytePointer>(4).put(0, At(Pointer.nativeValue(r.data))); val stride = IntPointer(r.stride, 0, 0, 0)
        sws_scale(sws, src, stride, 0, r.h, f.data(), f.linesize()); src.close(); stride.close()
        fresh = true; lock.notifyAll()
    }

    private fun picture(w: Int, h: Int) = av_frame_alloc().apply { width(w); height(h); format(AV_PIX_FMT_YUV420P); colorspace(AVCOL_SPC_BT709); color_range(AVCOL_RANGE_MPEG); if (av_frame_get_buffer(this, 0) < 0) throw OutOfMemoryError("klatka") }

    private fun open(w: Int, h: Int) {
        coder?.let { avcodec_free_context(it) }; coder = null
        val c = avcodec_alloc_context3(avcodec_find_encoder_by_name("libopenh264"))
        c.width(w); c.height(h); c.pix_fmt(AV_PIX_FMT_YUV420P); c.time_base(av_make_q(1, 1000)); c.framerate(av_make_q(PipeStream.FPS, 1))
        c.bit_rate(rate.toLong()); c.rc_max_rate(rate * 3L / 2); c.gop_size(600); c.max_b_frames(0)
        c.colorspace(AVCOL_SPC_BT709); c.color_primaries(AVCOL_PRI_BT709); c.color_trc(AVCOL_TRC_BT709); c.color_range(AVCOL_RANGE_MPEG)
        // Podział klatki między rdzenie skraca czekanie; więcej wątków tylko grzałoby laptopa.
        val n = minOf(4, maxOf(1, Runtime.getRuntime().availableProcessors() / 2)); c.thread_count(n); c.slices(n)
        val o = AVDictionary(null); av_dict_set(o, "profile", "constrained_baseline", 0); av_dict_set(o, "rc_mode", "bitrate", 0)
        val r = avcodec_open2(c, c.codec(), o); av_dict_free(o)
        if (r < 0) { avcodec_free_context(c); throw IllegalStateException("koder: $r") }
        coder = c
    }

    private fun run() {
        var again = 0; var last = 0L; var time = 0L
        try {
            while (true) {
                var full: Boolean
                synchronized(lock) {
                    while (!closed && !(ready() && (fresh || key && now != null))) {
                        // Po ruchu dokładamy szczegółów, a potem nieruchomy ekran nic nie kosztuje.
                        if (again > 0 && ready()) { lock.wait(REST); if (!fresh && !key) { again--; break } } else lock.wait(500)
                    }
                    if (closed) return
                    if (fresh) { val f = now; now = next; next = f; fresh = false; again = POLISH }
                    full = key; key = false
                    if (wantedRate != rate) { rate = wantedRate; coder?.let { avcodec_free_context(it) }; coder = null }
                    else if (rate < BEST && System.nanoTime() - changedAt > 8_000_000_000L) { changedAt = System.nanoTime(); wantedRate = minOf(BEST, rate * 3 / 2) }
                }
                val f = now ?: continue
                val c = coder
                if (c == null || c.width() != f.width() || c.height() != f.height()) { open(f.width(), f.height()); full = true }
                time = maxOf(time + 1, (System.nanoTime() - start) / 1_000_000)
                f.pts(time); f.pict_type(if (full) AV_PICTURE_TYPE_I else AV_PICTURE_TYPE_NONE)
                encode(f)
                val wait = 1000L / PipeStream.FPS - (System.nanoTime() - last) / 1_000_000; if (wait > 0) Thread.sleep(wait)
                last = System.nanoTime()
            }
        } catch (_: InterruptedException) {} catch (e: Throwable) { log("obraz ekranu: $e"); if (!closed) gone() }
        finally {
            synchronized(lock) { closed = true
                coder?.let { avcodec_free_context(it) }; av_packet_free(packet); next?.let { av_frame_free(it) }; now?.let { av_frame_free(it) }; sws?.let { sws_freeContext(it) }
                coder = null; next = null; now = null; sws = null }
        }
    }

    private fun encode(f: AVFrame) {
        val c = coder!!
        if (avcodec_send_frame(c, f) < 0) throw IllegalStateException("koder odrzucił klatkę")
        while (avcodec_receive_packet(c, packet) >= 0) {
            val full = packet.flags() and AV_PKT_FLAG_KEY != 0; val head = if (full) 4 else 0; val d = ByteArray(head + packet.size())
            if (full) { d[0] = (f.width() shr 8).toByte(); d[1] = f.width().toByte(); d[2] = (f.height() shr 8).toByte(); d[3] = f.height().toByte() }
            packet.data().get(d, head, packet.size())
            send(full, packet.pts() * 1000, d); av_packet_unref(packet)
        }
    }

    private fun stop() { synchronized(lock) { closed = true; lock.notifyAll() } }
    fun close() { source.close(); stop() }

    private class At(at: Long) : BytePointer(null as org.bytedeco.javacpp.Pointer?) { init { address = at } }

    private companion object {
        const val BEST = 8_000_000
        /** Dłuższy bok obrazu; więcej telefon i tak pokazałby dopiero przy dużym powiększeniu. */
        const val LONG = 1920
        const val REST = 120L; const val POLISH = 6
    }
}

/** X11: pulpit nie mówi, kiedy coś się zmieniło, więc porównujemy kolejne zdjęcia. */
private class XGrab(area: Rectangle, private val got: (RawPicture) -> Unit, private val log: (String) -> Unit, private val gone: () -> Unit) : AutoCloseable {
    private interface C : Library { fun memcmp(a: Pointer, b: Pointer, n: Long): Int }
    private val c: C = Native.load("c", C::class.java)
    @Volatile private var closed = false
    private val input: AVFormatContext
    private val cursor = Cursor.open(area)
    private val w = area.width / 2 * 2; private val h = area.height / 2 * 2
    init {
        avdevice_register_all()
        val o = AVDictionary(null); av_dict_set(o, "video_size", "${w}x$h", 0); av_dict_set(o, "framerate", "${PipeStream.FPS}", 0); av_dict_set(o, "draw_mouse", "0", 0)
        val i = AVFormatContext(null); val r = avformat_open_input(i, "${System.getenv("DISPLAY") ?: ":0"}+${area.x},${area.y}", av_find_input_format("x11grab") as AVInputFormat?, o); av_dict_free(o)
        if (r < 0) { cursor?.close(); throw IllegalStateException("ekran X11: $r") }
        input = i
        Thread(::run, "syncphone-ekran").apply { isDaemon = true; start() }
    }
    private fun run() {
        var a = av_packet_alloc(); var b = av_packet_alloc(); var bad = 0
        while (!closed) {
            av_packet_unref(a)
            if (av_read_frame(input, a) < 0) { if (++bad > 20) { log("ekran X11 zniknął"); if (!closed) gone(); break }; Thread.sleep(50); continue }
            bad = 0
            val p = Pointer(a.data().address())
            cursor?.draw(p, a.size() / h, w, h)
            if (b.size() == a.size() && c.memcmp(p, Pointer(b.data().address()), a.size().toLong()) == 0) continue
            if (!closed) got(RawPicture(p, w, h, a.size() / h, PipeStream.BGRX))
            val t = a; a = b; b = t
        }
        av_packet_free(a); av_packet_free(b); avformat_close_input(input); cursor?.close()
    }
    override fun close() { closed = true }
}

/** Kursor X11; na zdjęciu ekranu go nie ma, więc dorysowujemy go sami. */
private class Cursor(private val x: XHands.Xlib, private val f: Fixes, private val d: Pointer, private val area: Rectangle) {
    @Suppress("FunctionName") interface Fixes : Library {
        fun XFixesQueryExtension(d: Pointer, event: com.sun.jna.ptr.IntByReference, error: com.sun.jna.ptr.IntByReference): Int
        fun XFixesGetCursorImage(d: Pointer): Pointer?
    }
    fun draw(to: Pointer, stride: Int, w: Int, h: Int) {
        val c = f.XFixesGetCursorImage(d) ?: return
        try {
            val cw = c.getShort(4).toInt() and 0xffff; val ch = c.getShort(6).toInt() and 0xffff; val left = c.getShort(0) - c.getShort(8) - area.x; val top = c.getShort(2) - c.getShort(10) - area.y
            val pixels = c.getPointer(24)
            for (j in maxOf(0, -top) until minOf(ch, h - top)) for (i in maxOf(0, -left) until minOf(cw, w - left)) {
                // Kolory są już pomnożone przez krycie.
                val v = pixels.getInt((j * cw + i) * 8L); val rest = 255 - (v ushr 24); if (rest == 255) continue
                val at = (top + j).toLong() * stride + (left + i) * 4L; val old = if (rest == 0) 0 else to.getInt(at); var out = 0
                for (s in 0..16 step 8) out = out or (minOf(255, (v shr s and 255) + (old shr s and 255) * rest / 255) shl s)
                to.setInt(at, out)
            }
        } finally { x.XFree(c) }
    }
    fun close() { x.XCloseDisplay(d) }

    companion object {
        fun open(area: Rectangle): Cursor? = try {
            val x = Native.load("libX11.so.6", XHands.Xlib::class.java); val f = Native.load("libXfixes.so.3", Fixes::class.java); val n = com.sun.jna.ptr.IntByReference()
            x.XOpenDisplay(null)?.let { d -> if (f.XFixesQueryExtension(d, n, n) != 0) Cursor(x, f, d, area) else { x.XCloseDisplay(d); null } }
        } catch (_: Throwable) { null }
    }
}
