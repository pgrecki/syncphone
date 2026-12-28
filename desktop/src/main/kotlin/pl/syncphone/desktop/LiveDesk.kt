package pl.syncphone.desktop

import org.jetbrains.skia.Image
import pl.syncphone.core.*
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Obraz i dźwięk po stronie komputera. */
class LiveDesk(private val log: (String) -> Unit) : LiveSide {
    /** Najnowsza klatka z telefonu; kto ją zabierze, ten ją zamyka. */
    val latest = AtomicReference<Image?>()
    /** Głośność telefonu na komputerze i komputera na telefonie. */
    @Volatile var phoneVolume = .8f
    @Volatile var computerVolume = 1f
    /** Czułość mikrofonu telefonu; 0,65 to dźwięk bez zmian. */
    @Volatile var micVolume = .65f
    /** Obraz z kamery, taki sam jak ten, który widzą inne programy. */
    val latestCamera = AtomicReference<Image?>()
    private var camera: CameraDesk? = null
    private var video: Video? = null
    private val players = ConcurrentHashMap<String, Player>()
    private val mics = ConcurrentHashMap<String, Player>()
    private val recorders = ConcurrentHashMap<String, Recorder>()

    /** Podpina program: czy telefon ma już zgodę, jak o nią zapytać i czym sterować. */
    interface Boss { fun allowed(pid: String, f: Feed): Boolean; fun ask(l: Live, f: Feed); fun asked(l: Live); fun control(l: Live, f: Feed): Control }
    lateinit var boss: Boss
    private val controls = ConcurrentHashMap<Pair<String, Feed>, Control>()
    /** Użytkownik odpowiedział na pytanie o sterowanie. */
    fun begin(l: Live, f: Feed) { if (l.state.of(f).phase == Phase.ASKING) controls.put(l.pid to f, boss.control(l, f))?.close() }

    override fun start(l: Live, f: Feed) {
        if (f == Feed.CONTROL || f == Feed.DESKTOP) { if (boss.allowed(l.pid, f)) begin(l, f) else boss.ask(l, f); return }
        if (f != Feed.COMPUTER_SOUND) { l.report(f, Phase.OFF, Why.UNSUPPORTED); return }
        val r = Recorder(l)
        recorders.put(l.pid, r)?.close()
        Thread(r, "syncphone-dźwięk").apply { isDaemon = true; start() }
    }
    override fun message(l: Live, m: LiveMsg) { for (f in listOf(Feed.DESKTOP, Feed.CONTROL)) if (l.state.on(f)) { controls[l.pid to f]?.add(m); return } }
    override fun needKey(l: Live, f: Feed) { controls[l.pid to f]?.needKey() }
    override fun congested(l: Live, f: Feed) { controls[l.pid to f]?.congested() }
    override fun stop(l: Live, f: Feed) { if (f == Feed.CONTROL || f == Feed.DESKTOP) { controls.remove(l.pid to f)?.close(); boss.asked(l) } else recorders.remove(l.pid)?.close() }

    override fun changed(l: Live, f: Feed, on: Boolean) {
        when (f) {
            Feed.SCREEN -> synchronized(this) { video?.close(); video = if (on) try { Video { latest.getAndSet(it)?.close() } } catch (e: Throwable) { log("obraz: $e"); null } else null; if (!on) latest.getAndSet(null)?.close() }
            Feed.PHONE_SOUND -> { players.remove(l.pid)?.close(); if (on) players[l.pid] = Player(::speaker) { gain(it, phoneVolume) } }
            Feed.CAMERA -> synchronized(this) { camera?.close(); camera = if (on) CameraDesk(log, { l.send(LiveMsg("refresh", f)) }) { latestCamera.getAndSet(it)?.close() } else null; if (!on) latestCamera.getAndSet(null)?.close() }
            Feed.MIC -> { mics.remove(l.pid)?.close(); if (on) mics[l.pid] = Player(::microphone) { boost(it, micVolume / .65f) } }
            else -> {}
        }
    }

    override fun frame(l: Live, f: Feed, flags: Int, time: Long, data: ByteArray) {
        when (f) {
            Feed.SCREEN -> synchronized(this) { val v = video ?: return; if (!v.decode(data)) l.send(LiveMsg("refresh", f)) }
            Feed.PHONE_SOUND -> players[l.pid]?.add(data)
            Feed.MIC -> mics[l.pid]?.add(data)
            Feed.CAMERA -> synchronized(this) { camera }?.add(flags, data)
            else -> {}
        }
    }

    fun close() { controls.values.forEach { it.close() }; recorders.values.forEach { it.close() }; (players.values + mics.values).forEach { it.close() }; synchronized(this) { camera?.close(); camera = null } }

    /** Gra dźwięk telefonu. Nadmiar po zacięciu sieci pomija, żeby nie spóźniał się za obrazem. */
    private inner class Player(private val open: (Player) -> OutputStream?, private val level: (ByteArray) -> Unit) {
        private val queue = ArrayBlockingQueue<ByteArray>(100)
        @Volatile private var closed = false
        var proc: Process? = null
        private val thread = Thread({ run() }, "syncphone-głośnik").apply { isDaemon = true; start() }
        fun add(b: ByteArray) { if (!queue.offer(b)) { queue.poll(); queue.offer(b) } }
        private fun run() {
            val out = open(this) ?: return
            // To, co przyszło w trakcie otwierania, byłoby stałym opóźnieniem.
            queue.clear()
            var start = 0L; var written = 0L
            try {
                while (!closed) {
                    val b = queue.poll(1, TimeUnit.SECONDS) ?: continue
                    val now = System.nanoTime()
                    val waiting = written - (now - start) * RATE / 1_000_000_000L
                    if (start == 0L || waiting < 0) { start = now; written = 0 } else if (waiting > RATE / 4) continue
                    level(b); out.write(b, 0, b.size); out.flush(); written += b.size
                }
            } catch (_: Exception) {} finally { try { out.close() } catch (_: Exception) {}; if (closed || proc?.isAlive != true) proc?.destroy() }
        }
        fun close() { closed = true; thread.interrupt() }
    }

    private fun speaker(p: Player): OutputStream? {
        try {
            val x = ProcessBuilder("pacat", "--playback", "--raw", "--format=s16le", "--rate=48000", "--channels=2", "--latency-msec=60", "--client-name=SyncPhone", "--stream-name=" + tr("Telefon", "Phone"))
                .redirectError(ProcessBuilder.Redirect.DISCARD).redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
            p.proc = x
            if (!x.waitFor(150, TimeUnit.MILLISECONDS)) return x.outputStream
        } catch (_: Exception) {}
        // Bez PulseAudio i PipeWire zostaje zwykłe wyjście ALSA.
        return try {
            val fmt = javax.sound.sampled.AudioFormat(48000f, 16, 2, true, false)
            val line = javax.sound.sampled.AudioSystem.getSourceDataLine(fmt); line.open(fmt, 48000 * 4 / 10); line.start()
            object : OutputStream() { override fun write(b: Int) {}; override fun write(b: ByteArray, o: Int, n: Int) { line.write(b, o, n) }; override fun close() { line.close() } }
        } catch (e: Exception) { log("głośnik: $e"); null }
    }

    /** Drugie wyjście „SyncPhone”, którego inne programy słuchają jak mikrofonu. */
    private fun microphone(p: Player): OutputStream? = try {
        val x = ProcessBuilder("sh", "-c", MICROPHONE).redirectError(ProcessBuilder.Redirect.DISCARD).start(); p.proc = x
        if (x.inputStream.read() < 0) { log("mikrofon: brak pactl albo serwera dźwięku"); null } else x.outputStream
    } catch (e: Exception) { log("mikrofon: $e"); null }

    /**
     * Dźwięk komputera kierujemy na osobne wyjście „SyncPhone”, więc głośniki milkną, a gra tylko telefon.
     * Sprząta powłoka, nie Java: gdyby program nagle zniknął, dźwięk i tak wróci na głośniki.
     */
    private inner class Recorder(val l: Live) : Runnable {
        private val p: Process? = try { ProcessBuilder("sh", "-c", CAPTURE).redirectError(ProcessBuilder.Redirect.DISCARD).start() } catch (_: Exception) { null }
        @Volatile private var closed = false
        override fun run() {
            val i: InputStream = p?.inputStream ?: run { l.report(Feed.COMPUTER_SOUND, Phase.OFF, Why.FAILED); return }
            var started = false; val b = ByteArray(CHUNK); var quiet = 0; var time = 0L
            try {
                while (!closed) {
                    if (i.readNBytes(b, 0, CHUNK) < CHUNK) break
                    if (closed) break
                    if (!started) { started = true; l.report(Feed.COMPUTER_SOUND, Phase.ON) }
                    time += 10_000
                    // Ciszy nie trzeba przesyłać; oszczędza to baterię telefonu.
                    quiet = if (b.all { it == 0.toByte() }) quiet + 1 else 0
                    if (quiet > 50) continue
                    l.send(Feed.COMPUTER_SOUND, 0, time, b.copyOf().also { gain(it, computerVolume) })
                }
            } catch (_: Exception) {}
            close()
            if (recorders.remove(l.pid, this)) l.report(Feed.COMPUTER_SOUND, Phase.OFF, if (started) Why.ENDED else Why.FAILED)
        }
        fun close() { closed = true; try { p?.outputStream?.close() } catch (_: Exception) {} }
    }

    companion object {
        private const val RATE = 48000L * 4
        private const val CHUNK = 1920
        private const val CLEAN = "pactl list short modules 2>/dev/null | grep -w 'sink_name=syncphone' | cut -f1 | while read m; do pactl unload-module \$m; done"
        private val CAPTURE = """
            $CLEAN
            old=$(pactl get-default-sink) || exit 3
            m=$(pactl load-module module-null-sink sink_name=syncphone rate=48000 channels=2 sink_properties=device.description=SyncPhone) || exit 3
            trap '' TERM INT HUP
            pactl set-default-sink syncphone
            pactl list short sink-inputs | cut -f1 | while read i; do pactl move-sink-input ${'$'}i syncphone; done
            parec -d syncphone.monitor --raw --format=s16le --rate=48000 --channels=2 --latency-msec=20 --client-name=SyncPhone &
            r=${'$'}!
            exec 1>&-
            cat >/dev/null
            kill ${'$'}r
            pactl set-default-sink "${'$'}old"
            pactl unload-module ${'$'}m
        """.trimIndent()
        private const val CLEAN_MIC = "pactl list short modules 2>/dev/null | grep syncphone_mic | cut -f1 | sort -rn | while read m; do pactl unload-module \$m; done"
        // Domyślny mikrofon i głośniki zostają takie, jakie były. Sprząta powłoka, gdy skończy się wejście.
        private val MICROPHONE = """
            $CLEAN_MIC
            sink=$(pactl get-default-sink) || exit 3; source=$(pactl get-default-source)
            pactl load-module module-null-sink sink_name=syncphone_mic rate=48000 channels=2 sink_properties=device.description=SyncPhone-mikrofon >/dev/null || exit 3
            pactl load-module module-remap-source master=syncphone_mic.monitor source_name=syncphone_mic_in source_properties=device.description=SyncPhone >/dev/null || { $CLEAN_MIC; exit 3; }
            trap '' TERM INT HUP
            sleep .2
            [ "$(pactl get-default-sink)" = "${'$'}sink" ] || pactl set-default-sink "${'$'}sink"
            [ -z "${'$'}source" ] || [ "$(pactl get-default-source)" = "${'$'}source" ] || pactl set-default-source "${'$'}source"
            echo
            pacat --playback -d syncphone_mic --raw --format=s16le --rate=48000 --channels=2 --latency-msec=40 --client-name=SyncPhone --stream-name=Mikrofon >/dev/null
            $CLEAN_MIC
        """.trimIndent()
        /** Po nagłym wyłączeniu komputera nic nie powinno zostać, ale lepiej sprawdzić. */
        fun clean() { try { ProcessBuilder("sh", "-c", "$CLEAN; $CLEAN_MIC").start() } catch (_: Exception) {} }

        /** Jak [gain], ale może też wzmocnić cichy mikrofon. */
        fun boost(b: ByteArray, v: Float) {
            val k = v * v; if (kotlin.math.abs(k - 1) < .02f) return; var i = 0
            while (i + 1 < b.size) { val n = (((b[i].toInt() and 255) or (b[i + 1].toInt() shl 8)) * k).toInt().coerceIn(-32768, 32767); b[i] = n.toByte(); b[i + 1] = (n shr 8).toByte(); i += 2 }
        }

        fun gain(b: ByteArray, v: Float) {
            if (v >= .999f) return
            // Ucho słyszy głośność nieliniowo.
            val k = v * v; var i = 0
            while (i + 1 < b.size) { val s = ((b[i].toInt() and 255) or (b[i + 1].toInt() shl 8)) * k; val n = s.toInt(); b[i] = n.toByte(); b[i + 1] = (n shr 8).toByte(); i += 2 }
        }
    }
}
