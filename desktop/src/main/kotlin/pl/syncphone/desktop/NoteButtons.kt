package pl.syncphone.desktop

import org.freedesktop.dbus.annotations.DBusInterfaceName
import org.freedesktop.dbus.interfaces.DBus
import org.freedesktop.dbus.interfaces.DBusInterface
import org.freedesktop.dbus.interfaces.Properties
import org.freedesktop.dbus.types.Variant
import pl.syncphone.ui.Buttons
import java.io.File

@DBusInterfaceName("pl.syncphone.Przyciski")
interface ShellButtons : DBusInterface { fun Press(app: String, id: String, act: Int, label: String): Boolean }

/** Naciska przyciski cudzych powiadomień. GNOME pozwala na to tylko własnym rozszerzeniom, więc mamy małe rozszerzenie. */
class NoteButtons(private val desktop: () -> Desktop) {
    private val place = File(System.getenv("XDG_DATA_HOME") ?: (System.getProperty("user.home") + "/.local/share"), "gnome-shell/extensions/$UUID")

    /** Rozszerzenie jest dla GNOME 46 i nowszych. */
    private val fits by lazy {
        "GNOME" in (System.getenv("XDG_CURRENT_DESKTOP")?.uppercase() ?: "") && try {
            val v = desktop().bus!!.getRemoteObject("org.gnome.Shell", "/org/gnome/Shell", Properties::class.java).Get<Any>("org.gnome.Shell", "ShellVersion")
            ((if (v is Variant<*>) v.value else v) as String).substringBefore('.').toInt() >= 46
        } catch (_: Exception) { false }
    }
    /** Czy GNOME już wczytał rozszerzenie. */
    val ready get() = try { desktop().bus?.getRemoteObject("org.freedesktop.DBus", "/org/freedesktop/DBus", DBus::class.java)?.NameHasOwner(NAME) == true } catch (_: Exception) { false }

    fun state(): Buttons = when { !fits -> Buttons.NONE; UUID !in list("enabled-extensions") || !place.isDirectory -> Buttons.OFF; ready -> Buttons.ON; else -> Buttons.LOGIN }

    fun set(on: Boolean) {
        if (on) { write(); change("disabled-extensions") { it - UUID } }
        change("enabled-extensions") { if (on) it - UUID + UUID else it - UUID }
        if (!on) place.deleteRecursively()
    }

    /** Nowa wersja programu może mieć nowsze rozszerzenie. */
    fun refresh() { if (place.isDirectory) try { write() } catch (_: java.io.IOException) {} }
    private fun write() {
        place.mkdirs()
        for (n in listOf("metadata.json", "extension.js")) { val b = javaClass.getResourceAsStream("/rozszerzenie/$n")!!.readBytes(); val f = File(place, n); if (!f.isFile || !f.readBytes().contentEquals(b)) f.writeBytes(b) }
    }

    fun press(key: String, act: Int, label: String): Boolean = try {
        val (app, id) = key.split('|', limit = 2)
        desktop().bus?.getRemoteObject(NAME, "/pl/syncphone/Przyciski", ShellButtons::class.java)?.Press(app, id, act, label) == true
    } catch (_: Exception) { false }

    private fun change(key: String, f: (List<String>) -> List<String>) { val old = list(key); val new = f(old); if (new != old) run("gsettings", "set", "org.gnome.shell", key, new.joinToString(", ", "[", "]") { "'$it'" }) }
    private fun list(key: String) = names(run("gsettings", "get", "org.gnome.shell", key) ?: "")
    private fun run(vararg c: String): String? = try {
        val p = ProcessBuilder(*c).redirectError(ProcessBuilder.Redirect.DISCARD).start(); val o = p.inputStream.readBytes().decodeToString().trim(); if (p.waitFor() == 0) o else null
    } catch (_: java.io.IOException) { null }

    companion object {
        private const val UUID = "powiadomienia@syncphone"
        private const val NAME = "pl.syncphone.Przyciski"
        internal fun names(s: String) = Regex("'([^']*)'").findAll(s).map { it.groupValues[1] }.toList()
    }
}
