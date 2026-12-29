package pl.syncphone.desktop

import pl.syncphone.core.DeskNote
import pl.syncphone.core.Lang
import kotlinx.serialization.json.*
import pl.syncphone.core.Node
import java.io.File

/** Podgląda powiadomienia, które programy wysyłają do pulpitu, i podaje je dalej na telefon. */
class Mirror(private val node: Node, private val buttons: NoteButtons, private val allowed: () -> Boolean) {
    private val tool = (System.getenv("PATH") ?: "/usr/bin").split(':').map { File(it, "busctl") }.find { it.canExecute() }
    val available get() = tool != null
    private var process: Process? = null

    fun run() {
        val t = tool ?: return
        Runtime.getRuntime().addShutdownHook(Thread { process?.destroy() })
        while (true) {
            // Nasłuch działa tylko wtedy, gdy przekazywanie jest włączone.
            if (!node.config.mirror) { Thread.sleep(1000); continue }
            try {
                val p = ProcessBuilder(t.path, "--user", "--json=short", "monitor",
                    "--match=type='method_call',interface='org.freedesktop.Notifications',member='Notify'",
                    "--match=type='method_call',interface='org.gtk.Notifications',member='AddNotification'",
                    // Numer nadany powiadomieniu i jego zamknięcie.
                    "--match=type='method_return',sender='org.freedesktop.Notifications'",
                    "--match=type='signal',interface='org.freedesktop.Notifications',member='NotificationClosed'")
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start()
                process = p
                Thread { while (p.isAlive) { if (!node.config.mirror) p.destroy(); Thread.sleep(1000) } }.apply { isDaemon = true; start() }
                p.inputStream.bufferedReader().useLines { lines -> for (l in lines) try { heard(Json.parseToJsonElement(l).jsonObject) } catch (_: Exception) {} }
            } catch (_: Exception) {}
            Thread.sleep(3000)
        }
    }

    /** Powiadomienia, które czekają na swój numer. */
    private val waiting = HashMap<String, DeskNote>()
    private val clock = java.util.Timer("syncphone-powiadomienia", true)

    private fun heard(m: JsonObject) {
        fun part(k: String) = m[k]?.jsonPrimitive?.content
        when (part("type")) {
            "method_return" -> { val n = synchronized(waiting) { waiting.remove("${part("destination")} ${part("reply_cookie")}") } ?: return; node.mirror(n.copy(key = "|${number(m)}")) }
            // Tylko zamknięcie przez użytkownika: programy same chowają powiadomienia, których na telefonie nikt jeszcze nie przeczytał.
            "signal" -> { val d = m["payload"]!!.jsonObject["data"]!!.jsonArray; if (d[1].jsonPrimitive.int == 2) node.mirrorGone("|${number(m)}") }
            else -> {
                val n = parse(m) ?: return; if (!allowed()) return
                if (!n.open && n.acts.isEmpty() || !buttons.ready) node.mirror(n.copy(key = null))
                else if (n.key != null) node.mirror(n)
                else {
                    val k = "${part("sender")} ${part("cookie")}"; synchronized(waiting) { waiting[k] = n }
                    // Bez numeru też warto je pokazać, tylko bez przycisków.
                    clock.schedule(object : java.util.TimerTask() { override fun run() { synchronized(waiting) { waiting.remove(k) }?.let(node::mirror) } }, 2000)
                }
            }
        }
    }
    private fun number(m: JsonObject) = m["payload"]!!.jsonObject["data"]!!.jsonArray[0].jsonPrimitive.content

    companion object {
        /** [DeskNote.key] mają od razu tylko powiadomienia GTK, bo same wybierają swoją nazwę. */
        fun parse(m: JsonObject): DeskNote? {
            val d = m["payload"]?.jsonObject?.get("data")?.jsonArray ?: return null
            fun str(e: JsonElement?): String = when (e) { is JsonPrimitive -> e.content; is JsonObject -> str(e["data"]); else -> "" }
            return when (m["member"]?.jsonPrimitive?.content) {
                "Notify" -> {
                    val hints = d[6].jsonObject
                    val app = str(hints["desktop-entry"]).let { e -> desktopName(e) } ?: str(d[0])
                    // Mało ważne i chwilowe (głośność, postęp) nie są warte przerywania.
                    if (str(d[0]) == "SyncPhone" || str(hints["urgency"]) == "0" || str(hints["transient"]) in setOf("true", "1") || "value" in hints) null
                    else {
                        val a = d[5].jsonArray.map(::str).chunked(2).filter { it.size == 2 }
                        DeskNote(app, plain(str(d[3])), plain(str(d[4])), null, a.filter { it[0] != "default" }.map { it[1] }, a.any { it[0] == "default" })
                    }
                }
                "AddNotification" -> { val n = d[2].jsonObject; 
                    val acts = ((n["buttons"] as? JsonObject)?.get("data") as? JsonArray).orEmpty().map { str(it.jsonObject["label"]) }
                    // Stuknięcie w takie powiadomienie zawsze coś otwiera, choćby sam program.
                    DeskNote(desktopName(str(d[0])) ?: str(d[0]).substringAfterLast('.'), str(n["title"]), str(n["body"]), "${str(d[0])}|${str(d[1])}", acts, true) }
                else -> null
            }
        }
        private fun plain(s: String) = s.replace(Regex("<br */?>"), "\n").replace(Regex("</?(b|i|u|a|img)( [^>]*)?/?>"), "")
            .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&#39;", "'").replace("&amp;", "&").trim()

        private val names = HashMap<String, String?>()
        /** Nazwa programu taka jak w menu aplikacji. */
        private fun desktopName(id: String): String? = if (id.isEmpty() || '/' in id) null else names.getOrPut(id) {
            val dirs = listOf(System.getProperty("user.home") + "/.local/share") + (System.getenv("XDG_DATA_DIRS") ?: "/usr/local/share:/usr/share").split(':') + listOf("/var/lib/flatpak/exports/share", "/var/lib/snapd/desktop")
            val f = dirs.map { File(it, "applications/$id.desktop") }.find { it.isFile } ?: return@getOrPut null
            val lines = f.readLines().dropWhile { it != "[Desktop Entry]" }.drop(1).takeWhile { !it.startsWith("[") }
            (lines.find { Lang.polish && it.startsWith("Name[pl]=") } ?: lines.find { it.startsWith("Name=") })?.substringAfter('=')
        }
    }
}
