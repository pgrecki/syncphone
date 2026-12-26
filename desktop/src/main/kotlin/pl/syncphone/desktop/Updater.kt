package pl.syncphone.desktop

import pl.syncphone.core.tr
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import pl.syncphone.core.AppVersion
import java.io.File
import java.io.RandomAccessFile
import java.security.PublicKey
import java.security.Signature
import java.security.cert.CertificateFactory

/** Nowe wersje: pakiet pobrany na laptop i dołączona do programu aplikacja na telefon. */
class Updater(private val downloads: File, private val launcher: String?, private val told: (String) -> Unit) {
    class Fresh(val version: String, val file: File)
    val version: String = System.getProperty("jpackage.app-version") ?: "rozwojowa"
    /** Pakiet w Pobranych, nowszy od tego programu i podpisany naszym kluczem. */
    var fresh by mutableStateOf<Fresh?>(null); private set
    /** Tylko program zainstalowany z pakietu deb da się zaktualizować pakietem. */
    private val packaged = launcher == "/opt/syncphone/bin/syncphone" && File("/usr/bin/apt-get").canExecute()

    fun start() {
        if (!packaged) return
        Thread({
            var seen = emptyMap<String, Long>(); var said: String? = null
            while (true) {
                val now = found(downloads).associate { it.path to it.length() * 31 + it.lastModified() }
                // Plik sprawdzamy dopiero, gdy przestanie rosnąć.
                if (now == seen) { val best = pick(downloads, version); if (best?.file != fresh?.file || best?.version != fresh?.version) fresh = best; if (best != null && best.version != said) { said = best.version; told(best.version) }
                    while (found(downloads).associate { it.path to it.length() * 31 + it.lastModified() } == seen) Thread.sleep(10_000) }
                seen = now; Thread.sleep(3000)
            }
        }, "nowe-wersje").apply { isDaemon = true; start() }
    }

    /** Pyta o hasło i instaluje. Zwraca opis kłopotu albo null, gdy trzeba już tylko uruchomić program od nowa. */
    fun install(): String? {
        val f = fresh?.file ?: return tr("Nie ma już pliku z nową wersją.", "The file with the new version is gone.")
        // Między sprawdzeniem a instalacją plik mógł się zmienić.
        if (pick(downloads, version)?.file != f) return tr("Plik z nową wersją jest uszkodzony. Pobierz go jeszcze raz.", "The file with the new version is damaged. Download it again.")
        val log = File.createTempFile("syncphone-aktualizacja", ".log")
        val code = try { ProcessBuilder("pkexec", "env", "DEBIAN_FRONTEND=noninteractive", "apt-get", "install", "-y", "-o", "DPkg::Lock::Timeout=120", f.absolutePath).redirectErrorStream(true).redirectOutput(log).start().waitFor() }
            catch (_: java.io.IOException) { return tr("Brakuje programu pkexec, który pyta o hasło. Otwórz pobrany plik w menedżerze plików.", "The pkexec program, which asks for your password, is missing. Open the downloaded file in your file manager.") }
        if (code == 0) { log.delete(); return null }
        return if (code == 126 || code == 127) tr("Bez hasła nie mogę zainstalować nowej wersji. Nic się nie zmieniło.", "The new version can't be installed without your password. Nothing has changed.") else tr("Instalacja się nie udała. Szczegóły: ${log.path}", "The installation failed. Details: ${log.path}")
    }

    /** Uruchamia nowy program, gdy ten się zamknie. */
    fun relaunch(hidden: Boolean) { ProcessBuilder("setsid", "sh", "-c", "while kill -0 \"$1\" 2>/dev/null; do sleep .2; done; exec \"$2\" $3", "sh", ProcessHandle.current().pid().toString(), launcher, if (hidden) "--tlo" else "").start() }

    companion object {
        private val NAME = Regex("syncphone_.*_amd64.*\\.deb")
        private val key: PublicKey by lazy { Updater::class.java.getResourceAsStream("/podpis.crt")!!.use { CertificateFactory.getInstance("X.509").generateCertificate(it).publicKey } }

        private fun found(dir: File) = dir.listFiles { f -> f.isFile && NAME.matches(f.name) }?.toList() ?: emptyList()
        internal fun pick(dir: File, than: String, k: PublicKey = key): Fresh? =
            found(dir).mapNotNull { f -> if (!signed(f, k)) null else field(f)?.let { Fresh(it, f) } }.filter { newer(it.version, than) }.maxWithOrNull { a, b -> if (newer(a.version, b.version)) 1 else -1 }

        private fun field(f: File): String? = try { ProcessBuilder("dpkg-deb", "-f", f.path, "Version").redirectErrorStream(true).start().let { p -> p.inputStream.bufferedReader().readText().trim().takeIf { p.waitFor() == 0 } } } catch (_: java.io.IOException) { null }

        fun newer(a: String, b: String): Boolean {
            val x = a.split('.').map { it.toIntOrNull() ?: return false }; val y = b.split('.').map { it.toIntOrNull() ?: return false }
            for (i in 0 until maxOf(x.size, y.size)) { val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }; if (d != 0) return d > 0 }
            return false
        }

        /** Podpis całego pakietu leży w jego ostatniej części „_syncphone”, którą dpkg pomija. */
        fun signed(f: File, k: PublicKey = key): Boolean = try {
            RandomAccessFile(f, "r").use { r ->
                val size = (k as java.security.interfaces.RSAPublicKey).modulus.bitLength().plus(7) / 8
                val end = r.length() - HEAD - size - size % 2
                r.seek(end); val head = ByteArray(HEAD); r.readFully(head); val sig = ByteArray(size); r.readFully(sig)
                val text = String(head, Charsets.US_ASCII)
                if (text.take(16).trimEnd().removeSuffix("/") != "_syncphone" || text.substring(48, 58).trim() != size.toString()) return false
                val s = Signature.getInstance("SHA256withRSA").apply { initVerify(k) }
                r.seek(0); val b = ByteArray(1 shl 16); var left = end
                while (left > 0) { val n = r.read(b, 0, minOf(left, b.size.toLong()).toInt()); if (n < 0) return false; s.update(b, 0, n); left -= n }
                s.verify(sig)
            }
        } catch (_: java.io.IOException) { false } catch (_: java.security.GeneralSecurityException) { false }
        private const val HEAD = 60

        /** Aplikacja na telefon leży obok programu; w pliku „wersja” jest jej numer i nazwa. */
        fun phoneApp(dir: File?, full: Boolean): Pair<AppVersion, File>? = try {
            val (code, name) = File(dir ?: return null, "wersja").readText().trim().split(' ')
            File(dir, if (full) "pelna.apk" else "zwykla.apk").takeIf { it.isFile }?.let { AppVersion(code.toInt(), name, full) to it }
        } catch (_: Exception) { null }
    }
}
