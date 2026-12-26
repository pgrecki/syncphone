package pl.syncphone.core

import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

const val META = ".syncphone"

/** Ślady po systemie, nie pliki użytkownika: miniatury i kosz galerii Androida, niedokończone zapisy, blokady LibreOffice. */
private val LEFTOVERS = Regex("""\.thumbnails|\.(trashed|pending)-\d+-.*|\.goutputstream-.*|\.~lock\..*#""")
internal fun leftover(name: String) = name == META || LEFTOVERS.matches(name)
const val TRASH_DAYS = 30L

fun writeAtomically(f: File, write: (java.io.OutputStream) -> Unit) {
    f.parentFile.mkdirs()
    val tmp = File(f.parentFile, f.name + ".tmp")
    FileOutputStream(tmp).use { o -> val b = o.buffered(); write(b); b.flush(); o.fd.sync() }
    Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
}

fun hashFile(f: File, md: java.security.MessageDigest = sha256(), limit: Long = Long.MAX_VALUE): java.security.MessageDigest {
    FileInputStream(f).use { i ->
        val buf = ByteArray(1 shl 17); var left = limit
        while (left > 0) { val n = i.read(buf, 0, minOf(left, buf.size.toLong()).toInt()); if (n < 0) break; md.update(buf, 0, n); left -= n }
    }
    return md
}

/** Pliki jednego folderu na dysku razem z pamięcią skrótów, wspólnym stanem i koszem. */
class FolderStore(val folderId: String, val root: File, private val dataDir: File) {
    private val cacheFile = File(dataDir, "$folderId.index")
    private val cache: MutableMap<String, Entry> = java.util.concurrent.ConcurrentHashMap()
    private val bases = HashMap<String, MutableMap<String, String>>()
    private val meta = File(root, META)
    private val marker = File(meta, "folder")
    private var dirty = false

    init {
        try {
            if (cacheFile.exists()) cacheFile.forEachLine { l ->
                val x = l.split('\t', limit = 4); if (x.size == 4) cache[unesc(x[3])] = Entry(unesc(x[3]), x[0], x[1].toLong(), x[2].toLong())
            }
        } catch (_: Exception) { cache.clear() }
    }

    /** Tworzy znacznik. Bez niego folder uznajemy za niedostępny, np. odłączony dysk, a nie za pusty. */
    fun claim() {
        if (!root.isDirectory && !root.mkdirs()) throw SyncException(tr("Nie mogę utworzyć folderu ${root.name}", "Can't create the folder ${root.name}"))
        if (!meta.isDirectory && !meta.mkdirs()) throw SyncException(tr("Brak prawa zapisu w folderze ${root.name}", "No permission to write to the folder ${root.name}"))
        File(meta, ".nomedia").let { if (!it.exists()) it.createNewFile() }
        val known = if (marker.exists()) marker.readLines().toMutableSet() else mutableSetOf()
        if (known.add(folderId)) marker.writeText(known.joinToString("\n"))
    }

    fun available() = try { marker.exists() && marker.readLines().contains(folderId) } catch (_: IOException) { false }

    fun requireAvailable() { if (!available()) throw SyncException(tr("Folder jest niedostępny", "The folder is unavailable")) }

    @Synchronized
    fun scan(onHash: (Long) -> Unit = {}): Map<String, Entry> {
        requireAvailable()
        val seen = HashMap<String, Entry>()
        fun walk(dir: File, prefix: String) {
            val list = dir.listFiles() ?: throw SyncException(tr("Nie mogę odczytać ${if (prefix.isEmpty()) root.name else prefix}", "Can't read ${if (prefix.isEmpty()) root.name else prefix}"))
            for (f in list) {
                if (leftover(f.name)) continue
                val p = f.toPath()
                if (Files.isSymbolicLink(p)) continue
                val rel = prefix + f.name
                if (f.isDirectory) { walk(f, "$rel/"); continue }
                if (!f.isFile) continue
                val size = f.length(); val time = f.lastModified()
                val known = cache[rel]
                val e = if (known != null && known.s == size && known.m == time) known else {
                    val h = try { hashFile(f).digest().hex() } catch (e: IOException) {
                        if (!f.exists()) continue
                        throw SyncException(tr("Nie mogę odczytać $rel", "Can't read $rel"))
                    }
                    // Plik zmieniał się w trakcie czytania: wróci w następnym przebiegu.
                    if (f.length() != size || f.lastModified() != time) { known?.let { seen[rel] = it }; continue }
                    onHash(size); dirty = true
                    Entry(rel, h, size, time)
                }
                seen[rel] = e
            }
        }
        walk(root, "")
        requireAvailable()
        if (cache.keys.retainAll(seen.keys)) dirty = true
        cache.putAll(seen)
        if (dirty) saveCache()
        return seen
    }

    /** Tani podpis stanu folderu, żeby zauważyć zmianę bez czytania plików. */
    fun fingerprint(): Long {
        if (!available()) return -1
        var h = 17L
        fun walk(dir: File) {
            for (f in (dir.listFiles() ?: return).sortedBy { it.name }) {
                if (leftover(f.name)) continue
                if (Files.isSymbolicLink(f.toPath())) continue
                if (f.isDirectory) { h = h * 31 + f.name.hashCode(); walk(f) }
                else h = ((h * 31 + f.name.hashCode()) * 31 + f.length()) * 31 + f.lastModified()
            }
        }
        walk(root); return h
    }

    /** Ostatnio znana zawartość, bez dotykania dysku. */
    fun known(): Collection<Entry> = cache.values

    private fun saveCache() {
        writeAtomically(cacheFile) { o -> for (e in cache.values) o.write("${e.h}\t${e.s}\t${e.m}\t${esc(e.p)}\n".toByteArray()) }
        dirty = false
    }

    private fun baseFile(peer: String) = File(dataDir, "$folderId.$peer.base")

    @Synchronized
    fun base(peer: String): MutableMap<String, String> = bases.getOrPut(peer) {
        val m = HashMap<String, String>()
        try { if (baseFile(peer).exists()) baseFile(peer).forEachLine { l -> val i = l.indexOf('\t'); if (i > 0) m[unesc(l.substring(i + 1))] = l.substring(0, i) } }
        catch (_: Exception) { m.clear() }
        m
    }

    @Synchronized
    fun setBase(peer: String, path: String, hash: String?) { val b = base(peer); if (hash == null) b.remove(path) else b[path] = hash }

    /** Podpis wspólnego stanu, żeby obie strony mogły sprawdzić, czy pamiętają to samo. */
    @Synchronized
    fun baseDigest(peer: String): String {
        val md = sha256()
        for ((p, h) in base(peer).toSortedMap()) md.update("$p\u0000$h\n".toByteArray())
        return md.digest().hex()
    }

    /** Zostawia tylko to, co pamiętają obie strony. */
    @Synchronized
    fun intersectBase(peer: String, other: List<BaseChange>) {
        val o = other.associate { it.p to it.h }
        base(peer).entries.removeAll { o[it.key] != it.value }
    }

    @Synchronized
    fun flush(peer: String) {
        val b = base(peer)
        writeAtomically(baseFile(peer)) { o -> for ((p, h) in b) o.write("$h\t${esc(p)}\n".toByteArray()) }
        saveCache()
    }

    @Synchronized
    fun forgetPeer(peer: String) { bases.remove(peer); baseFile(peer).delete() }

    fun forget() {
        dataDir.listFiles()?.filter { it.name.startsWith("$folderId.") }?.forEach { it.delete() }
        try { if (marker.exists()) { val rest = marker.readLines() - folderId; if (rest.isEmpty()) marker.delete() else marker.writeText(rest.joinToString("\n")) } } catch (_: IOException) {}
    }

    /** Zamienia ścieżkę od drugiej strony na plik, pilnując, by nie wyszła poza folder. */
    fun resolve(path: String): File {
        val parts = path.split('/')
        if (path.length > 4000 || path.contains('\u0000') || path.contains('\\') && File.separatorChar == '\\' ||
            parts.any { it.isEmpty() || it == "." || it == ".." } || parts.any { it.equals(META, true) }) throw Refused("path")
        var f = root
        for ((i, s) in parts.withIndex()) {
            f = File(f, s)
            if (i < parts.size - 1 && Files.isSymbolicLink(f.toPath())) throw Refused("path")
        }
        return f
    }

    /** Aktualny skrót pliku na dysku albo null, gdy go nie ma. */
    fun current(path: String): String? {
        val f = resolve(path)
        if (!Files.exists(f.toPath(), LinkOption.NOFOLLOW_LINKS)) return null
        if (!f.isFile || Files.isSymbolicLink(f.toPath())) throw Refused("path")
        // Na dysku bez rozróżniania wielkości liter „A.jpg” to ten sam plik co „a.jpg”.
        if (f.parentFile.list()?.contains(f.name) != true) throw Refused("case")
        val known = cache[path]
        if (known != null && known.s == f.length() && known.m == f.lastModified()) return known.h
        return hashFile(f).digest().hex()
    }

    fun part(hash: String): File {
        if (!hash.matches(Regex("[0-9a-f]{64}"))) throw Refused("hash")
        return File(File(meta, "tmp").apply { mkdirs() }, "$hash.part")
    }

    /** Wstawia sprawdzony plik na miejsce, tylko jeśli obecny stan zgadza się z oczekiwanym. */
    fun install(part: File, path: String, hash: String, mtime: Long, expect: String?, keepAs: String?): String? {
        val target = resolve(path)
        val now = current(path)
        if (now != expect) { if (now == hash) { part.delete(); return null }; throw Refused("changed") }
        var kept: String? = null
        if (now != null && keepAs != null) kept = setAside(path, keepAs)
        target.parentFile.mkdirs()
        part.setLastModified(mtime)
        val options = if (now == null || kept != null) arrayOf() else arrayOf(StandardCopyOption.REPLACE_EXISTING)
        Files.move(part.toPath(), target.toPath(), *options)
        cache[path] = Entry(path, hash, target.length(), target.lastModified())
        return kept
    }

    private fun setAside(path: String, who: String): String {
        val f = resolve(path)
        val stem = f.nameWithoutExtension.ifEmpty { f.name }
        val ext = if (f.nameWithoutExtension.isEmpty() || f.extension.isEmpty()) "" else ".${f.extension}"
        val day = DateTimeFormatter.ofPattern("yyyy-MM-dd HH.mm").withZone(ZoneId.systemDefault()).format(Instant.now())
        val clean = who.replace(Regex("[^\\p{L}\\p{N} _-]"), "").trim().take(30).ifEmpty { tr("kopia", "copy") }
        val copy = unique(f.parentFile, tr("$stem (wersja $clean, $day)$ext", "$stem (version $clean, $day)$ext"))
        Files.move(f.toPath(), copy.toPath())
        val rel = path.substringBeforeLast('/', "").let { if (it.isEmpty()) copy.name else "$it/${copy.name}" }
        cache.remove(path)?.let { cache[rel] = Entry(rel, it.h, copy.length(), copy.lastModified()) }
        return rel
    }

    // ---- kosz ----
    private val trash get() = File(meta, "trash")

    fun toTrash(path: String, expect: String?) {
        val f = resolve(path)
        val now = current(path) ?: return
        if (expect != null && now != expect) throw Refused("changed")
        var stamp = System.currentTimeMillis()
        var dest: File
        do { dest = File(File(trash, stamp.toString()), path); stamp++ } while (dest.exists())
        if (!dest.parentFile.mkdirs() && !dest.parentFile.isDirectory) throw SyncException(tr("Nie mogę zapisać w koszu", "Can't write to the trash"))
        Files.move(f.toPath(), dest.toPath())
        cache.remove(path)
        var d = f.parentFile
        while (d != root && d.list()?.isEmpty() == true) { d.delete(); d = d.parentFile }
    }

    fun trashItems(): List<TrashItem> = (trash.listFiles() ?: emptyArray()).flatMap { s ->
        val t = s.name.toLongOrNull() ?: return@flatMap emptyList<TrashItem>()
        s.walkTopDown().filter { it.isFile }.map { val p = it.relativeTo(s).invariantSeparatorsPath; TrashItem("${s.name}/$p", p, it.length(), t, it) }.toList()
    }.sortedByDescending { it.deletedAt }

    fun restore(item: TrashItem): File {
        val wanted = resolve(item.path)
        wanted.parentFile.mkdirs()
        val target = unique(wanted.parentFile, wanted.name)
        Files.move(item.file.toPath(), target.toPath())
        prune()
        return target
    }

    fun emptyTrash() { trash.deleteRecursively() }

    fun purge(now: Long = System.currentTimeMillis()) {
        trash.listFiles()?.forEach { s -> val t = s.name.toLongOrNull(); if (t != null && now - t > TRASH_DAYS * 86_400_000) s.deleteRecursively() }
        File(meta, "tmp").listFiles()?.forEach { if (now - it.lastModified() > 7 * 86_400_000L) it.delete() }
    }

    private fun prune() { trash.walkBottomUp().filter { it.isDirectory && it != trash }.forEach { if (it.list()?.isEmpty() == true) it.delete() } }

    companion object {
        fun unique(dir: File, name: String): File {
            var f = File(dir, name); var i = 2
            val dot = name.lastIndexOf('.').let { if (it <= 0) name.length else it }
            while (f.exists()) f = File(dir, "${name.substring(0, dot)} (${i++})${name.substring(dot)}")
            return f
        }
        private fun esc(s: String) = s.replace("%", "%25").replace("\n", "%0A").replace("\r", "%0D").replace("\t", "%09")
        private fun unesc(s: String) = s.replace("%09", "\t").replace("%0D", "\r").replace("%0A", "\n").replace("%25", "%")
    }
}

fun openAt(f: File, offset: Long): FileInputStream = FileInputStream(f).also { it.channel.position(offset) }

/** Dopisuje do niedokończonego pliku, zaczynając od podanego miejsca. */
fun appendTo(f: File, offset: Long): RandomAccessFile = RandomAccessFile(f, "rw").also { it.setLength(offset); it.seek(offset) }
