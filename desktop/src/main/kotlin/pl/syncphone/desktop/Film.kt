package pl.syncphone.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Structure
import com.sun.jna.ptr.IntByReference
import kotlinx.coroutines.channels.Channel
import org.bytedeco.ffmpeg.avcodec.AVCodec
import org.bytedeco.ffmpeg.avcodec.AVCodecContext
import org.bytedeco.ffmpeg.avcodec.AVPacket
import org.bytedeco.ffmpeg.avformat.AVFormatContext
import org.bytedeco.ffmpeg.avformat.AVStream
import org.bytedeco.ffmpeg.avutil.AVChannelLayout
import org.bytedeco.ffmpeg.avutil.AVDictionary
import org.bytedeco.ffmpeg.avutil.AVFrame
import org.bytedeco.ffmpeg.global.avcodec.*
import org.bytedeco.ffmpeg.global.avformat.*
import org.bytedeco.ffmpeg.global.avutil.*
import org.bytedeco.ffmpeg.global.swresample.*
import org.bytedeco.ffmpeg.global.swscale.*
import org.bytedeco.ffmpeg.swresample.SwrContext
import org.bytedeco.ffmpeg.swscale.SwsContext
import org.bytedeco.ffmpeg.swscale.SwsFilter
import org.bytedeco.javacpp.BytePointer
import org.bytedeco.javacpp.IntPointer
import org.bytedeco.javacpp.PointerPointer
import org.jetbrains.skia.*
import pl.syncphone.core.tr
import pl.syncphone.ui.Movie
import java.util.concurrent.atomic.AtomicReference

/** Otwarty plik z filmem: strumienie, dekodery i obrót zapisany przez telefon. */
internal class Reel(path: String) : AutoCloseable {
    val fmt: AVFormatContext = avformat_alloc_context()
    val video: AVStream
    val sound: AVStream?
    /** O ile stopni w prawo trzeba obrócić obraz: 0, 90, 180 albo 270. */
    val turn: Int
    /** Początek pliku i długość w mikrosekundach. */
    val start: Long
    val length: Long

    init {
        av_log_set_level(AV_LOG_QUIET)
        val options = AVDictionary(null)
        // Listy odtwarzania potrafią wskazywać inne pliki i adresy, a tu wchodzą też pliki od innych osób.
        av_dict_set(options, "protocol_whitelist", "file", 0)
        av_dict_set(options, "format_whitelist", "mov,matroska,avi,mpeg,mpegts,mpegvideo,asf,flv,ogg", 0)
        // Nieudane otwarcie samo zwalnia fmt.
        val opened = avformat_open_input(fmt, "file:$path", null, options); av_dict_free(options)
        check(opened >= 0) { "nie można otworzyć filmu" }
        try {
            check(avformat_find_stream_info(fmt, null as AVDictionary?) >= 0) { "nie można odczytać filmu" }
            val v = av_find_best_stream(fmt, AVMEDIA_TYPE_VIDEO, -1, -1, null as AVCodec?, 0); check(v >= 0) { "brak obrazu" }
            video = fmt.streams(v)
            val a = av_find_best_stream(fmt, AVMEDIA_TYPE_AUDIO, -1, v, null as AVCodec?, 0)
            sound = if (a >= 0) fmt.streams(a) else null
            for (i in 0 until fmt.nb_streams()) if (i != v && i != a) fmt.streams(i).discard(AVDISCARD_ALL)
            val m = video.codecpar().run { if (nb_coded_side_data() == 0) null else av_packet_side_data_get(coded_side_data(), nb_coded_side_data(), AV_PKT_DATA_DISPLAYMATRIX) }
            val left = if (m == null || m.isNull) 0.0 else av_display_rotation_get(IntPointer(m.data()))
            turn = if (left.isNaN()) 0 else Math.floorMod(Math.round(-left / 90).toInt(), 4) * 90
            start = if (fmt.start_time() == AV_NOPTS_VALUE) 0 else fmt.start_time()
            length = if (fmt.duration() == AV_NOPTS_VALUE) 0 else fmt.duration()
        } catch (e: Throwable) { avformat_close_input(fmt); throw e }
    }

    fun decoder(s: AVStream, set: (AVCodecContext) -> Unit): AVCodecContext {
        val codec = avcodec_find_decoder(s.codecpar().codec_id()); check(codec != null && !codec.isNull) { "nieznany format" }
        val c = avcodec_alloc_context3(codec); avcodec_parameters_to_context(c, s.codecpar()); c.pkt_timebase(s.time_base()); set(c)
        if (avcodec_open2(c, codec, null as AVDictionary?) < 0) { avcodec_free_context(c); throw IllegalStateException("brak dekodera") }
        return c
    }
    fun seek(us: Long) { if (av_seek_frame(fmt, -1, start + us, AVSEEK_FLAG_BACKWARD) < 0) av_seek_frame(fmt, -1, start + us, AVSEEK_FLAG_ANY) }
    /** Czas klatki od początku filmu, w mikrosekundach. */
    fun time(s: AVStream, f: AVFrame): Long? = f.best_effort_timestamp().takeIf { it != AV_NOPTS_VALUE }?.let { (it * av_q2d(s.time_base()) * 1e6).toLong() - start }
    override fun close() = avformat_close_input(fmt)
}

/** Zamienia klatkę filmu na obraz; [scale] mówi, ile razy zmniejszyć klatkę danej wielkości. */
internal class Painter(private val scale: (Int, Int) -> Float) : AutoCloseable {
    private var sws: SwsContext? = null
    private var dst: AVFrame? = null
    /** Film HDR najpierw zmniejszamy, bo przeliczanie jego kolorów jest najwolniejsze. */
    private var small: Pair<SwsContext, AVFrame>? = null
    private var key: List<Any>? = null
    private var bytes = ByteArray(0)

    fun paint(f: AVFrame, stretch: Double): Image {
        val hdr = f.color_trc() == AVCOL_TRC_SMPTE2084 || f.color_trc() == AVCOL_TRC_ARIB_STD_B67
        val k = listOf(f.width(), f.height(), f.format(), f.colorspace(), f.color_range(), stretch, hdr)
        if (k != key) { free(); prepare(f, stretch, hdr); key = k }
        val d = dst!!
        val src = small?.let { (c, s) -> check(sws_scale_frame(c, s, f) >= 0) { "nie można zmniejszyć obrazu" }; s } ?: f
        check(sws_scale_frame(sws, d, src) >= 0) { "nie można przeliczyć obrazu" }
        val row = d.linesize(0); val size = row * d.height()
        if (bytes.size != size) bytes = ByteArray(size)
        d.data(0).get(bytes, 0, size)
        return Image.makeRaster(ImageInfo(d.width(), d.height(), ColorType.BGRA_8888, ColorAlphaType.OPAQUE, ColorSpace.sRGB), bytes, row)
    }

    private fun prepare(f: AVFrame, stretch: Double, hdr: Boolean) {
        val fw = f.width() * stretch; val fh = f.height().toDouble(); val z = scale(fw.toInt(), fh.toInt())
        val d = av_frame_alloc(); dst = d
        d.width(maxOf(2, Math.round(fw * z).toInt())); d.height(maxOf(2, Math.round(fh * z).toInt())); d.format(AV_PIX_FMT_BGRA)
        // Przezroczystości nie ma w żadnym zwykłym filmie, a cztery bajty na punkt rysują się najszybciej.
        d.color_primaries(AVCOL_PRI_BT709); d.color_trc(AVCOL_TRC_IEC61966_2_1); d.colorspace(AVCOL_SPC_RGB); d.color_range(AVCOL_RANGE_JPEG)
        check(av_frame_get_buffer(d, 0) >= 0) { "brak pamięci na obraz" }
        val c = sws_alloc_context(); sws = c
        c.flags(SWS_BILINEAR); c.threads(THREADS)
        // Film HDR przeliczany zwykłym sposobem byłby szary, więc swscale sam dobiera jasność i kolory.
        if (hdr) {
            c.intent(SWS_INTENT_PERCEPTUAL); if (z >= 1f && stretch == 1.0) return
            val t = av_frame_alloc(); av_frame_copy_props(t, f); t.width(d.width() and 1.inv()); t.height(d.height() and 1.inv()); t.format(f.format())
            val s = sws_alloc_context(); s.flags(SWS_BILINEAR); s.threads(THREADS); small = s to t
            check(av_frame_get_buffer(t, 0) >= 0) { "brak pamięci na obraz" }; return
        }
        c.src_w(f.width()); c.src_h(f.height()); c.src_format(f.format()); c.dst_w(d.width()); c.dst_h(d.height()); c.dst_format(d.format())
        check(sws_init_context(c, null as SwsFilter?, null as SwsFilter?) >= 0) { "nieznany zapis obrazu" }
        val m = when (f.colorspace()) {
            AVCOL_SPC_BT709 -> SWS_CS_ITU709; AVCOL_SPC_SMPTE170M, AVCOL_SPC_BT470BG -> SWS_CS_ITU601; AVCOL_SPC_BT2020_NCL, AVCOL_SPC_BT2020_CL -> SWS_CS_BT2020
            else -> if (f.height() >= 720 || f.width() >= 1280) SWS_CS_ITU709 else SWS_CS_ITU601
        }
        sws_setColorspaceDetails(c, sws_getCoefficients(m), if (f.color_range() == AVCOL_RANGE_JPEG) 1 else 0, sws_getCoefficients(SWS_CS_DEFAULT), 1, 0, 1 shl 16, 1 shl 16)
    }
    private fun free() { sws?.let { sws_free_context(it) }; dst?.let { av_frame_free(it) }; small?.let { (c, s) -> sws_free_context(c); av_frame_free(s) }; sws = null; dst = null; small = null }
    override fun close() = free()

    companion object {
        private val THREADS = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
        /** Punkty niektórych filmów nie są kwadratowe. */
        fun stretch(s: AVStream): Double = s.codecpar().sample_aspect_ratio().let { a -> if (a.num() > 0 && a.den() > 0) av_q2d(a) else 1.0 }.takeIf { it in .1..10.0 } ?: 1.0
        fun turned(c: Canvas, img: Image, turn: Int, box: Rect, mip: MipmapMode) {
            val side = turn % 180 != 0; val w = if (side) box.height else box.width; val h = if (side) box.width else box.height
            c.save(); c.translate(box.left + box.width / 2, box.top + box.height / 2); c.rotate(turn.toFloat())
            c.drawImageRect(img, Rect.makeWH(img.width.toFloat(), img.height.toFloat()), Rect.makeXYWH(-w / 2, -h / 2, w, h), FilterMipmap(FilterMode.LINEAR, mip), null, true); c.restore()
        }
    }
}

/**
 * Film w oknie programu. Jeden wątek czyta plik, drugi robi obraz, trzeci dźwięk.
 * Czas odmierza dźwięk, a obraz się do niego dopasowuje; bez dźwięku czas odmierza zegar.
 */
internal class Film(private val path: String) : Movie {
    override var playing by mutableStateOf(true); private set
    override var ended by mutableStateOf(false); private set
    override var failed by mutableStateOf(false); private set
    override var shape by mutableStateOf(0f); private set
    override var length by mutableStateOf(0L); private set
    override var volume: Float? by mutableStateOf(loud)

    // Wszystko poniżej do końca stanu wolno zmieniać tylko pod tą blokadą.
    private val lock = Object()
    private class Item(val packet: AVPacket?, val epoch: Int)
    private inner class Queue { val items = ArrayDeque<Item>(); var bytes = 0L; var used = true
        fun clear() { items.forEach { i -> i.packet?.let { av_packet_free(it) } }; items.clear(); bytes = 0 } }
    private val pictures = Queue(); private val sounds = Queue()
    private var closed = false
    private var run = true
    /** Zwiększa się przy każdym przewinięciu; starsze klatki i dźwięk przepadają. */
    private var epoch = 0
    private var target = 0L; private var rough = false; private var wanted = false
    /** Przewinięcie, którego obraz jest już na ekranie. */
    private var seen = -1
    private var pictureDone = -1; private var soundDone = -1
    /** Zegar: w chwili [mark] film był w miejscu [base], ale nie dalej niż [cap]. */
    private var base = 0L; private var mark = 0L; private var ticking = false; private var cap = Long.MAX_VALUE

    private val latest = AtomicReference<Image?>()
    private val news = Channel<Unit>(Channel.CONFLATED)
    private var turn = 0

    private inline fun <T> locked(f: () -> T): T = synchronized(lock) { f().also { lock.notifyAll() } }
    /** Czeka, aż [ready] da wynik; null po zamknięciu filmu. */
    private inline fun <T : Any> await(ready: () -> T?): T? = synchronized(lock) { while (true) { if (closed) return null; ready()?.let { lock.notifyAll(); return it }; lock.wait() }; @Suppress("UNREACHABLE_CODE") null }

    private fun clock(): Long = if (!ticking) base else minOf(cap, base + (System.nanoTime() - mark) / 1000)
    private fun setClock(at: Long, tick: Boolean, limit: Long = Long.MAX_VALUE) { base = at; mark = System.nanoTime(); ticking = tick; cap = limit }

    private val reader = Thread({ read() }, "syncphone-film").apply { isDaemon = true; start() }

    private fun read() {
        val reel = try { Reel(path) } catch (e: Throwable) { fail(); return }
        val helpers = mutableListOf<Thread>()
        try {
            turn = reel.turn; if (reel.length > 0) length = reel.length / 1000
            val see = reel.decoder(reel.video) { it.thread_count(minOf(16, Runtime.getRuntime().availableProcessors())) }
            helpers += Thread({ guarded { watch(reel, see) } }, "syncphone-film-obraz")
            val hear = reel.sound?.let { try { reel.decoder(it) {} } catch (_: Exception) { null } }
            if (hear != null) helpers += Thread({ guarded { listen(reel, reel.sound, hear) } }, "syncphone-film-dźwięk") else locked { sounds.used = false }
            helpers.forEach { it.isDaemon = true; it.start() }
            var now = 0; var over = false
            while (true) {
                val jump = await { if (wanted) { wanted = false; pictures.clear(); sounds.clear(); now = epoch; over = false; target } else if (!over && !full()) -1L else null } ?: break
                if (jump >= 0) reel.seek(jump)
                val p = av_packet_alloc()
                if (av_read_frame(reel.fmt, p) < 0) { av_packet_free(p); over = true; put(pictures, null, now); put(sounds, null, now); continue }
                val q = when (p.stream_index()) { reel.video.index() -> pictures; reel.sound?.index() -> sounds; else -> null }
                if (q == null) av_packet_free(p) else put(q, p, now)
            }
        } catch (_: Throwable) { fail() } finally {
            locked { closed = true }
            helpers.forEach { it.join() }
            synchronized(lock) { pictures.clear(); sounds.clear() }
            reel.close(); latest.getAndSet(null)?.close()
        }
    }
    private fun fail() { failed = true; locked { closed = true; run = false; playing = false } }
    private fun guarded(f: () -> Unit) { try { f() } catch (_: Throwable) { fail() } }
    private fun full(): Boolean = pictures.bytes + sounds.bytes > QUEUE || pictures.items.size >= ENOUGH && (!sounds.used || sounds.items.size >= ENOUGH)
    private fun put(q: Queue, p: AVPacket?, e: Int) = locked {
        if (closed || e != epoch || !q.used) p?.let { av_packet_free(it) } else { q.items += Item(p, e); q.bytes += p?.size() ?: 0 }
    }
    private fun take(q: Queue): Item? = await { q.items.removeFirstOrNull()?.also { q.bytes -= it.packet?.size() ?: 0 } }

    /** Podaje [each] kolejne klatki z kolejki; [fresh] przychodzi przed pierwszą po przewinięciu, a [last] po ostatniej w pliku. */
    private inline fun decode(q: Queue, c: AVCodecContext, fresh: (Int) -> Unit, each: (AVFrame, Int) -> Unit, last: (Int) -> Unit) {
        val f = av_frame_alloc(); var mine = -1; var bad = 0
        try {
            while (true) {
                val i = take(q) ?: return
                if (i.epoch != mine) { mine = i.epoch; avcodec_flush_buffers(c); fresh(mine) }
                if (synchronized(lock) { mine != epoch }) { i.packet?.let { av_packet_free(it) }; continue }
                val sent = avcodec_send_packet(c, i.packet); i.packet?.let { av_packet_free(it) }
                // Pojedyncze uszkodzone miejsca pomijamy, ale plik bez jednej dobrej klatki nie może udawać, że się wczytuje.
                if (sent < 0 && i.packet != null && ++bad > 300 && shape == 0f && q === pictures) throw IllegalStateException("uszkodzony film")
                while (avcodec_receive_frame(c, f) >= 0) { bad = 0; each(f, mine); av_frame_unref(f) }
                if (i.packet == null) { last(mine); avcodec_flush_buffers(c) }
            }
        } finally { av_frame_free(f); avcodec_free_context(c) }
    }

    // ---- obraz ----

    private fun watch(reel: Reel, c: AVCodecContext) {
        val stretch = Painter.stretch(reel.video); val held = av_frame_alloc(); var holding = false
        var first = true; var goal = 0L; var quick = false; var at = 0L; var shown = 0L
        val step = av_q2d(reel.video.avg_frame_rate()).let { if (it in 1.0..1000.0) (1e6 / it).toLong() else 33_333L }
        val painter = Painter { w, h -> minOf(1f, 1920f / maxOf(w, h)) }
        fun show(f: AVFrame, mine: Int, time: Long) {
            val img = painter.paint(f, stretch)
            if (!first) while (true) {
                val left = synchronized(lock) {
                    if (closed || mine != epoch) -1L else (time - clock()).also { if (it > EARLY) lock.wait(if (ticking) (it / 1000).coerceIn(1, 20) else 0) }
                }
                if (left == -1L) { img.close(); return }
                if (left <= EARLY) break
            }
            // Po oddaniu obrazu ekran może go w każdej chwili zamknąć.
            if (shape == 0f) shape = if (reel.turn % 180 != 0) img.height.toFloat() / img.width else img.width.toFloat() / img.height
            shown = System.nanoTime(); latest.getAndSet(img)?.close(); news.trySend(Unit)
            if (first) { first = false; locked { if (mine == epoch) { seen = mine; if (!sounds.used) setClock(time, run) } } }
        }
        try {
            decode(pictures, c, { synchronized(lock) { goal = target; quick = rough }; first = true; at = goal; av_frame_unref(held); holding = false; c.skip_frame(AVDISCARD_DEFAULT) }, { f, mine ->
                at = reel.time(reel.video, f) ?: (at + step)
                if (first && !quick && at + step <= goal) { av_frame_unref(held); av_frame_ref(held, f); holding = true }
                else {
                    val late = if (first) 0 else synchronized(lock) { clock() } - at
                    // Gdy komputer nie nadąża, dźwięk gra dalej, a obraz gubi klatki.
                    if (late > 400_000) c.skip_frame(AVDISCARD_NONREF) else if (late < 40_000) c.skip_frame(AVDISCARD_DEFAULT)
                    if (late < 60_000 || System.nanoTime() - shown > 250_000_000) show(f, mine, at)
                }
            }, { mine ->
                // Skok za ostatnią klatkę: pokazujemy ją, zamiast zostawiać stary obraz.
                if (first && holding) show(held, mine, at)
                if (first && shape == 0f) throw IllegalStateException("film bez obrazu")
                locked { if (mine == epoch) { if (seen != mine) { seen = mine; if (!sounds.used) setClock(at, run) }; pictureDone = mine } }
                // Ostatnia klatka też ma swój czas.
                while (synchronized(lock) { if (closed || mine != epoch || sounds.used && soundDone != mine || clock() >= at + step) false else { lock.wait(if (ticking) 20 else 0); true } }) Unit
                finish(mine)
            })
        } finally { av_frame_free(held); painter.close() }
    }

    private fun finish(mine: Int) {
        val over = locked { (mine == epoch && !closed && run && pictureDone == mine && (!sounds.used || soundDone == mine)).also { if (it) { run = false; ticking = false } } }
        if (over) { playing = false; ended = true }
    }

    // ---- dźwięk ----

    private fun listen(reel: Reel, s: AVStream, c: AVCodecContext) {
        val out = try { Speaker.open(tr("Film", "Video")) } catch (_: Throwable) { null }
        if (out == null) { avcodec_free_context(c); mute(); return }
        var swr: SwrContext? = null; var kind: List<Int>? = null; val stereo = AVChannelLayout().also { av_channel_layout_default(it, 2) }
        var next = 0L; var goal = 0L; var buf = BytePointer(0L)
        /** Pisze porcjami, żeby pauza i przewinięcie działały od razu. Fałsz, gdy ta porcja jest już niepotrzebna. */
        fun write(b: ByteArray, mine: Int): Boolean {
            var i = 0
            while (i < b.size) {
                val go = synchronized(lock) { when { closed || mine != epoch -> false; run && seen == mine -> true; else -> null } }
                if (go == false) return false
                if (go == null) {
                    // Pauza: to, co już poszło do głośnika, dogrywa do końca, więc nic nie ginie.
                    if (synchronized(lock) { ticking }) { out.drain(); locked { if (mine == epoch) setClock(next, false) } }
                    await { if (mine != epoch || run && seen == mine) true else null }; continue
                }
                val part = b.copyOfRange(i, minOf(b.size, i + PART)); LiveDesk.gain(part, volume ?: 1f)
                out.write(part); i += part.size; next += part.size * 1_000_000L / RATE
                val delay = out.delay()
                synchronized(lock) { if (mine == epoch && run) {
                    val heard = next - delay; val off = heard - clock()
                    // Opóźnienie głośnika drga o kilka milisekund, więc zegar goni je łagodnie.
                    setClock(if (!ticking || kotlin.math.abs(off) > 60_000) heard else clock() + off / 10, true, next); lock.notifyAll() } }
            }
            return true
        }
        try {
            decode(sounds, c, { out.flush(); goal = synchronized(lock) { target }; next = goal; swr?.let { swr_free(it) }; swr = null; kind = null }, sound@{ f, mine ->
                val k = listOf(f.sample_rate(), f.format(), f.ch_layout().nb_channels())
                if (k != kind) {
                    swr?.let { swr_free(it) }; kind = k
                    val x = SwrContext(null)
                    if (f.ch_layout().order() == AV_CHANNEL_ORDER_UNSPEC) av_channel_layout_default(f.ch_layout(), f.ch_layout().nb_channels())
                    check(swr_alloc_set_opts2(x, stereo, AV_SAMPLE_FMT_S16, 48000, f.ch_layout(), f.format(), f.sample_rate(), 0, null) >= 0 && swr_init(x) >= 0) { "nieznany zapis dźwięku" }
                    swr = x
                }
                val room = swr_get_out_samples(swr, f.nb_samples())
                if (buf.capacity() < room * 4L) { buf.close(); buf = BytePointer(room * 4L) }
                val n = PointerPointer<BytePointer>(1L).put(0, buf).use { swr_convert(swr, it, room, f.extended_data(), f.nb_samples()) }
                if (n <= 0) return@sound
                var b = ByteArray(n * 4).also { buf.position(0).get(it) }
                val at = reel.time(s, f)
                if (at != null) {
                    val gap = at - next
                    if (gap < -30_000 && next == goal) { val cut = minOf(b.size.toLong(), -gap * RATE / 1_000_000 / 4 * 4).toInt(); if (cut == b.size) return@sound; b = b.copyOfRange(cut, b.size) }
                    else if (gap in 30_000..600_000_000L) { var rest = gap; while (rest > 0) { val z = ByteArray((minOf(rest, 200_000L) * RATE / 1_000_000 / 4 * 4).toInt()); if (z.isEmpty()) break; if (!write(z, mine)) return@sound; rest -= 200_000 } }
                }
                write(b, mine)
            }, { mine ->
                await { if (mine != epoch || seen == mine) true else null }
                out.drain(); locked { if (mine == epoch) { soundDone = mine; setClock(next, run) } }
                finish(mine)
            })
        } catch (e: Speaker.Gone) { mute() } finally { out.close(); swr?.let { swr_free(it) }; buf.close(); stereo.close() }
    }
    /** Bez głośnika film leci dalej, już według zegara. */
    private fun mute() = locked { sounds.used = false; sounds.clear(); setClock(clock(), run && seen == epoch) }

    // ---- polecenia ----

    override fun at(): Long = synchronized(lock) { if (ended) length else (clock() / 1000).coerceIn(0, if (length > 0) length else Long.MAX_VALUE) }
    override fun play() {
        if (failed) return
        if (ended || synchronized(lock) { pictureDone == epoch && (!sounds.used || soundDone == epoch) }) seek(0)
        locked { run = true; if (!sounds.used || soundDone == epoch) if (seen == epoch) setClock(clock(), true) }
        playing = true
    }
    override fun pause() { locked { run = false; if (!sounds.used || soundDone == epoch) setClock(clock(), false) }; playing = false }
    override fun seek(ms: Long, rough: Boolean) {
        ended = false
        locked { target = (if (length > 0) ms.coerceIn(0, length) else maxOf(0, ms)) * 1000; this.rough = rough; epoch++; wanted = true; setClock(target, false) }
    }
    override fun close() { loud = volume ?: 1f; locked { closed = true } }

    @Composable
    override fun Picture(modifier: Modifier) {
        var shown by remember { mutableStateOf<Image?>(null) }
        LaunchedEffect(this) { for (x in news) withFrameNanos { latest.getAndSet(null)?.let { val old = shown; shown = it; old?.close() } } }
        DisposableEffect(this) { onDispose { shown?.close(); shown = null } }
        Canvas(modifier.fillMaxSize()) {
            val img = shown ?: return@Canvas; if (img.isClosed) return@Canvas
            val side = turn % 180 != 0; val w = if (side) img.height else img.width; val h = if (side) img.width else img.height
            val k = minOf(size.width / w, size.height / h)
            drawIntoCanvas { Painter.turned(it.nativeCanvas, img, turn, Rect.makeXYWH((size.width - w * k) / 2, (size.height - h * k) / 2, w * k, h * k), if (k < .6f) MipmapMode.LINEAR else MipmapMode.NONE) }
        }
    }

    companion object {
        /** Głośność zostaje na następne filmy. */
        @Volatile private var loud = 1f
        private const val QUEUE = 48_000_000L
        private const val ENOUGH = 100
        private const val EARLY = 4_000L
        /** Bajty dźwięku na sekundę i jedna porcja, czyli 20 ms. */
        private const val RATE = 192_000L; private const val PART = 3840

        /** Obraz do miniatury: klatka z początku filmu, a w długim filmie trochę dalej, bo początek bywa czarny. */
        fun still(path: String, px: Int): Image? = try { Reel(path).use { r ->
            val c = r.decoder(r.video) { it.skip_frame(AVDISCARD_NONKEY); it.thread_count(1) }
            val p = av_packet_alloc(); val f = av_frame_alloc()
            try {
                if (r.length > 60_000_000) r.seek(r.length / 10)
                var got = false; var left = 3000
                while (!got && left-- > 0) {
                    val end = av_read_frame(r.fmt, p) < 0
                    if (!end && p.stream_index() != r.video.index()) { av_packet_unref(p); continue }
                    avcodec_send_packet(c, if (end) null else p); av_packet_unref(p); got = avcodec_receive_frame(c, f) >= 0
                    if (end) break
                }
                if (!got) null else Painter { w, h -> pl.syncphone.ui.shrink(w, h, px) }.use { it.paint(f, Painter.stretch(r.video)) }.use { img ->
                    val side = r.turn % 180 != 0; val w = if (side) img.height else img.width; val h = if (side) img.width else img.height
                    Surface.makeRasterN32Premul(w, h).use { s -> Painter.turned(s.canvas, img, r.turn, Rect.makeWH(w.toFloat(), h.toFloat()), MipmapMode.NONE); s.makeImageSnapshot() }
                }
            } finally { av_frame_free(f); av_packet_free(p); avcodec_free_context(c) }
        } } catch (_: Throwable) { null }
    }
}

/** Głośnik, który wie, ile dźwięku jeszcze czeka; bez tego obraz rozjeżdżałby się z głosem. */
internal interface Speaker {
    class Gone : Exception()
    fun write(b: ByteArray)
    /** Mikrosekundy od zapisu do usłyszenia. */
    fun delay(): Long
    fun drain()
    fun flush()
    fun close()

    companion object {
        fun open(name: String): Speaker = try { Pulse(name) } catch (_: Throwable) { Alsa() }
    }

    /** PulseAudio albo PipeWire, przez bibliotekę obecną na każdym pulpicie. */
    private class Pulse(name: String) : Speaker {
        private val s: com.sun.jna.Pointer
        init {
            val spec = Spec().apply { format = 3; rate = 48000; channels = 2 }
            // Około 120 ms zapasu: tyle wystarcza, żeby nie trzeszczało, a głośność i pauza reagują od razu.
            val room = Room().apply { maxlength = -1; tlength = 23040; prebuf = 7680; minreq = -1; fragsize = -1 }
            s = P.pa_simple_new(null, "SyncPhone", 1, null, name, spec, null, room, IntByReference()) ?: throw Gone()
        }
        override fun write(b: ByteArray) { if (P.pa_simple_write(s, b, com.sun.jna.NativeLong(b.size.toLong()), null) < 0) throw Gone() }
        override fun delay() = P.pa_simple_get_latency(s, null).coerceIn(0, 3_000_000)
        override fun drain() { P.pa_simple_drain(s, null) }
        override fun flush() { P.pa_simple_flush(s, null) }
        override fun close() = P.pa_simple_free(s)
    }

    /** Bez serwera dźwięku zostaje zwykłe wyjście ALSA. */
    private class Alsa : Speaker {
        private val line = javax.sound.sampled.AudioFormat(48000f, 16, 2, true, false).let { f -> javax.sound.sampled.AudioSystem.getSourceDataLine(f).apply { open(f, 23040); start() } }
        private var written = 0L
        override fun write(b: ByteArray) { line.write(b, 0, b.size); written += b.size / 4 }
        override fun delay() = ((written - line.longFramePosition) * 1_000_000 / 48000).coerceIn(0, 3_000_000)
        override fun drain() = line.drain()
        override fun flush() { line.flush(); written = line.longFramePosition }
        override fun close() = line.close()
    }

    @Structure.FieldOrder("format", "rate", "channels")
    class Spec : Structure() { @JvmField var format = 0; @JvmField var rate = 0; @JvmField var channels: Byte = 0 }
    @Structure.FieldOrder("maxlength", "tlength", "prebuf", "minreq", "fragsize")
    class Room : Structure() { @JvmField var maxlength = 0; @JvmField var tlength = 0; @JvmField var prebuf = 0; @JvmField var minreq = 0; @JvmField var fragsize = 0 }

    @Suppress("FunctionName")
    interface LibPulse : Library {
        fun pa_simple_new(server: String?, name: String, dir: Int, dev: String?, stream: String, spec: Spec, map: com.sun.jna.Pointer?, attr: Room, error: IntByReference): com.sun.jna.Pointer?
        fun pa_simple_write(s: com.sun.jna.Pointer, data: ByteArray, n: com.sun.jna.NativeLong, error: IntByReference?): Int
        fun pa_simple_get_latency(s: com.sun.jna.Pointer, error: IntByReference?): Long
        fun pa_simple_drain(s: com.sun.jna.Pointer, error: IntByReference?): Int
        fun pa_simple_flush(s: com.sun.jna.Pointer, error: IntByReference?): Int
        fun pa_simple_free(s: com.sun.jna.Pointer)
    }
}
private val P: Speaker.LibPulse by lazy { Native.load("pulse-simple", Speaker.LibPulse::class.java, mapOf(Library.OPTION_STRING_ENCODING to "UTF-8")) }
