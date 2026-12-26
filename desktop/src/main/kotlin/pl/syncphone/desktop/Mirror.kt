package pl.syncphone.desktop

import pl.syncphone.core.Lang
import kotlinx.serialization.json.*
import pl.syncphone.core.Node
import java.io.File

/** Podgląda powiadomienia, które programy wysyłają do pulpitu, i podaje je dalej na telefon. */
class Mirror(private val node: Node, private val allowed: () -> Boolean) {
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
                    "--match=type='method_call',interface='org.gtk.Notifications',member='AddNotification'")
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start()
                process = p
                Thread { while (p.isAlive) { if (!node.config.mirror) p.destroy(); Thread.sleep(1000) } }.apply { isDaemon = true; start() }
                p.inputStream.bufferedReader().useLines { lines -> for (l in lines) try { parse(l)?.let { if (allowed()) node.mirror(it.app, it.title, it.text) } } catch (_: Exception) {} }
            } catch (_: Exception) {}
            Thread.sleep(3000)
        }
    }

    class Note(val app: String, val title: String, val text: String)

    companion object {
        fun parse(line: String): Note? {
            val m = Json.parseToJsonElement(line).jsonObject
            val d = m["payload"]?.jsonObject?.get("data")?.jsonArray ?: return null
            fun str(e: JsonElement?): String = when (e) { is JsonPrimitive -> e.content; is JsonObject -> str(e["data"]); else -> "" }
            return when (m["member"]?.jsonPrimitive?.content) {
                "Notify" -> {
                    val hints = d[6].jsonObject
                    val app = str(hints["desktop-entry"]).let { e -> desktopName(e) } ?: str(d[0])
                    // Mało ważne i chwilowe (głośność, postęp) nie są warte przerywania.
                    if (str(d[0]) == "SyncPhone" || str(hints["urgency"]) == "0" || str(hints["transient"]) in setOf("true", "1") || "value" in hints) null
                    else Note(app, plain(str(d[3])), plain(str(d[4])))
                }
                "AddNotification" -> { val n = d[2].jsonObject; Note(desktopName(str(d[0])) ?: str(d[0]).substringAfterLast('.'), str(n["title"]), str(n["body"])) }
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
