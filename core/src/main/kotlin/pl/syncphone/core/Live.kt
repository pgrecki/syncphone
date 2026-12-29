package pl.syncphone.core

import kotlinx.serialization.Serializable
import java.util.concurrent.ConcurrentHashMap

/** Strumienie „na żywo”; każdy ma stałe źródło, bo zawsze łączymy telefon z komputerem. */
@Serializable
enum class Feed(val fromPhone: Boolean) { SCREEN(true), PHONE_SOUND(true), COMPUTER_SOUND(false), CAMERA(true), MIC(true), CONTROL(false),
    /** Ekran komputera na telefonie, razem ze sterowaniem. Pełna klatka zaczyna się od czterech bajtów z rozmiarem obrazu. */
    DESKTOP(false);
    /** Do rozmów wideo: laptop widzi to jako kamerę i mikrofon. */
    val call get() = this == CAMERA || this == MIC
    /** Obraz, a nie dźwięk: zaczyna się od pełnej klatki i wolno go przeskakiwać. */
    val picture get() = this == SCREEN || this == CAMERA || this == DESKTOP
}

@Serializable
enum class Phase { OFF, ASKING, ON }

/** Dlaczego strumień się skończył. */
@Serializable
enum class Why { ENDED, LOCKED, DENIED, LOST, SILENT, UNSUPPORTED, FAILED }

data class FeedState(val phase: Phase = Phase.OFF, val why: Why? = null, val since: Long = 0, /** Źródło odebrało prośbę. */ val heard: Boolean = false)

/** Ustawienia kamery telefonu; obowiązuje to, co powie telefon. */
@Serializable
data class Cam(
    /** 0 tylna, 1 szeroka, 2 przednia. */
    val lens: Int = 0,
    val lenses: List<Int> = listOf(0),
    val hd: Boolean = true,
    val mirror: Boolean = false,
    val light: Boolean = false,
    val hasLight: Boolean = false,
)

/** Co słychać na laptopie, którym steruje telefon. */
@Serializable
data class Desk(
    val title: String = "",
    val artist: String = "",
    /** Pusty, gdy nic nie gra. */
    val app: String = "",
    val playing: Boolean = false,
    val volume: Float? = null,
    val output: String = "",
    /** Zablokowanego laptopa nie da się odblokować z telefonu. */
    val locked: Boolean = false,
    /** Czy pulpit pozwala ruszać myszą i pisać. */
    val hands: Boolean = true,
    /** Ile ekranów komputera można oglądać i który teraz widać. */
    val screens: Int = 1,
    val screen: Int = 0,
)

data class LiveState(
    val feeds: Map<Feed, FeedState> = emptyMap(),
    /** Sieć zniknęła na chwilę; zgoda w telefonie nadal trwa. */
    val lost: Boolean = false,
    /** Telefon pozwala sterować sobą z komputera. */
    val control: Boolean = false,
    /** Czy telefon w ogóle ma włączoną usługę sterowania. */
    val canControl: Boolean = false,
    /** False w wydaniu aplikacji, które nie zawiera tej usługi. */
    val hasControl: Boolean = true,
    val cam: Cam? = null,
    val desk: Desk? = null,
    /** Okładka utworu jako JPEG w base64. */
    val art: String? = null,
) {
    fun of(f: Feed) = feeds[f] ?: FeedState()
    fun on(f: Feed) = of(f).phase == Phase.ON
    val busy get() = feeds.values.any { it.phase != Phase.OFF }
}

@Serializable
data class LiveMsg(
    val t: String,
    val f: Feed? = null,
    val on: Boolean = false,
    val st: Phase? = null,
    val why: Why? = null,
    /** Położenie na ekranie od 0 do 1. */
    val x: Float = 0f,
    val y: Float = 0f,
    val k: Int = 0,
    val s: String? = null,
)

/** Strona systemowa: nagrywa, odtwarza i steruje. Wywołania przychodzą z różnych wątków. */
interface LiveSide {
    /** To urządzenie jest źródłem: poproś o zgodę i zacznij, a wynik zgłoś przez [Live.report]. */
    fun start(l: Live, f: Feed)
    fun stop(l: Live, f: Feed)
    /** To urządzenie odbiera: strumień ruszył albo się skończył. */
    fun changed(l: Live, f: Feed, on: Boolean)
    fun frame(l: Live, f: Feed, flags: Int, time: Long, data: ByteArray)
    fun message(l: Live, m: LiveMsg) {}
    /** Odbiorca nie ma od czego zacząć i potrzebuje pełnej klatki. */
    fun needKey(l: Live, f: Feed) {}
    /** Sieć nie nadąża. */
    fun congested(l: Live, f: Feed) {}
}

/** Obraz i dźwięk na żywo z jednym urządzeniem. Przeżywa krótkie zerwanie sieci. */
class Live internal constructor(private val hub: LiveHub, val pid: String) {
    val name get() = hub.nameOf(pid)
    val state get() = hub.stateOf(pid)
    private var conn: Conn? = null
    private var opener = false
    private var opening = false
    private var lostAt = 0L
    private val lock = Object()

    private class Out(val kind: Int, val flags: Int, val time: Long, val data: ByteArray, val at: Long = System.nanoTime())
    private val control = ArrayDeque<Out>()
    private val sound = ArrayDeque<Out>()
    private val video = ArrayDeque<Out>()
    private val awaitKey = HashSet<Int>()
    private var closed = false

    val connected get() = synchronized(lock) { conn != null }

    fun send(m: LiveMsg) = synchronized(lock) {
        if (control.size > 500) control.removeFirst()
        control += Out(0, 0, 0, json.encodeToString(LiveMsg.serializer(), m).toByteArray()); lock.notifyAll()
    }

    /** Klatka od źródła. Gdy sieć nie nadąża, wolimy przeskoczyć do bieżącego obrazu niż się spóźniać. */
    fun send(f: Feed, flags: Int, time: Long, data: ByteArray) {
        var slow = false; var key = false
        synchronized(lock) {
            if (conn == null) { awaitKey += f.ordinal + 1; return }
            val o = Out(f.ordinal + 1, flags, time, data)
            if (f.picture) {
                if (flags and (KEY or CONFIG) != 0) awaitKey -= o.kind
                else if (o.kind in awaitKey) return
                else if (video.isNotEmpty() && o.at - video.first().at > 400_000_000L) {
                    video.removeAll { it.kind == o.kind && it.flags and CONFIG == 0 }; awaitKey += o.kind; slow = true; key = true
                }
                if (!slow) video += o
            } else { if (sound.size > 60) sound.removeFirst(); sound += o }
            lock.notifyAll()
        }
        if (slow) hub.side?.congested(this, f)
        if (key) hub.side?.needKey(this, f)
    }

    /** Źródło mówi, jak jest naprawdę. */
    fun report(f: Feed, phase: Phase, why: Why? = null) {
        if (!hub.mine(f)) return
        hub.set(pid, f, phase, why); send(LiveMsg("state", f, st = phase, why = why))
    }

    fun reportControl(can: Boolean, on: Boolean, has: Boolean = true) { hub.edit(pid) { it.copy(canControl = can, control = on, hasControl = has) }; send(LiveMsg("control", on = on, k = if (!has) 2 else if (can) 1 else 0)) }

    fun reportCam(c: Cam) { hub.edit(pid) { it.copy(cam = c) }; send(LiveMsg("cam", s = json.encodeToString(Cam.serializer(), c))) }
    fun reportDesk(d: Desk) = send(LiveMsg("desk", s = json.encodeToString(Desk.serializer(), d)))
    fun reportArt(jpeg: String?) = send(LiveMsg("art", s = jpeg))
    /** Komputer prosi telefon o inne ustawienia. */
    fun setCam(c: Cam) = send(LiveMsg("setcam", s = json.encodeToString(Cam.serializer(), c)))

    internal fun ensure() {
        synchronized(lock) { if (conn != null || opening || closed) return; opening = true }
        hub.go {
            val end = System.currentTimeMillis() + GIVE_UP
            var why = Why.LOST
            try {
                while (!closed && state.busy) {
                    try {
                        val c = hub.open(pid)
                        c.timeout = 10_000
                        try { c.ask(Msg("live")) } catch (e: Refused) {
                            c.close()
                            if (e.code == "bad" || e.code == "denied") { why = Why.UNSUPPORTED; break }
                            // Druga strona właśnie dzwoni do nas.
                            if (e.code == "busy") { Thread.sleep(400); if (connected) return@go; continue }
                            throw e
                        }
                        synchronized(lock) { opening = false }
                        if (attach(c, true)) read(c) else c.close()
                        return@go
                    } catch (e: Exception) { hub.log("na żywo: $e") }
                    if (System.currentTimeMillis() > end) break
                    synchronized(lock) { if (conn == null) lock.wait(1000) }
                    if (connected) return@go
                }
            } finally { synchronized(lock) { opening = false } }
            if (!connected && state.busy) endAll(why)
        }
    }

    /** Zwraca "busy", gdy to nasze połączenie ma pierwszeństwo. */
    internal fun accept(c: Conn, myId: String): Boolean {
        synchronized(lock) { if ((conn != null && opener || opening) && myId < pid && state.busy) return false }
        c.send(Msg("ok")); return attach(c, false)
    }

    private fun attach(c: Conn, mineOpen: Boolean): Boolean {
        synchronized(lock) {
            if (closed) return false
            conn?.close(); conn = c; opener = mineOpen; lostAt = 0
            sound.clear(); video.clear()
            // Po ponownym połączeniu obraz zaczyna się od pełnej klatki.
            for (f in Feed.entries) if (f.picture) awaitKey += f.ordinal + 1
            lock.notifyAll()
        }
        hub.edit(pid) { it.copy(lost = false) }
        val s = state
        // Każda strona mówi, co wie: źródło podaje stan, odbiorca ponawia prośby.
        for (f in Feed.entries) { val v = s.of(f)
            if (hub.mine(f)) { send(LiveMsg("state", f, st = v.phase, why = v.why)); if (v.phase == Phase.ON) hub.side?.needKey(this, f) }
            else if (v.phase == Phase.ASKING) send(LiveMsg("want", f, on = true)) }
        if (hub.mine(Feed.CAMERA) && s.of(Feed.CAMERA).phase == Phase.ON) s.cam?.let(::reportCam)
        hub.go { write(c) }
        c.timeout = 12_000
        return true
    }

    private fun write(c: Conn) {
        try {
            while (true) {
                val o = synchronized(lock) {
                    if (conn !== c) return
                    if (control.isEmpty() && sound.isEmpty() && video.isEmpty()) lock.wait(3000)
                    if (conn !== c) return
                    control.removeFirstOrNull() ?: sound.removeFirstOrNull() ?: video.removeFirstOrNull()
                } ?: Out(0, 0, 0, ByteArray(0))
                c.frame(o.kind, o.flags, o.time, o.data)
                if (synchronized(lock) { control.isEmpty() && sound.isEmpty() && video.isEmpty() }) c.flush()
            }
        } catch (_: Exception) { c.close() }
    }

    /** Czyta, dopóki połączenie żyje; wraca po zerwaniu. */
    internal fun read(c: Conn) {
        val side = hub.side
        try {
            while (synchronized(lock) { conn === c }) {
                val x = c.nextFrame()
                if (x.kind == 0) { if (x.data.isNotEmpty()) (try { json.decodeFromString(LiveMsg.serializer(), String(x.data)) } catch (_: IllegalArgumentException) { null })?.let(::take) }
                else { val f = Feed.entries.getOrNull(x.kind - 1); if (f != null && !hub.mine(f) && state.on(f)) side?.frame(this, f, x.flags, x.time, x.data) }
            }
        } catch (e: Exception) { hub.log("na żywo przerwane: $e") }
        finally {
            c.close()
            val again = synchronized(lock) { if (conn === c) { conn = null; lostAt = System.currentTimeMillis(); lock.notifyAll(); true } else false }
            if (again && !closed) {
                if (!state.busy) hub.drop(this)
                else { hub.edit(pid) { it.copy(lost = true) }; if (opener) ensure() }
            }
        }
    }

    private fun take(m: LiveMsg) {
        val f = m.f
        when (m.t) {
            "want" -> if (f != null && hub.mine(f)) {
                if (m.on) { if (state.of(f).phase == Phase.OFF) { hub.exclusive(this, f); report(f, Phase.ASKING); hub.side?.start(this, f) } else report(f, state.of(f).phase) }
                else if (state.of(f).phase != Phase.OFF) { hub.side?.stop(this, f); report(f, Phase.OFF, Why.ENDED) }
            }
            "state" -> if (f != null && !hub.mine(f)) {
                val was = state.of(f); val now = m.st ?: Phase.OFF
                // Odpowiedź na naszą rezygnację nie może zatrzeć jej powodu.
                if (was.phase == Phase.OFF && now == Phase.OFF && was.why != null && m.why == Why.ENDED) return
                // Źródło przedstawia się po połączeniu: jeszcze nie zna naszej prośby albo zaczęło od nowa i nic nie pamięta.
                if (now == Phase.OFF && m.why == null && was.phase != Phase.ON) return
                hub.set(pid, f, now, if (now == Phase.OFF && m.why == null) Why.LOST else m.why, true)
                if ((was.phase == Phase.ON) != (now == Phase.ON)) hub.side?.changed(this, f, now == Phase.ON)
            }
            "key" -> if (f != null) hub.side?.needKey(this, f)
            "control" -> { hub.edit(pid) { it.copy(control = m.on, canControl = m.k == 1, hasControl = m.k != 2) } }
            "cam" -> cam(m)?.let { c -> hub.edit(pid) { it.copy(cam = c) } }
            "desk" -> try { m.s?.let { json.decodeFromString(Desk.serializer(), it) }?.let { d -> hub.edit(pid) { it.copy(desk = d) } } } catch (_: IllegalArgumentException) {}
            "art" -> hub.edit(pid) { it.copy(art = m.s) }
            else -> hub.side?.message(this, m)
        }
    }

    internal fun tick(now: Long) {
        val s = state
        if (!s.busy) { val c = synchronized(lock) { idle++; if (idle > 5) conn else null }; if (c != null || idle > 5) { hub.drop(this) }; return }
        idle = 0
        for ((f, v) in s.feeds) if (v.phase == Phase.ASKING && now - v.since > if (hub.mine(f)) ASK else ASK + 5_000) {
            if (hub.mine(f)) { hub.side?.stop(this, f); report(f, Phase.OFF, Why.SILENT) } else { send(LiveMsg("want", f, on = false)); hub.set(pid, f, Phase.OFF, Why.SILENT) }
        }
        // Starsza wersja nie zna tej prośby i milczy, zamiast odmówić.
        s.of(Feed.DESKTOP).let { v -> if (v.phase == Phase.ASKING && !hub.mine(Feed.DESKTOP) && !v.heard && connected && now - v.since > DEAF) hub.set(pid, Feed.DESKTOP, Phase.OFF, Why.UNSUPPORTED) }
        val gone = synchronized(lock) { conn == null && !opening && lostAt > 0 && now - lostAt > GIVE_UP }
        if (gone) endAll(Why.LOST)
    }
    private var idle = 0

    internal fun endAll(why: Why) {
        for ((f, v) in state.feeds) if (v.phase != Phase.OFF) {
            hub.set(pid, f, Phase.OFF, why)
            if (hub.mine(f)) hub.side?.stop(this, f) else if (v.phase == Phase.ON) hub.side?.changed(this, f, false)
        }
        hub.drop(this)
    }

    internal fun close() { synchronized(lock) { closed = true; conn?.close(); conn = null; lock.notifyAll() } }

    companion object {
        const val KEY = 1
        const val CONFIG = 2
        /** Obrót klatki z kamery w ćwiartkach zajmuje dwa bity, odbicie jeden. */
        const val TURN = 2
        const val MIRROR = 16
        fun cam(m: LiveMsg): Cam? = try { m.s?.let { json.decodeFromString(Cam.serializer(), it) } } catch (_: IllegalArgumentException) { null }
        internal const val GIVE_UP = 20_000L
        /** Po takim czasie bez żadnej odpowiedzi druga strona nie zna prośby. */
        internal const val DEAF = 8_000L
        /** Ile czekamy na zgodę w telefonie. */
        internal const val ASK = 120_000L
    }
}

/** Wszystkie rozmowy na żywo tego urządzenia. */
class LiveHub internal constructor(
    private val env: Env,
    private val runner: (() -> Unit) -> Unit,
    internal val open: (String) -> Conn,
    internal val nameOf: (String) -> String,
    internal val stateOf: (String) -> LiveState,
    internal val edit: (String, (LiveState) -> LiveState) -> Unit,
) {
    private val all = ConcurrentHashMap<String, Live>()
    internal fun go(f: () -> Unit) = runner(f)
    internal val side get() = env.live
    internal fun log(t: String) = env.log(t)
    internal fun mine(f: Feed) = f.fromPhone == (env.kind == Kind.PHONE)

    internal fun set(pid: String, f: Feed, phase: Phase, why: Why?, heard: Boolean = false) = edit(pid) { s ->
        val old = s.of(f)
        s.copy(feeds = s.feeds + (f to FeedState(phase, why, if (old.phase == phase) old.since else System.currentTimeMillis(), heard)))
    }

    fun find(pid: String): Live? = all[pid]
    private fun live(pid: String) = all.computeIfAbsent(pid) { Live(this, pid) }

    fun want(pid: String, f: Feed, on: Boolean) {
        val now = stateOf(pid).of(f).phase
        if (on) {
            if (now != Phase.OFF) return
            val l = live(pid)
            exclusive(l, f)
            set(pid, f, Phase.ASKING, null)
            if (mine(f)) side?.start(l, f) ?: l.report(f, Phase.OFF, Why.UNSUPPORTED) else if (l.connected) l.send(LiveMsg("want", f, on = true))
            l.ensure()
        } else {
            val l = all[pid]
            set(pid, f, Phase.OFF, null)
            if (now == Phase.OFF || l == null) return
            if (mine(f)) { side?.stop(l, f); l.report(f, Phase.OFF, Why.ENDED) }
            else { l.send(LiveMsg("want", f, on = false)); if (now == Phase.ON) side?.changed(l, f, false) }
        }
    }

    /** Dźwięk w obie strony naraz wracałby jak echo, więc włączenie jednego wyłącza drugi. */
    internal fun exclusive(l: Live, f: Feed) {
        val other = when (f) { Feed.PHONE_SOUND -> Feed.COMPUTER_SOUND; Feed.COMPUTER_SOUND -> Feed.PHONE_SOUND; else -> return }
        if (stateOf(l.pid).of(other).phase != Phase.OFF) want(l.pid, other, false)
    }

    /** Obsługuje połączenie od drugiej strony aż do jego końca. */
    internal fun serve(c: Conn, myId: String) {
        if (side == null) throw Refused("bad")
        val l = live(c.peerId)
        if (!l.accept(c, myId)) throw Refused("busy")
        l.read(c)
    }

    internal fun tick() { val now = System.currentTimeMillis(); all.values.forEach { it.tick(now) } }
    internal fun drop(l: Live) { if (all.remove(l.pid, l)) { l.close(); edit(l.pid) { it.copy(lost = false) } } }
    internal fun forget(pid: String) { all[pid]?.endAll(Why.ENDED) }
    internal fun closeAll() { all.values.forEach { it.endAll(Why.ENDED) } }
}

/** Jedna klatka na drucie. */
class LiveFrame(val kind: Int, val flags: Int, val time: Long, val data: ByteArray)
