package pl.syncphone.desktop

import com.sun.jna.Callback
import com.sun.jna.CallbackThreadInitializer
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Surowy obraz w pamięci pulpitu; ważny tylko w trakcie wywołania. */
class RawPicture(val data: Pointer, val w: Int, val h: Int, val stride: Int, val format: Int)

/**
 * Obraz ekranu z PipeWire, dokładnie ten, na który zgodził się użytkownik w portalu.
 * Pulpit przysyła klatkę tylko wtedy, gdy coś się zmieniło.
 */
class PipeStream(node: Int, private val got: (RawPicture) -> Unit, private val gone: () -> Unit) : AutoCloseable {
    @Suppress("FunctionName") private interface Lib : Library {
        fun pw_init(argc: Pointer?, argv: Pointer?)
        fun pw_thread_loop_new(name: String, props: Pointer?): Pointer?
        fun pw_thread_loop_get_loop(l: Pointer): Pointer
        fun pw_thread_loop_start(l: Pointer): Int
        fun pw_thread_loop_stop(l: Pointer)
        fun pw_thread_loop_lock(l: Pointer)
        fun pw_thread_loop_unlock(l: Pointer)
        fun pw_thread_loop_destroy(l: Pointer)
        fun pw_context_new(loop: Pointer, props: Pointer?, extra: Long): Pointer?
        fun pw_context_connect(c: Pointer, props: Pointer?, extra: Long): Pointer?
        fun pw_context_destroy(c: Pointer)
        fun pw_core_disconnect(c: Pointer): Int
        fun pw_properties_new_string(s: String): Pointer
        fun pw_stream_new(core: Pointer, name: String, props: Pointer): Pointer?
        fun pw_stream_add_listener(s: Pointer, hook: Pointer, events: Pointer, data: Pointer?)
        fun pw_stream_connect(s: Pointer, direction: Int, target: Int, flags: Int, params: Pointer, n: Int): Int
        fun pw_stream_update_params(s: Pointer, params: Pointer, n: Int): Int
        fun pw_stream_dequeue_buffer(s: Pointer): Pointer?
        fun pw_stream_queue_buffer(s: Pointer, b: Pointer): Int
        fun pw_stream_destroy(s: Pointer)
    }
    private interface StateChanged : Callback { fun invoke(data: Pointer?, old: Int, now: Int, error: String?) }
    private interface ParamChanged : Callback { fun invoke(data: Pointer?, id: Int, param: Pointer?) }
    private interface Process : Callback { fun invoke(data: Pointer?) }

    private val pw: Lib = Native.load("libpipewire-0.3.so.0", Lib::class.java)
    private var w = 0; private var h = 0; private var format = 0
    @Volatile private var closed = false

    // Biblioteka trzyma tylko adresy, więc tych obiektów nie może zabrać odśmiecanie.
    private val state = object : StateChanged { override fun invoke(data: Pointer?, old: Int, now: Int, error: String?) { if (!closed && (now == ERROR || now == UNCONNECTED)) gone() } }
    private val param = object : ParamChanged { override fun invoke(data: Pointer?, id: Int, param: Pointer?) { if (id == FORMAT && param != null) agreed(param) } }
    private val process = object : Process { override fun invoke(data: Pointer?) = take() }
    private val events = Memory(96).apply {
        clear(); setInt(0, 2)
        for ((at, c) in listOf(16L to state, 40L to param, 64L to process)) { Native.setCallbackThreadInitializer(c, THREAD); setPointer(at, com.sun.jna.CallbackReference.getFunctionPointer(c)) }
    }
    private val hook = Memory(64).apply { clear() }
    private val wanted = pod(OBJECT_FORMAT, ENUM_FORMAT) {
        prop(1, ID, 2); prop(2, ID, 1)
        choice(0x20001, ENUM, ID, 4, BGRX, BGRX, BGRA, RGBX, RGBA)
        choice(0x20003, RANGE, RECTANGLE, 8, 1920, 1080, 1, 1, 16384, 16384)
        choice(0x20004, RANGE, FRACTION, 8, 0, 1, 0, 1, 240, 1)
        choice(0x20005, RANGE, FRACTION, 8, FPS, 1, 1, 1, FPS, 1)
    }
    /** Tylko zwykła pamięć: obrazu z karty graficznej nie umielibyśmy odczytać. */
    private val memory = pod(OBJECT_BUFFERS, BUFFERS) { choice(6, FLAGS, INT, 4, 6) }
    private val loop: Pointer; private var context: Pointer? = null; private var core: Pointer? = null
    private var stream: Pointer? = null

    init {
        pw.pw_init(null, null)
        loop = pw.pw_thread_loop_new("syncphone-obraz", null) ?: throw IllegalStateException("brak pętli PipeWire")
        try {
            // Wszystko przed startem pętli, więc blokada nie jest jeszcze potrzebna.
            context = pw.pw_context_new(pw.pw_thread_loop_get_loop(loop), null, 0) ?: throw IllegalStateException("brak kontekstu PipeWire")
            core = pw.pw_context_connect(context!!, null, 0) ?: throw IllegalStateException("PipeWire nie działa")
            val s = pw.pw_stream_new(core!!, "SyncPhone", pw.pw_properties_new_string("media.type=Video media.category=Capture media.role=Screen")) ?: throw IllegalStateException("brak strumienia")
            stream = s
            pw.pw_stream_add_listener(s, hook, events, null)
            val r = pw.pw_stream_connect(s, 0, node, AUTOCONNECT or MAP_BUFFERS or DONT_RECONNECT, Memory(8).apply { setPointer(0, wanted) }, 1)
            if (r < 0) throw IllegalStateException("strumień: $r")
            if (pw.pw_thread_loop_start(loop) < 0) throw IllegalStateException("pętla nie ruszyła")
        } catch (e: Throwable) { close(); throw e }
    }

    /** Pulpit wybrał rozmiar i układ kolorów. */
    private fun agreed(p: Pointer) {
        val end = 8 + p.getInt(0); var at = 16L
        while (at + 16 <= end) {
            val key = p.getInt(at); val size = p.getInt(at + 8); val type = p.getInt(at + 12)
            val v = if (type == CHOICE) at + 32 else at + 16
            when (key) { 0x20001 -> format = p.getInt(v); 0x20003 -> { w = p.getInt(v); h = p.getInt(v + 4) } }
            at += 16 + ((size + 7) and 7.inv())
        }
        stream?.let { pw.pw_stream_update_params(it, Memory(8).apply { setPointer(0, memory) }, 1) }
    }

    private fun take() {
        val s = stream ?: return
        // Liczy się tylko najnowsza klatka.
        var last: Pointer? = null
        while (true) { val b = pw.pw_stream_dequeue_buffer(s) ?: break; last?.let { pw.pw_stream_queue_buffer(s, it) }; last = b }
        val b = last ?: return
        try {
            val buffer = b.getPointer(0); if (buffer.getInt(4) < 1) return
            val d = buffer.getPointer(16); val data = d.getPointer(24) ?: return; val chunk = d.getPointer(32)
            val offset = chunk.getInt(0); val size = chunk.getInt(4); val stride = chunk.getInt(8).let { if (it > 0) it else w * 4 }
            // Sam ruch kursora albo uszkodzona klatka przychodzą bez obrazu.
            if (closed || w == 0 || size <= 0 || chunk.getInt(12) and 1 != 0 || offset + stride.toLong() * (h - 1) + w * 4 > (d.getInt(20).toLong() and 0xffffffffL)) return
            got(RawPicture(data.share(offset.toLong()), w, h, stride, format))
        } finally { pw.pw_stream_queue_buffer(s, b) }
    }

    /** Nie wolno wołać z wątku, w którym przychodzą klatki. */
    @Synchronized override fun close() {
        if (closed) return
        closed = true
        pw.pw_thread_loop_stop(loop)
        stream?.let { pw.pw_stream_destroy(it) }; core?.let { pw.pw_core_disconnect(it) }; context?.let { pw.pw_context_destroy(it) }
        stream = null; pw.pw_thread_loop_destroy(loop)
    }

    companion object {
        const val RGBX = 7; const val BGRX = 8; const val RGBA = 11; const val BGRA = 12
        const val FPS = 30
        private const val ERROR = -1; private const val UNCONNECTED = 0
        private const val AUTOCONNECT = 1; private const val MAP_BUFFERS = 4; private const val DONT_RECONNECT = 128
        private const val OBJECT_FORMAT = 0x40003; private const val OBJECT_BUFFERS = 0x40004
        private const val ENUM_FORMAT = 3; private const val FORMAT = 4; private const val BUFFERS = 5
        private const val ID = 3; private const val INT = 4; private const val RECTANGLE = 10; private const val FRACTION = 11; private const val OBJECT = 15; private const val CHOICE = 19
        private const val RANGE = 1; private const val ENUM = 3; private const val FLAGS = 4
        private val THREAD = CallbackThreadInitializer(true, false, "syncphone-obraz")

        /** Opis w binarnym zapisie PipeWire (SPA POD). */
        private class Pod(val b: ByteBuffer) {
            fun prop(key: Int, type: Int, v: Int) { b.putInt(key).putInt(0).putInt(4).putInt(type).putInt(v).putInt(0) }
            fun choice(key: Int, kind: Int, type: Int, size: Int, vararg v: Int) {
                b.putInt(key).putInt(0).putInt(16 + v.size * 4).putInt(CHOICE).putInt(kind).putInt(0).putInt(size).putInt(type); v.forEach(b::putInt)
                while (b.position() % 8 != 0) b.putInt(0)
            }
        }
        private fun pod(type: Int, id: Int, fill: Pod.() -> Unit): Memory {
            val b = ByteBuffer.allocate(1024).order(ByteOrder.nativeOrder()); b.position(16); Pod(b).fill()
            val n = b.position(); b.putInt(0, n - 8).putInt(4, OBJECT).putInt(8, type).putInt(12, id)
            return Memory(n.toLong()).apply { write(0, b.array(), 0, n) }
        }
    }
}
