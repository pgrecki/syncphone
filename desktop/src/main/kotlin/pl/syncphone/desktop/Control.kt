package pl.syncphone.desktop

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.NativeLong
import com.sun.jna.Pointer
import com.sun.jna.ptr.IntByReference
import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.types.UInt32
import org.freedesktop.dbus.types.Variant
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Rect
import org.jetbrains.skia.Surface
import pl.syncphone.core.*
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.io.File
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/** Mysz i klawiatura na tym pulpicie. Klawisze podajemy jako keysym z X11, znane też portalowi. */
interface Hands {
    fun move(x: Float, y: Float)
    /** Ustawia kursor w miejscu [x], [y] od 0 do 1 na oglądanym ekranie. */
    fun at(x: Float, y: Float)
    /** 1 lewy, 2 środkowy, 3 prawy. */
    fun button(b: Int, down: Boolean)
    /** W pikselach strony; dodatnie y przewija w dół. */
    fun scroll(x: Float, y: Float)
    fun key(sym: Int, down: Boolean)
    /** Zwraca false, gdy tego znaku nie ma na klawiaturze pulpitu. */
    fun char(cp: Int): Boolean
    fun close()
}

internal fun Hands.tap(sym: Int) { key(sym, true); key(sym, false) }

internal object Sym {
    const val BACK = 0xff08; const val TAB = 0xff09; const val ENTER = 0xff0d; const val ESC = 0xff1b
    const val LEFT = 0xff51; const val UP = 0xff52; const val RIGHT = 0xff53; const val DOWN = 0xff54
    const val SHIFT = 0xffe1; const val CTRL = 0xffe3; const val ALT = 0xffe9; const val SUPER = 0xffeb
    /** Tylko te klawisze telefon może nacisnąć wprost; reszta to zwykły tekst. */
    val ALLOWED = setOf(BACK, TAB, ENTER, ESC, LEFT, UP, RIGHT, DOWN, 0xffff)
    /** Układy klawiatury używają tu starszych numerów niż Unicode. */
    val POLISH = mapOf('ą' to 0x1b1, 'ć' to 0x1e6, 'ę' to 0x1ea, 'ł' to 0x1b3, 'ń' to 0x1f1, 'ó' to 0xf3, 'ś' to 0x1b6, 'ź' to 0x1bc, 'ż' to 0x1bf)
}

/** Wayland: pulpit sam pyta o zgodę, a potem ją pamięta dzięki [token]. */
class PortalHands private constructor(private val desktop: Desktop, private val portal: PortalRemote?, private val session: DBusPath, val shown: List<Shown>) : Hands {
    private val none = emptyMap<String, Variant<*>>()
    private val polish = polishLayout()
    /** Pulpit może pozwolić tylko patrzeć. */
    val able get() = portal != null
    @Volatile var screen = 0
    override fun at(x: Float, y: Float) { shown.getOrNull(screen)?.let { portal?.NotifyPointerMotionAbsolute(session, none, UInt32(it.node.toLong()), x * (it.area.width - 1.0), y * (it.area.height - 1.0)) } }
    override fun move(x: Float, y: Float) { portal?.NotifyPointerMotion(session, none, x.toDouble(), y.toDouble()) }
    override fun button(b: Int, down: Boolean) { portal?.NotifyPointerButton(session, none, when (b) { 3 -> 0x111; 2 -> 0x112; else -> 0x110 }, UInt32(if (down) 1 else 0)) }
    override fun scroll(x: Float, y: Float) { portal?.NotifyPointerAxis(session, none, x.toDouble(), y.toDouble()) }
    override fun key(sym: Int, down: Boolean) { portal?.NotifyKeyboardKeysym(session, none, sym, UInt32(if (down) 1 else 0)) }
    override fun char(cp: Int): Boolean = press(cp).also { Thread.sleep(PACE) }
    private fun press(cp: Int): Boolean {
        if (cp in 0x20..0x7e) { tap(cp); return true }
        val c = cp.toChar(); val low = Sym.POLISH[c.lowercaseChar()] ?: return false
        if (cp > 0xffff || !polish) return false
        // Pulpit sam wciska prawy Alt; z Shiftem trzeba mu pomóc.
        if (c.isUpperCase()) { key(Sym.SHIFT, true); try { tap(low) } finally { key(Sym.SHIFT, false) } } else tap(low)
        return true
    }
    override fun close() = desktop.closeSession(session)

    companion object {
        class Denied : Exception()
        /** Bez tej przerwy GNOME potrafi zamienić kolejność liter z Altem i bez niego. */
        private val PACE = java.lang.Long.getLong("syncphone.pace", 12)
        /** Null, gdy ten pulpit nie udostępnia sterowania. Z [look] prosi od razu także o obraz ekranu. */
        fun open(desktop: Desktop, token: String?, look: Boolean, keep: (String) -> Unit): PortalHands? {
            val p = desktop.remote() ?: return if (look) watch(desktop, token, keep) else null
            val cast = if (look) desktop.screen() ?: return null else null
            val made = desktop.request { o -> o["session_handle_token"] = Variant("sp" + System.nanoTime()); p.CreateSession(o) } ?: return null
            if (made.first != 0) return null
            val session = DBusPath(made.second["session_handle"].toString())
            var shown = emptyList<Shown>(); var mouse = true
            fun ask(t: String?): Int {
                val chosen = desktop.request { o -> o["types"] = Variant(UInt32(3)); o["persist_mode"] = Variant(UInt32(2)); if (t != null) o["restore_token"] = Variant(t); p.SelectDevices(session, o) } ?: return 2
                if (chosen.first != 0) return chosen.first
                if (cast != null) { val s = desktop.request { o -> sources(o); cast.SelectSources(session, o) } ?: return 2; if (s.first != 0) return s.first }
                val r = desktop.request(120) { o -> p.Start(session, "", o) } ?: return 2
                shown = streams(r.second["streams"]); mouse = ((r.second["devices"] as? Number)?.toInt() ?: 3) and 2 != 0
                // Zgody na samo patrzenie nie zapamiętujemy, żeby następnym razem dało się włączyć także sterowanie.
                if (mouse) r.second["restore_token"]?.let { keep(it.toString()) }
                // Użytkownik mógł zezwolić tylko na część; bez myszy nie ma czym sterować, ale obraz przyda się i tak.
                return if (r.first == 0 && if (look) shown.isEmpty() else !mouse) 1 else r.first
            }
            return when (try { ask(token) } catch (e: Exception) { desktop.closeSession(session); throw e }) {
                // Pulpit tworzy klawiaturę przy pierwszym klawiszu i gubi go, więc niech to będzie sam Shift.
                0 -> PortalHands(desktop, p.takeIf { mouse }, session, shown).also { it.tap(Sym.SHIFT) }
                1 -> { desktop.closeSession(session); throw Denied() }
                else -> { desktop.closeSession(session); null }
            }
        }

        /** Monitory, z kursorem narysowanym na obrazie. */
        private fun sources(o: HashMap<String, Variant<*>>) { o["types"] = Variant(UInt32(1)); o["multiple"] = Variant(true); o["cursor_mode"] = Variant(UInt32(2)) }
        /** Portal podaje listę par: numer strumienia i jego opis z położeniem na pulpicie. */
        private fun streams(v: Any?): List<Shown> = items(v).mapNotNull { s ->
            val l = items(s); val node = (l.getOrNull(0) as? Number)?.toInt() ?: return@mapNotNull null; val about = l.getOrNull(1) as? Map<*, *>
            fun pair(k: String) = items((about?.get(k) as? Variant<*>)?.value).mapNotNull { (it as? Number)?.toInt() }.takeIf { it.size == 2 }
            val at = pair("position"); val size = pair("size")
            Shown(node, java.awt.Rectangle(at?.get(0) ?: 0, at?.get(1) ?: 0, size?.get(0) ?: 0, size?.get(1) ?: 0))
        }.sortedWith(compareBy({ it.area.x }, { it.area.y }))
        private fun items(v: Any?): List<Any?> = when (v) { is Array<*> -> v.toList(); is List<*> -> v; is org.freedesktop.dbus.Struct -> v.parameters.toList(); else -> emptyList() }

        /** Pulpit, który pozwala oglądać ekran, ale nie sterować. */
        private fun watch(desktop: Desktop, token: String?, keep: (String) -> Unit): PortalHands? {
            val p = desktop.screen() ?: return null
            val made = desktop.request { o -> o["session_handle_token"] = Variant("sp" + System.nanoTime()); p.CreateSession(o) }?.takeIf { it.first == 0 } ?: return null
            val session = DBusPath(made.second["session_handle"].toString())
            val chosen = desktop.request { o -> sources(o); o["persist_mode"] = Variant(UInt32(2)); if (token != null) o["restore_token"] = Variant(token); p.SelectSources(session, o) }
            val r = if (chosen?.first == 0) desktop.request(120) { o -> p.Start(session, "", o) } else null
            val shown = streams(r?.second?.get("streams"))
            if (r?.first == 0 && shown.isNotEmpty()) { r.second["restore_token"]?.let { keep(it.toString()) }; return PortalHands(desktop, null, session, shown) }
            desktop.closeSession(session); if (r?.first == 1) throw Denied(); return null
        }

        private fun out(vararg c: String) = try { ProcessBuilder(*c).redirectErrorStream(true).start().inputStream.readBytes().decodeToString() } catch (_: Exception) { "" }
        /** Czy na bieżącym układzie klawiatury są polskie litery. */
        private fun polishLayout(): Boolean {
            val recent = out("gsettings", "get", "org.gnome.desktop.input-sources", "mru-sources").takeIf { "'" in it } ?: out("gsettings", "get", "org.gnome.desktop.input-sources", "sources")
            Regex("'xkb', *'([^']+)'").find(recent)?.let { return it.groupValues[1].startsWith("pl") }
            val kde = try { File(System.getenv("XDG_CONFIG_HOME") ?: (System.getProperty("user.home") + "/.config"), "kxkbrc").readText() } catch (_: Exception) { "" }
            return kde.lines().find { it.startsWith("LayoutList=") }?.substringAfter('=')?.startsWith("pl") == true
        }
    }
}

/** X11: zdarzenia wprost przez rozszerzenie XTest. */
class XHands private constructor(private val x: Xlib, private val t: Xtst, private val d: Pointer, private val scale: () -> Float) : Hands {
    @Suppress("FunctionName") interface Xlib : Library {
        fun XOpenDisplay(name: String?): Pointer?
        fun XCloseDisplay(d: Pointer): Int
        fun XSync(d: Pointer, discard: Int): Int
        fun XDisplayKeycodes(d: Pointer, min: IntByReference, max: IntByReference): Int
        fun XGetKeyboardMapping(d: Pointer, first: Byte, count: Int, per: IntByReference): Pointer?
        fun XChangeKeyboardMapping(d: Pointer, first: Int, per: Int, syms: Pointer, count: Int): Int
        fun XkbGetState(d: Pointer, device: Int, state: Pointer): Int
        fun XFree(p: Pointer): Int
    }
    @Suppress("FunctionName") interface Xtst : Library {
        fun XTestFakeRelativeMotionEvent(d: Pointer, x: Int, y: Int, delay: NativeLong): Int
        fun XTestFakeMotionEvent(d: Pointer, screen: Int, x: Int, y: Int, delay: NativeLong): Int
        fun XTestFakeButtonEvent(d: Pointer, b: Int, down: Int, delay: NativeLong): Int
        fun XTestFakeKeyEvent(d: Pointer, code: Int, down: Int, delay: NativeLong): Int
    }
    private val now = NativeLong(0)
    private var restX = 0f; private var restY = 0f; private var wheelX = 0f; private var wheelY = 0f
    /** Wolne klawisze, którym na chwilę nadajemy znaki spoza układu. */
    private val lent = LinkedHashMap<Int, Int>()


    private fun map(): Map<Int, IntArray> {
        val lo = IntByReference(); val hi = IntByReference(); x.XDisplayKeycodes(d, lo, hi)
        val n = hi.value - lo.value + 1; val per = IntByReference(); val p = x.XGetKeyboardMapping(d, lo.value.toByte(), n, per) ?: return emptyMap()
        return try { (0 until n).associate { i -> lo.value + i to IntArray(per.value) { p.getLong((i * per.value + it) * 8L).toInt() } } } finally { x.XFree(p) }
    }
    override fun move(x: Float, y: Float) {
        restX += x * scale(); restY += y * scale(); val a = restX.toInt(); val b = restY.toInt(); restX -= a; restY -= b
        if (a != 0 || b != 0) { t.XTestFakeRelativeMotionEvent(d, a, b, now); this.x.XSync(d, 0) }
    }
    @Volatile var area: java.awt.Rectangle? = null
    override fun at(x: Float, y: Float) { area?.let { t.XTestFakeMotionEvent(d, -1, it.x + (x * (it.width - 1)).toInt(), it.y + (y * (it.height - 1)).toInt(), now); this.x.XSync(d, 0) } }
    override fun button(b: Int, down: Boolean) { t.XTestFakeButtonEvent(d, b, if (down) 1 else 0, now); x.XSync(d, 0) }
    override fun scroll(x: Float, y: Float) {
        wheelX += x; wheelY += y
        fun turn(v: Float, less: Int, more: Int): Float { val n = (v / NOTCH).toInt(); repeat(minOf(abs(n), 20)) { button(if (n < 0) less else more, true); button(if (n < 0) less else more, false) }; return v - n * NOTCH }
        wheelY = turn(wheelY, 4, 5); wheelX = turn(wheelX, 6, 7)
    }
    private fun code(c: Int, down: Boolean) { t.XTestFakeKeyEvent(d, c, if (down) 1 else 0, now); x.XSync(d, 0) }
    override fun key(sym: Int, down: Boolean) { (map().entries.find { it.value.firstOrNull() == sym }?.key ?: lend(sym))?.let { code(it, down) } }

    override fun char(cp: Int): Boolean {
        val state = com.sun.jna.Memory(64); x.XkbGetState(d, 0x100, state); val group = state.getByte(0).toInt(); val caps = state.getByte(9).toInt() and 2 != 0
        if (group < 2) for ((code, syms) in map()) for (level in 0..1) if (syms.getOrNull(group * 2 + level) == cp) {
            val shift = (level == 1) != (caps && Character.isLetter(cp))
            val s = if (shift) map().entries.find { it.value.firstOrNull() == Sym.SHIFT }?.key else null
            if (s != null) code(s, true); code(code, true); code(code, false); if (s != null) code(s, false)
            return true
        }
        val c = lend(if (cp in 0xa0..0xff) cp else 0x1000000 or cp) ?: return false
        code(c, true); code(c, false); return true
    }

    /** Klawisz ze znakiem, którego nie ma w układzie. Zostaje na dłużej, bo programy z opóźnieniem zauważają zmianę. */
    private fun lend(sym: Int): Int? {
        val map = map()
        // Zmiana układu klawiatury w systemie kasuje nasze przypisania.
        lent.entries.removeIf { (s, c) -> map[c]?.firstOrNull() != s }
        lent.remove(sym)?.let { lent[sym] = it; return it }
        val c = map.entries.find { (code, syms) -> syms.all { it == 0 } && code !in lent.values }?.key.takeIf { lent.size < 12 } ?: lent.entries.firstOrNull()?.let { lent.remove(it.key); it.value } ?: return null
        assign(c, sym); lent[sym] = c; Thread.sleep(40); return c
    }
    private fun assign(c: Int, sym: Int) { val m = com.sun.jna.Memory(16); m.setLong(0, sym.toLong()); m.setLong(8, sym.toLong()); x.XChangeKeyboardMapping(d, c, 2, m, 1); x.XSync(d, 0) }
    override fun close() { if (lent.isNotEmpty()) Thread.sleep(200); lent.values.forEach { assign(it, 0) }; x.XCloseDisplay(d) }

    companion object {
        private const val NOTCH = 40f
        /** Monitory w pikselach pulpitu. */
        fun screens(): List<Shown> = java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.map { it.defaultConfiguration }.map { c ->
            val k = c.defaultTransform.scaleX; val b = c.bounds; Shown(0, java.awt.Rectangle((b.x * k).toInt(), (b.y * k).toInt(), (b.width * k).toInt(), (b.height * k).toInt()))
        }.distinctBy { it.area }.sortedWith(compareBy({ it.area.x }, { it.area.y }))
        fun open(scale: () -> Float): XHands? = try {
            val x = Native.load("libX11.so.6", Xlib::class.java); val t = Native.load("libXtst.so.6", Xtst::class.java)
            x.XOpenDisplay(null)?.let { XHands(x, t, it, scale) }
        } catch (_: Throwable) { null }
    }
}

/** Sterowanie tym laptopem z jednego telefonu: ręce, muzyka i głośność, a przy [Feed.DESKTOP] także obraz ekranu. */
class Control(private val desktop: Desktop, private val live: Live, private val feed: Feed, private val scale: () -> Float, private val token: () -> String?, private val keep: (String) -> Unit, private val log: (String) -> Unit) {
    private val queue = LinkedBlockingDeque<LiveMsg>(2000)
    @Volatile private var closed = false
    private var hands: Hands? = null
    private val look = feed == Feed.DESKTOP
    private var shown = emptyList<Shown>()
    @Volatile private var screen = 0
    @Volatile private var picture: ScreenOut? = null
    @Volatile private var able = true
    private val pressed = LinkedHashSet<Int>()
    private val music = Music(desktop)
    private var retry = 0L
    private var lockAt = 0L; private var locked = false; @Volatile private var lockedAt = 0L
    private val wayland = System.getenv("WAYLAND_DISPLAY") != null || System.getenv("XDG_SESSION_TYPE") == "wayland"

    init {
        Thread(::run, "syncphone-sterowanie").apply { isDaemon = true; start() }
    }
    fun add(m: LiveMsg) { queue.offer(m) }
    fun close() { closed = true; queue.offerFirst(LiveMsg("koniec")) }

    private fun open(): Hands? {
        val h = if (wayland) PortalHands.open(desktop, token(), look, keep) else XHands.open(scale)
        if (!look || h == null) return h
        shown = if (h is PortalHands) h.shown else XHands.screens()
        able = (h as? PortalHands)?.able != false
        try { show(h, screen.coerceIn(shown.indices)) } catch (e: Throwable) { h.close(); throw e }
        // Wygaszony, ale niezablokowany ekran budzi się od ruchu.
        h.move(1f, 0f); h.move(-1f, 0f)
        return h
    }

    /** Pokazuje wybrany monitor; kliknięcia trafiają na ten sam. */
    private fun show(h: Hands, n: Int) {
        picture?.close(); picture = null; screen = n
        if (h is PortalHands) h.screen = n else if (h is XHands) h.area = shown[n].area
        picture = ScreenOut(shown[n], wayland, { live.connected }, { key, time, data -> if (!closed) live.send(feed, if (key) Live.KEY else 0, time, data) }, log) { queue.offer(LiveMsg("zniknął")) }
    }
    fun needKey() { picture?.needKey() }
    fun congested() { picture?.slower() }

    /** Obraz zamknął pulpit: po blokadzie wrócimy sami, a w innym razie ktoś zakończył pokazywanie na laptopie. */
    private fun lost() {
        picture?.close(); picture = null
        try { hands?.close() } catch (_: Exception) {}; hands = null; pressed.clear()
        if (!locked(0) && System.currentTimeMillis() - lockedAt > 10_000) { live.report(feed, Phase.OFF, Why.ENDED); closed = true }
    }

    private fun locked(age: Long = 400): Boolean { if (System.currentTimeMillis() - lockAt > age) { locked = desktop.locked() == true; lockAt = System.currentTimeMillis(); if (locked) lockedAt = lockAt }; return locked }

    private fun run() {
        // Przy zablokowanym ekranie pulpit nie ma gdzie zapytać o zgodę.
        if (!look || !locked(0)) try { hands = open() } catch (_: PortalHands.Companion.Denied) { if (!closed) live.report(feed, Phase.OFF, Why.DENIED); return } catch (e: Throwable) { log("sterowanie: $e") }
        if (closed) { picture?.close(); hands?.close(); return }
        if (look && hands == null && !locked(0)) { live.report(feed, Phase.OFF, Why.FAILED); return }
        if (look) desktop.awake(live.pid, true)
        live.report(feed, Phase.ON)
        val watch = Thread({ watch() }, "syncphone-muzyka").apply { isDaemon = true; start() }
        while (!closed) {
            val m = queue.poll(1, TimeUnit.SECONDS)
            if (m == null) { if (look && hands == null && !closed && !locked()) again(); continue }
            if (m.t == "zniknął") { if (hands != null) lost(); continue }
            if (closed) break
            try { act(m) } catch (e: InterruptedException) { break } catch (e: Exception) {
                log("sterowanie: $e")
                if (look) { if (hands != null) lost() }
                else if (wayland) {
                    try { hands?.close() } catch (_: Exception) {}; hands = null; pressed.clear()
                    // Pulpit zamyka dostęp po zablokowaniu ekranu i wtedy wracamy sami. W innym razie ktoś przerwał go na laptopie.
                    if (!locked(0) && System.currentTimeMillis() - lockedAt > 10_000) { live.report(feed, Phase.OFF, Why.ENDED); closed = true }
                }
            }
        }
        for (b in pressed) try { hands?.button(b, false) } catch (_: Exception) {}
        picture?.close()
        try { hands?.close() } catch (_: Exception) {}
        if (look) desktop.awake(live.pid, false)
        watch.interrupt()
    }

    /** Kolejne ruchy z kolejki łączymy w jeden, żeby kursor nie zostawał w tyle. */
    private fun merged(first: LiveMsg): LiveMsg {
        var m = first
        while (true) { val n = queue.peek() ?: break; if (n.t != m.t) break; queue.poll(); m = if (m.t == "vol" || m.t == "at") n else m.copy(x = m.x + n.x, y = m.y + n.y) }
        return m
    }

    /** Próbuje odzyskać dostęp po odblokowaniu, ale nie częściej niż co trzy sekundy. */
    private fun again() {
        if (System.currentTimeMillis() - retry < 3000) return
        hands = try { open() } catch (_: PortalHands.Companion.Denied) { closed = true; live.report(feed, Phase.OFF, Why.DENIED); null } catch (e: Throwable) { log("sterowanie: $e"); null }
        retry = System.currentTimeMillis()
    }

    private fun act(first: LiveMsg) {
        val m = if (first.t == "move" || first.t == "scroll" || first.t == "vol" || first.t == "at") merged(first) else first
        when (m.t) {
            "media" -> { music.act(m.s ?: ""); return }
            "vol" -> { music.volume(m.x.coerceIn(0f, 1f)); return }
        }
        // Zablokowany laptop nie przyjmuje z telefonu niczego, także hasła.
        if (locked()) return
        if (hands == null && wayland) again()
        val h = hands ?: return
        if (m.t == "screen") { if (look && m.k in shown.indices && m.k != screen) show(h, m.k); return }
        if (!able) return
        fun part(v: Float) = if (v.isFinite()) v.coerceIn(0f, 1f) else 0f
        fun ok(v: Float) = if (v.isFinite()) v.coerceIn(-3000f, 3000f) else 0f
        when (m.t) {
            "move" -> h.move(ok(m.x), ok(m.y))
            "scroll" -> h.scroll(ok(m.x), ok(m.y))
            "btn" -> if (m.k in 1..3) { if (m.on) pressed += m.k else pressed -= m.k; h.button(m.k, m.on) }
            "click" -> if (m.k in 1..3) { h.button(m.k, true); h.button(m.k, false) }
            "at" -> h.at(part(m.x), part(m.y))
            // Miejsce i kliknięcie idą razem, żeby kursor nie zdążył uciec.
            "tap" -> if (m.k in 1..3) { h.at(part(m.x), part(m.y)); Thread.sleep(15); h.button(m.k, true); h.button(m.k, false) }
            "combo" -> if (m.k == 0 || m.k in Sym.ALLOWED || m.k in 0x20..0x7e) combo(h, m.s ?: "", m.k)
            "press" -> if (m.k in Sym.ALLOWED) h.tap(m.k)
            "slide" -> when (m.k) { 1 -> h.tap(Sym.RIGHT); -1 -> h.tap(Sym.LEFT); 0 -> h.char('b'.code) }
            "text" -> type(h, (m.s ?: "").take(5000))
        }
    }

    /** Skrót, np. Ctrl+C; litery w [with] to wciśnięte razem Ctrl, Alt, Shift i Super. Zero zamiast klawisza naciska same te litery. */
    private fun combo(h: Hands, with: String, k: Int) {
        val mods = listOf('c' to Sym.CTRL, 'a' to Sym.ALT, 's' to Sym.SHIFT, 'w' to Sym.SUPER).filter { it.first in with }.map { it.second }
        val down = ArrayList<Int>()
        try { for (x in mods) { h.key(x, true); down += x }; if (k != 0) h.tap(k) } finally { for (x in down.reversed()) h.key(x, false) }
    }

    private fun type(h: Hands, s: String) {
        val odd = StringBuilder()
        fun flush() { if (odd.isNotEmpty()) { paste(h, odd.toString()); odd.clear() } }
        for (cp in s.codePoints()) when {
            cp == 10 -> { flush(); h.tap(Sym.ENTER) }
            cp == 9 -> { flush(); h.tap(Sym.TAB) }
            cp < 32 || cp == 127 -> {}
            // Emoji i inne znaki spoza klawiatury wklejamy razem, żeby się nie rozpadły.
            cp > 0xffff || cp == 0x200d || cp == 0xfe0f || cp in 0x2190..0x2bff -> odd.appendCodePoint(cp)
            else -> { flush(); if (!h.char(cp)) odd.appendCodePoint(cp) }
        }
        flush()
    }

    /** Znaków spoza klawiatury nie da się nacisnąć, więc wklejamy je i oddajemy poprzedni schowek. */
    private fun paste(h: Hands, s: String) {
        val board = Toolkit.getDefaultToolkit().systemClipboard
        val old = try { board.getData(DataFlavor.stringFlavor) as? String } catch (_: Exception) { null }
        board.setContents(StringSelection(s), null); Thread.sleep(80)
        h.key(Sym.CTRL, true); try { h.tap('v'.code) } finally { h.key(Sym.CTRL, false) }
        Thread.sleep(250); if (old != null) board.setContents(StringSelection(old), null)
    }

    private fun watch() {
        var last: Desk? = null; var cover: String? = null; var n = 0
        try {
            while (!closed) {
                val (d, art) = music.look(n++ % 2 == 0)
                val shut = desktop.locked() == true; if (shut) lockedAt = System.currentTimeMillis()
                val all = d.copy(locked = shut, hands = if (look) able else hands != null || wayland && last != null && last!!.hands, screens = maxOf(1, shown.size), screen = screen)
                if (all != last) { last = all; live.reportDesk(all) }
                if (art != cover) { cover = art; live.reportArt(art?.let(::jpeg)) }
                Thread.sleep(700)
            }
        } catch (_: InterruptedException) {}
    }

    /** Okładka pomniejszona do rozmiaru ekranu telefonu. */
    private fun jpeg(url: String): String? = try {
        val b = if (url.startsWith("file:")) File(java.net.URI(url)).takeIf { it.length() < 20_000_000 }?.readBytes()
            // Spotify podaje tylko adres u siebie; innych stron nie odwiedzamy.
            else if (Regex("https://[a-z0-9-]+\\.scdn\\.co/.*").matches(url)) java.net.URI(url).toURL().openConnection().run { connectTimeout = 4000; readTimeout = 4000; getInputStream().use { it.readNBytes(5_000_000) } }
            else null
        b?.let { raw -> Image.makeFromEncoded(raw).use { i ->
            val k = minOf(1f, 640f / minOf(i.width, i.height)); val w = maxOf(1, (i.width * k).toInt()); val h = maxOf(1, (i.height * k).toInt())
            Surface.makeRasterN32Premul(w, h).use { s -> s.canvas.drawImageRect(i, Rect.makeWH(i.width.toFloat(), i.height.toFloat()), Rect.makeWH(w.toFloat(), h.toFloat()), org.jetbrains.skia.SamplingMode.LINEAR, null, true)
                s.makeImageSnapshot().use { java.util.Base64.getEncoder().encodeToString(it.encodeToData(EncodedImageFormat.JPEG, 82)!!.bytes) } }
        } }
    } catch (e: Exception) { log("okładka: $e"); null }
}

/** Odtwarzacz, który teraz gra (MPRIS), i głośność systemu. */
class Music(private val desktop: Desktop) {
    @Volatile private var now: String? = null
    private var volume: Float? = null; private var sink = ""; private var output = ""

    fun act(what: String) { val p = now ?: return; when (what) { "play" -> desktop.player(p)?.PlayPause(); "next" -> desktop.player(p)?.Next(); "prev" -> desktop.player(p)?.Previous() } }
    fun volume(v: Float) { sh("pactl set-sink-volume @DEFAULT_SINK@ ${Math.round(v * 100)}%" + if (v > 0) "; pactl set-sink-mute @DEFAULT_SINK@ 0" else "") }

    private fun sh(c: String): String = try {
        val p = ProcessBuilder("sh", "-c", c).apply { environment()["LC_ALL"] = "C.UTF-8" }.redirectError(ProcessBuilder.Redirect.DISCARD).start(); p.inputStream.readBytes().decodeToString().also { p.waitFor() }
    } catch (_: java.io.IOException) { "" }

    /** Opis i adres okładki. */
    fun look(loud: Boolean): Pair<Desk, String?> {
        if (loud) {
            val l = sh("pactl get-default-sink; pactl get-sink-mute @DEFAULT_SINK@; pactl get-sink-volume @DEFAULT_SINK@").lines()
            volume = Regex("(\\d+)%").find(l.drop(2).joinToString(" "))?.groupValues?.get(1)?.toInt()?.let { if (l[1].endsWith("yes")) 0f else (it / 100f).coerceAtMost(1f) }
            if (l[0] != sink) { sink = l[0]; output = sh("pactl list sinks").split("Sink #").find { "Name: $sink\n" in it }?.lines()?.find { "Description:" in it }?.substringAfter("Description:")?.trim() ?: "" }
        }
        val all = desktop.players()
        val p = all.find { it.playing } ?: all.find { it.id == now } ?: all.firstOrNull()
        now = p?.id
        return Desk(p?.title ?: "", p?.artist ?: "", p?.app ?: "", p?.playing == true, volume, output) to p?.art
    }
}
