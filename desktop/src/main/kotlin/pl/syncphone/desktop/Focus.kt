package pl.syncphone.desktop

import pl.syncphone.core.tr
import org.freedesktop.dbus.interfaces.Properties
import org.freedesktop.dbus.types.UInt32
import org.freedesktop.dbus.types.Variant

/** „Nie przeszkadzać” na pulpicie. */
class Focus(private val desktop: () -> Desktop) {
    private fun run(vararg c: String): String? = try {
        val p = ProcessBuilder(*c).redirectError(ProcessBuilder.Redirect.DISCARD).start(); val o = p.inputStream.readBytes().decodeToString().trim(); if (p.waitFor() == 0) o else null
    } catch (_: java.io.IOException) { null }

    private val pulpit = System.getenv("XDG_CURRENT_DESKTOP")?.uppercase() ?: ""
    private val plasma = "KDE" in pulpit
    /** Klucz znaczy „pokazuj powiadomienia”, więc skupienie to false. */
    private val key: Pair<String, String>? by lazy {
        val all = listOf("org.cinnamon.desktop.notifications" to "display-notifications", "org.gnome.desktop.notifications" to "show-banners")
        if (plasma) null else (if ("CINNAMON" in pulpit) all else all.reversed()).find { (s, k) -> run("gsettings", "writable", s, k) == "true" }
    }
    private var cookie: UInt32? = null
    private fun notes() = desktop().bus!!.getRemoteObject("org.freedesktop.Notifications", "/org/freedesktop/Notifications", PlasmaQuiet::class.java)

    @Synchronized fun set(on: Boolean): Boolean {
        if (plasma) return try {
            if (on && cookie == null) cookie = notes().Inhibit("syncphone", tr("Wspólne skupienie", "Shared focus"), emptyMap<String, Variant<*>>())
            else if (!on) { cookie?.let { notes().UnInhibit(it) }; cookie = null }
            true
        } catch (_: Exception) { false }
        val (s, k) = key ?: return false
        return run("gsettings", "set", s, k, (!on).toString()) != null
    }

    private fun get(): Boolean? = if (plasma) try {
        val v = desktop().bus!!.getRemoteObject("org.freedesktop.Notifications", "/org/freedesktop/Notifications", Properties::class.java).Get<Any>("org.freedesktop.Notifications", "Inhibited")
        (if (v is Variant<*>) v.value else v) as? Boolean
    } catch (_: Exception) { null } else key?.let { (s, k) -> when (run("gsettings", "get", s, k)) { "true" -> false; "false" -> true; else -> null } }

    /** Zgłasza stan na początku i po każdej zmianie. */
    fun watch(changed: (Boolean) -> Unit) = Thread({
        var last: Boolean? = null
        fun look() { val v = get(); if (v != null && v != last) { last = v; changed(v) } }
        look()
        val k = key
        if (plasma) while (true) { Thread.sleep(3000); look() }
        else if (k != null) while (true) {
            try {
                val p = ProcessBuilder("gsettings", "monitor", k.first, k.second).redirectError(ProcessBuilder.Redirect.DISCARD).start()
                Runtime.getRuntime().addShutdownHook(Thread { p.destroy() })
                p.inputStream.bufferedReader().forEachLine { look() }
            } catch (_: java.io.IOException) {}
            Thread.sleep(10_000); look()
        }
    }, "syncphone-skupienie").apply { isDaemon = true; start() }
}

/** Ścisza muzykę na czas rozmowy i oddaje dokładnie poprzednią głośność. */
class Duck {
    private var sink = ""; private var before: List<String>? = null; private var low = emptyList<String>()
    private fun sh(vararg c: String): String = try {
        val p = ProcessBuilder(*c).apply { environment()["LC_ALL"] = "C.UTF-8" }.redirectError(ProcessBuilder.Redirect.DISCARD).start(); p.inputStream.readBytes().decodeToString().also { p.waitFor() }
    } catch (_: java.io.IOException) { "" }
    private fun volumes(s: String) = Regex(":\\s*(\\d+)\\s*/").findAll(sh("pactl", "get-sink-volume", s)).map { it.groupValues[1] }.toList()

    /** Zwraca true, gdy było co ściszyć. */
    @Synchronized fun down(): Boolean {
        if (before != null) return true
        if (sh("pactl", "list", "short", "sink-inputs").isBlank()) return false
        val s = sh("pactl", "get-default-sink").trim().ifEmpty { return false }
        val v = volumes(s); if (v.isEmpty()) return false
        sink = s; before = v; sh("pactl", "set-sink-volume", s, *v.map { "${it.toLong() * 2 / 5}" }.toTypedArray()); low = volumes(s)
        return true
    }
    @Synchronized fun up() {
        val v = before ?: return; before = null
        // Jeśli ktoś w tym czasie sam ustawił głośność, zostaje jego wybór.
        if (volumes(sink) == low) sh("pactl", "set-sink-volume", sink, *v.toTypedArray())
    }
}
