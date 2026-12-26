package pl.syncphone.desktop

import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.NativeLong
import org.bytedeco.ffmpeg.global.avutil.*
import org.bytedeco.ffmpeg.global.swscale.*
import org.bytedeco.ffmpeg.swscale.SwsContext
import org.bytedeco.javacpp.BytePointer
import org.bytedeco.javacpp.DoublePointer
import org.bytedeco.javacpp.IntPointer
import org.bytedeco.javacpp.PointerPointer
import org.jetbrains.skia.*
import pl.syncphone.core.Live
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Obraz z kamery telefonu: ustawiony prosto, wpisany w poziomy kadr i podany innym programom jako kamera „SyncPhone”.
 * Pracuje we własnym wątku, żeby przetwarzanie obrazu nie wstrzymywało dźwięku.
 */
class CameraDesk(private val log: (String) -> Unit, private val refresh: () -> Unit, private val preview: (Image) -> Unit) {
    private class Packet(val flags: Int, val data: ByteArray)
    private val queue = ArrayBlockingQueue<Packet>(30)
    @Volatile private var closed = false
    private val waiting = AtomicBoolean(true)

    fun add(flags: Int, data: ByteArray) {
        if (waiting.get()) { if (flags and Live.KEY == 0) return; waiting.set(false) }
        // Po zgubionej klatce następne byłyby zepsute, więc czekamy na pełną.
        if (!queue.offer(Packet(flags, data))) { queue.clear(); waiting.set(true); refresh() }
    }

    private val thread = Thread(::run, "syncphone-kamera").apply { isDaemon = true; start() }

    private fun run() {
        var flags = 0
        var out: Output? = null; var looked = 0L
        // Dodatek można zainstalować już w trakcie pracy kamery.
        fun find() { val n = System.nanoTime(); if (out != null || looked != 0L && n - looked < 2_000_000_000) return; looked = n; out = try { VirtualCamera.device()?.let { Output(it) } } catch (e: Throwable) { log("wirtualna kamera: $e"); null } }
        val canvas = Surface.makeRaster(ImageInfo(W, H, ColorType.BGRA_8888, ColorAlphaType.OPAQUE, ColorSpace.sRGB)); val pixels = Bitmap().apply { allocPixels(canvas.imageInfo) }
        val video = try { Video { img -> img.use { draw(canvas.canvas, it, flags) }; find(); out?.let { canvas.readPixels(pixels, 0, 0); it.write(pixels.peekPixels()!!.addr) }; if (!closed) preview(canvas.makeImageSnapshot()) } } catch (e: Throwable) { log("kamera: $e"); out?.close(); return }
        try {
            while (!closed) {
                val x = queue.poll(200, TimeUnit.MILLISECONDS)
                // Gdy sieć zniknie, programy dalej dostają ostatni obraz, zamiast zgubić kamerę.
                if (x == null) { out?.repeat(); continue }
                flags = x.flags
                if (!video.decode(x.data, queue.size < 3)) { waiting.set(true); refresh() }
            }
        } catch (_: InterruptedException) {} catch (e: Exception) { log("kamera: $e") }
        finally { video.close(); out?.close(); canvas.close(); pixels.close() }
    }

    private fun draw(c: Canvas, img: Image, flags: Int) {
        val turn = flags shr Live.TURN and 3; val side = turn % 2 == 1
        val w = if (side) img.height else img.width; val h = if (side) img.width else img.height
        val k = minOf(W.toFloat() / w, H.toFloat() / h)
        if (w * H != h * W) c.clear(Color.BLACK)
        c.save(); c.translate(W / 2f, H / 2f)
        if (flags and Live.MIRROR != 0) c.scale(-1f, 1f)
        c.rotate(turn * 90f); c.scale(k, k)
        c.drawImageRect(img, Rect.makeWH(img.width.toFloat(), img.height.toFloat()), Rect.makeXYWH(-img.width / 2f, -img.height / 2f, img.width.toFloat(), img.height.toFloat()), FilterMipmap(FilterMode.LINEAR, MipmapMode.NONE), null, true); c.restore()
    }

    fun close() { closed = true; thread.interrupt(); if (Thread.currentThread() !== thread) thread.join(1000) }

    /** Zapis do modułu v4l2loopback; YUYV rozumie każdy program. */
    private class Output(device: File) {
        private val sws: SwsContext
        private val raw = BytePointer(av_malloc(SIZE + 64)).capacity(SIZE + 64)
        private val dst = PointerPointer<BytePointer>(4).put(0, raw); private val dstRow = IntPointer(W * 2, 0, 0, 0)
        private val src = PointerPointer<BytePointer>(4); private val srcRow = IntPointer(W * 4, 0, 0, 0)
        private val path = device.path
        private var fd = open(true)
        private var ready = false
        init {
            sws = sws_getContext(W, H, AV_PIX_FMT_BGRA, W, H, AV_PIX_FMT_YUYV422, SWS_POINT, null, null, null as DoublePointer?)
            sws_setColorspaceDetails(sws, sws_getCoefficients(SWS_CS_DEFAULT), 1, sws_getCoefficients(SWS_CS_ITU601), 0, 0, 1 shl 16, 1 shl 16)
        }

        /**
         * Moduł 0.12 zwalnia kamerę po zamknięciu tylko temu, kto ogłosił start strumienia; bez tego drugie włączenie się nie uda.
         * Nowsze moduły zwalniają ją same, a po ogłoszeniu mogą odmówić zwykłego zapisu.
         */
        private fun open(announce: Boolean): Int {
            val fd = C.open(path, O_RDWR or O_NONBLOCK or O_CLOEXEC); check(fd >= 0) { "nie można otworzyć $path, błąd ${Native.getLastError()}" }
            // struct v4l2_format: rodzaj, a od ósmego bajtu szerokość, wysokość, format, pole, bajty w wierszu, rozmiar i przestrzeń barw.
            val f = Memory(208).apply { clear(); listOf(W, H, YUYV, 1, W * 2, SIZE.toInt(), 8).forEachIndexed { i, v -> setInt(8L + i * 4, v) }; setInt(0, OUTPUT) }
            if (C.ioctl(fd, S_FMT, f) < 0 || f.getInt(8) != W || f.getInt(12) != H || f.getInt(16) != YUYV) { val e = Native.getLastError(); C.close(fd); throw IllegalStateException("$path odmawia formatu, błąd $e") }
            if (announce) C.ioctl(fd, STREAMON, Memory(4).apply { setInt(0, OUTPUT) })
            return fd
        }
        fun write(addr: Long) {
            src.put(0, object : BytePointer() { init { address = addr } })
            sws_scale(sws, src, srcRow, 0, H, dst, dstRow); val first = !ready; ready = true
            if (put() < 0 && first && Native.getLastError() != EAGAIN) { C.close(fd); fd = open(false); check(put() >= 0) { "$path nie przyjmuje obrazu, błąd ${Native.getLastError()}" } }
        }
        private fun put() = C.write(fd, com.sun.jna.Pointer(raw.address()), NativeLong(SIZE)).toLong()
        fun repeat() { if (ready) put() }
        fun close() { C.close(fd); sws_freeContext(sws); av_free(raw); dst.close(); dstRow.close(); src.close(); srcRow.close() }
    }

    @Suppress("FunctionName")
    private interface LibC : Library {
        fun open(path: String, flags: Int): Int
        fun ioctl(fd: Int, what: NativeLong, arg: com.sun.jna.Pointer): Int
        fun write(fd: Int, data: com.sun.jna.Pointer, n: NativeLong): NativeLong
        fun close(fd: Int): Int
    }

    companion object {
        /** Stały rozmiar: programy gubią kamerę, gdy zmienia się on w trakcie rozmowy. */
        const val W = 1920; const val H = 1080
        private const val SIZE = W * H * 2L
        private const val YUYV = 0x56595559; private const val OUTPUT = 2
        private const val O_RDWR = 2; private const val O_NONBLOCK = 0x800; private const val O_CLOEXEC = 0x80000; private const val EAGAIN = 11
        private val S_FMT = NativeLong(0xC0D05605); private val STREAMON = NativeLong(0x40045612)
        private val C by lazy { Native.load("c", LibC::class.java) }
    }
}
