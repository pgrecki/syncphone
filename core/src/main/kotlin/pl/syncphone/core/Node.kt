package pl.syncphone.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.builtins.ListSerializer
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLSocket

/** Plik do wysłania; na Androidzie może pochodzić z innej aplikacji. */
interface Source { val name: String; val size: Long; val mtime: Long; fun open(): InputStream }
class FileSource(val file: File, override val name: String = file.name) : Source {
    override val size get() = file.length()
    override val mtime get() = file.lastModified()
    override fun open(): InputStream = file.inputStream()
}

data class Invite(val id: String, val name: String, val kind: Kind, val hosts: List<String>, val port: Int, val token: String, val folder: String?) {
    fun encode() = "syncphone:1?i=$id&n=${URLEncoder.encode(name, "UTF-8")}&k=$kind&a=${hosts.joinToString(",")}&p=$port&t=$token" + (folder?.let { "&f=$it" } ?: "")
    companion object {
        fun parse(s: String): Invite? = try {
            if (!s.startsWith("syncphone:1?")) null else {
                val q = s.substringAfter('?').split('&').associate { it.substringBefore('=') to it.substringAfter('=') }
                Invite(q.getValue("i"), URLDecoder.decode(q.getValue("n"), "UTF-8"), Kind.valueOf(q.getValue("k")), q.getValue("a").split(','), q.getValue("p").toInt(), q.getValue("t"), q["f"])
            }
        } catch (_: Exception) { null }
    }
}

/** Jedno urządzenie: tożsamość, sparowane urządzenia, foldery i praca w tle. */
class Node(
    private val dir: File,
    private val env: Env,
    private val wantedPort: Int = DEFAULT_PORT,
    private val discover: Boolean = true,
    /** Jak często zaglądać do sparowanych urządzeń. */
    @Volatile var tickMs: Long = 15_000,
    /** Jak często sprawdzać, czy w folderach coś się zmieniło. */
    @Volatile var pollMs: Long = 5_000,
    /** Tylko do testów zgodności z inną biblioteką TLS. */
    tls: java.security.Provider? = null,
) : Closeable {
    private val identity = Identity.loadOrCreate(dir, tls)
    val id get() = identity.id
    private val configFile = File(dir, "config.json")
    private val recentFile = File(dir, "recent.json")
    private val indexDir = File(dir, "index").apply { mkdirs() }

    private val state = MutableStateFlow(NodeState(load(), recent = loadRecent()))
    val flow: StateFlow<NodeState> = state.asStateFlow()
    val config get() = state.value.config

    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "syncphone").apply { isDaemon = true } }
    private val stores = ConcurrentHashMap<String, FolderStore>()
    private val locks = ConcurrentHashMap<String, Semaphore>()
    private val holders = ConcurrentHashMap<String, Pair<String, Conn>>()
    private val dirty = ConcurrentHashMap.newKeySet<Pair<String, String>>()
    private val busyPeers = ConcurrentHashMap.newKeySet<String>()
    private val retryAt = ConcurrentHashMap<Pair<String, String>, Long>()
    private val failures = ConcurrentHashMap<Pair<String, String>, Int>()
    private val lastContact = ConcurrentHashMap<String, Long>()
    private val lastHeard = ConcurrentHashMap<String, Long>()
    /** Do kiedy nie próbować ponownie połączenia z urządzeniem, które nie odbiera. */
    private val blocked = ConcurrentHashMap<String, Long>()
    private val prints = HashMap<String, Long>()
    private val tokens = ConcurrentHashMap<String, Pair<Long, String?>>()
    private val decisions = ConcurrentHashMap<String, CompletableFuture<Boolean>>()
    private var pairDecision: CompletableFuture<Boolean>? = null
    private val strangers = Semaphore(24)
    private val active = AtomicInteger()
    private val signal = Object()
    @Volatile private var kicked = false
    @Volatile private var closed = false
    @Volatile private var server: ServerSocket? = null
    @Volatile private var discovery: Discovery? = null
    @Volatile private var visible = false
    @Volatile private var cancelSending: Conn? = null
    val port get() = server?.localPort ?: 0

    val live = LiveHub(env, { f -> try { pool.execute(f) } catch (_: java.util.concurrent.RejectedExecutionException) {} },
        { pid -> peer(pid)?.takeIf { it.mine }?.let(::connect) ?: throw IOException(tr("Brak urządzenia", "The device is no longer paired")) }, { peer(it)?.name ?: "" }, { state.value.live[it] ?: LiveState() },
        { pid, f -> state.update { s -> val now = s.live[pid] ?: LiveState(); s.copy(live = s.live + (pid to f(now))) } })

    val automat = Automat(this, env)

    // ---- konfiguracja ----
    private fun load(): Config = try {
        json.decodeFromString(Config.serializer(), configFile.readText())
    } catch (e: Exception) {
        // Uszkodzonego pliku nie nadpisujemy po cichu.
        if (configFile.exists()) configFile.copyTo(File(dir, "config.uszkodzony.${System.currentTimeMillis()}.json"), true)
        Config(env.defaultName)
    }
    private fun loadRecent() = try { json.decodeFromString(ListSerializer(Received.serializer()), recentFile.readText()).filter { File(it.path).exists() } } catch (_: Exception) { emptyList() }

    @Synchronized
    internal fun edit(f: (Config) -> Config) {
        val now = config; val next = f(now)
        if (next == now) return
        writeAtomically(configFile) { it.write(json.encodeToString(Config.serializer(), next).toByteArray()) }
        state.update { it.copy(config = next) }
    }

    fun setName(v: String) = edit { it.copy(name = v.trim().take(40).ifEmpty { env.defaultName }) }
    fun setBackground(v: Boolean) = edit { it.copy(background = v) }
    fun setNotifications(v: Boolean) = edit { it.copy(notifications = v) }
    fun setOnlyCharging(v: Boolean) { edit { it.copy(onlyCharging = v) }; kick() }
    fun setNewFolderRoot(v: String?) = edit { it.copy(newFolderRoot = v?.trim()?.ifEmpty { null }) }
    fun setMirror(v: Boolean) = edit { it.copy(mirror = v) }
    fun setMirrorAway(v: Boolean) = edit { it.copy(mirrorAway = v) }
    fun setMirrorMuted(app: String, v: Boolean) = edit { it.copy(mirrorMuted = if (v) it.mirrorMuted + app else it.mirrorMuted - app) }
    fun setShowMirrored(v: Boolean) = edit { it.copy(showMirrored = v) }
    /** Zgoda na sterowanie tym komputerem z telefonu. */
    fun setController(pid: String, on: Boolean) { edit { it.copy(controllers = if (on) it.controllers + pid else it.controllers - pid, viewers = if (on) it.viewers else it.viewers - pid) }; if (!on) { live.want(pid, Feed.CONTROL, false); live.want(pid, Feed.DESKTOP, false) } }
    /** Zgoda na oglądanie tego ekranu; obejmuje sterowanie. */
    fun setViewer(pid: String) = edit { it.copy(controllers = it.controllers + pid, viewers = it.viewers + pid) }
    fun setViewToken(v: String?) = edit { it.copy(viewToken = v) }
    fun setControlToken(v: String?) = edit { it.copy(controlToken = v) }
    fun setNotes(v: Boolean) = edit { it.copy(notes = v) }
    fun setNoteApp(id: String, a: NoteApp) = edit { it.copy(noteApps = it.noteApps + (id to a)) }
    fun setNoteOthers(v: Boolean) = edit { it.copy(noteOthers = v) }
    fun setHideCodes(v: Boolean) = edit { it.copy(hideCodes = v) }
    fun setUiScale(v: Float) = edit { it.copy(uiScale = v.coerceIn(.7f, 2f)) }
    fun setTalk(address: String?) { edit { it.copy(talk = address) }; if (config.rules.talk != (address != null)) automat.set { it.copy(talk = address != null) } }
    fun setPaused(v: Boolean) { edit { it.copy(paused = v) }; if (!v) syncNow() }
    fun newFolderRoot() = config.newFolderRoot?.let(::File) ?: env.defaultRoot()

    fun peer(id: String) = config.peers.find { it.id == id }
    fun folder(id: String) = config.folders.find { it.id == id }
    private fun editPeer(id: String, f: (Peer) -> Peer) = edit { c -> c.copy(peers = c.peers.map { if (it.id == id) f(it) else it }) }
    private fun editFolder(id: String, f: (Folder) -> Folder) = edit { c -> c.copy(folders = c.folders.map { if (it.id == id) f(it) else it }) }
    private fun editShare(folder: String, peer: String, f: (Share) -> Share) =
        editFolder(folder) { x -> x.shares[peer]?.let { x.copy(shares = x.shares + (peer to f(it))) } ?: x }
    private fun status(folder: String, f: (FolderStatus) -> FolderStatus) =
        state.update { it.copy(status = it.status + (folder to f(it.status[folder] ?: FolderStatus()))) }

    private fun store(f: Folder) = stores.computeIfAbsent(f.id) { FolderStore(f.id, File(f.path), indexDir) }
    private fun lock(folder: String) = locks.computeIfAbsent(folder) { Semaphore(1) }

    // ---- życie ----
    fun start() {
        val s = ServerSocket()
        s.reuseAddress = true
        try { s.bind(InetSocketAddress(wantedPort)) } catch (e: IOException) { s.bind(InetSocketAddress(0)) }
        server = s
        pool.execute { acceptLoop(s) }
        if (discover) try {
            discovery = Discovery(id, { port }, { if (visible) config.name to env.kind else null }, ::found)
        } catch (_: Exception) {}
        for (f in config.folders) summarize(f)
        markAll()
        state.update { it.copy(running = true) }
        pool.execute { while (!closed) { try { automat.tick(); Thread.sleep(minOf(if (env.kind == Kind.PHONE) 10_000L else 2000L, tickMs)) } catch (_: InterruptedException) { break } catch (e: Exception) { env.log("reguły: $e") } } }
        pool.execute(::tickLoop)
        pool.execute(::watchLoop)
        pool.execute { while (!closed) { try { live.tick(); Thread.sleep(1000) } catch (_: InterruptedException) { break } catch (e: Exception) { env.log("na żywo: $e") } } }
    }

    override fun close() {
        live.closeAll()
        closed = true
        try { server?.close() } catch (_: IOException) {}
        discovery?.close()
        holders.values.forEach { it.second.close() }
        kick(); pool.shutdownNow()
        state.update { it.copy(running = false, online = emptySet()) }
    }

    /** Trwa kopiowanie albo sprawdzanie plików. */
    fun isWorking() = active.get() > 0

    private fun kick() { synchronized(signal) { kicked = true; signal.notifyAll() } }

    fun syncNow() { blocked.clear(); retryAt.clear(); failures.clear(); lastContact.clear(); synchronized(prints) { prints.clear() }; markAll(); kick() }

    /** System zgłosił zmianę plików: sprawdź foldery bez czekania na kolej. */
    fun poke() { poked = true }
    @Volatile private var poked = false

    /** Zmieniła się sieć albo minął czas: sprawdź, kto jest w pobliżu. */
    fun recheck() { lastContact.clear(); blocked.clear(); retryAt.clear(); poke(); kick() }

    /** Pyta urządzenia od razu, co u nich: bateria, dzwonek i czy są w sieci. */
    fun glance() { lastContact.clear(); kick() }

    private fun markAll(peer: String? = null) {
        for (f in config.folders) for (p in f.shares.keys) if (peer == null || p == peer) dirty.add(f.id to p)
    }

    private fun tickLoop() {
        var lastWho = 0L; var lastPurge = 0L; var lastFull = System.currentTimeMillis()
        while (!closed) {
            try {
                val now = System.currentTimeMillis()
                val offline = config.peers.any { it.id !in state.value.online }
                if ((offline || visible) && now - lastWho > (if (visible) 3000 else tickMs * 2)) { lastWho = now; discovery?.who() }
                if (now - lastPurge > 6 * 3600_000L) { lastPurge = now; config.folders.forEach { try { store(it).purge() } catch (_: Exception) {} } }
                if (now - lastFull > 15 * 60_000L) { lastFull = now; markAll() }
                for (p in config.peers) {
                    val online = p.id in state.value.online
                    val due = now - (lastContact[p.id] ?: 0) >= if (online) tickMs else tickMs * 2
                    val work = online && dirty.any { it.second == p.id && ready(it, now) }
                    if ((due || work && (blocked[p.id] ?: 0) <= now) && busyPeers.add(p.id)) pool.execute { try { visit(p.id) } finally { busyPeers.remove(p.id) } }
                }
                for ((fid, s) in state.value.status) if (s.progress != null) lock(fid).let { l -> if (l.tryAcquire()) try { settle(fid) } finally { l.release() } }
                sendNotices()
            } catch (_: Exception) {}
            synchronized(signal) { if (!kicked) signal.wait(if (tickMs >= 60_000) 5000L else minOf(1000L, tickMs)); kicked = false }
        }
    }

    /** Czy tę parę folder–urządzenie warto teraz synchronizować. */
    private fun ready(key: Pair<String, String>, now: Long): Boolean {
        val s = folder(key.first)?.shares?.get(key.second)
        if (s == null || s.ended) { dirty.remove(key); return false }
        return (retryAt[key] ?: 0) <= now && runnable(key.first) && (folder(key.first)?.manual != true || key in asked)
    }

    /** Foldery bez automatu, które użytkownik właśnie kazał zsynchronizować. */
    private val asked = ConcurrentHashMap.newKeySet<Pair<String, String>>()
    fun syncFolder(fid: String) { for (p in folder(fid)?.shares?.keys ?: return) { val k = fid to p; asked += k; dirty += k; retryAt.remove(k); blocked.remove(p); lastContact.remove(p) }; kick() }

    private fun runnable(folder: String): Boolean {
        val f = folder(folder) ?: return false
        return !config.paused && (!(f.onlyCharging || config.onlyCharging) || env.charging())
    }

    /** Zauważa zmiany w folderach; im większy folder, tym rzadziej zagląda. */
    private fun watchLoop() {
        val next = HashMap<String, Long>(); val pending = HashMap<String, Long>()
        while (!closed) {
            for (f in config.folders) {
                val now = System.currentTimeMillis()
                if ((next[f.id] ?: 0) > now) continue
                try {
                    val print = store(f).fingerprint()
                    val cost = System.currentTimeMillis() - now
                    val before = synchronized(prints) { prints[f.id] }
                    if (before != null && before != print && pending[f.id] != print) {
                        // Poczekaj, aż plik przestanie rosnąć.
                        pending[f.id] = print; next[f.id] = now + minOf(1500, pollMs); continue
                    }
                    if (before != print) {
                        synchronized(prints) { prints[f.id] = print }; pending.remove(f.id)
                        // Także za pierwszym razem: plik mógł się pojawić tuż przed pierwszym spojrzeniem.
                        f.shares.keys.forEach { dirty.add(f.id to it); if (before != null) retryAt.remove(f.id to it) }
                        kick()
                    }
                    next[f.id] = System.currentTimeMillis() + maxOf(pollMs, cost * 30)
                } catch (_: Exception) { next[f.id] = now + pollMs * 3 }
            }
            if (poked) { poked = false; next.clear() }
            try { Thread.sleep((pollMs / 10).coerceIn(50, 5000)) } catch (_: InterruptedException) { return }
        }
    }

    // ---- znajdowanie się w sieci ----
    /** Czy to urządzenie ma być widoczne na liście „w tej sieci”. */
    fun setVisible(v: Boolean) { visible = v; if (!v) state.update { it.copy(nearby = emptyList()) }; kick() }

    private fun found(pid: String, host: String, port: Int, name: String?, kind: Kind?) {
        val p = peer(pid)
        if (p != null) {
            if ((p.host != host || p.port != port) && pid !in state.value.online) editPeer(pid) { it.copy(host = host, port = port) }
            if (pid !in state.value.online) { lastContact.remove(pid); kick() }
        } else if (visible && name != null && kind != null) {
            val n = Nearby(pid, name, kind, host, port)
            state.update { s -> s.copy(nearby = (s.nearby.filter { it.id != pid } + n).takeLast(20).sortedBy { it.name }) }
        }
    }

    private fun connect(p: Peer): Conn {
        val c = Conn.open(identity, p.host ?: throw IOException("Nie znam adresu"), p.port)
        if (c.peerId != p.id) { c.close(); throw IOException(tr("Pod tym adresem jest inne urządzenie", "A different device is at this address")) }
        c.limit = PEER_LIMIT
        return c
    }

    private fun seen(pid: String, name: String?, host: String?, port: Int) {
        val now = System.currentTimeMillis()
        lastContact[pid] = now
        val p = peer(pid) ?: return; val away = now - p.lastSeen
        val clean = name?.trim()?.take(40)?.ifEmpty { null } ?: p.name
        if (p.name != clean || host != null && p.host != host || port != 0 && p.port != port || now - p.lastSeen > 60_000)
            editPeer(pid) { it.copy(name = clean, host = host ?: it.host, port = if (port != 0) port else it.port, lastSeen = now) }
        var fresh = false
        state.update { s -> fresh = pid !in s.online; s.copy(online = s.online + pid) }
        if (fresh) { automat.back(p, away); flushMirror(pid); markAll(pid); retryAt.keys.removeAll { it.second == pid }; kick() }
    }

    private fun gone(pid: String) { state.update { it.copy(online = it.online - pid) } }

    private fun visit(pid: String) {
        if (closed) return
        val p = peer(pid) ?: return
        lastContact[pid] = System.currentTimeMillis()
        val c = try { connect(p) } catch (e: Exception) {
            // Nie możemy się dodzwonić, ale druga strona dzwoni do nas: nadal jest w sieci.
            blocked[pid] = System.currentTimeMillis() + tickMs
            if (System.currentTimeMillis() - (lastHeard[pid] ?: 0) > tickMs * 3) gone(pid)
            return
        }
        try {
            c.use {
                c.timeout = 15_000
                val r = c.ask(Msg("ping", name = config.name, port = port, battery = env.battery(), quiet = env.quietNow().takeIf { p.mine }, rev = config.rules.rev, app = env.app.takeIf { p.mine }, apk = apkFor(p, null)))
                seen(pid, r.name, null, 0); charge(pid, r.battery); hushed(p, r.quiet); versions(p, r)
                if (p.mine && r.rev >= 0 && r.rev != config.rules.rev) try { if (r.rev < config.rules.rev) c.ask(Msg("rules", rules = config.rules)) else c.ask(Msg("rules")).rules?.let { automat.adopt(it, pid) } } catch (_: Refused) {}
                // Druga strona ma zmiany, a zapora może nie pozwalać jej połączyć się z nami.
                if (r.count > 0) markAll(pid)
                r.offer?.let { o -> val ok = try { takeOffer(p, o, r.path); true } catch (_: Refused) { false }; c.ask(Msg("took", folder = o.folderId, mine = ok)) }
                deliverOffers(c, pid)
            }
        } catch (e: Refused) {
            if (e.code == "unpaired" && settled(pid)) { forgetPeer(pid); env.notify(p.name, tr("Urządzenie zostało rozłączone", "The device was disconnected")) } else gone(pid)
            return
        } catch (e: Exception) { gone(pid); return }
        val now = System.currentTimeMillis()
        for (f in config.folders) {
            val s = f.shares[pid] ?: continue
            val key = f.id to pid
            if (!s.delivered || key !in dirty || !ready(key, now)) continue
            syncOne(f.id, pid)
        }
    }

    // ---- synchronizacja: strona prowadząca ----
    private fun syncOne(fid: String, pid: String) {
        val key = fid to pid
        dirty.remove(key)
        fun later(ms: Long) { dirty.add(key); retryAt[key] = System.currentTimeMillis() + ms }
        val lock = lock(fid)
        if (!lock.tryAcquire(300, TimeUnit.MILLISECONDS)) { later(700); return }
        active.incrementAndGet()
        try {
            val again = runSync(fid, pid)
            failures.remove(key); retryAt.remove(key)
            if (again) dirty.add(key) else asked.remove(key)
            if (config.paused) trips[key]?.at = 0 else trips.remove(key)
        } catch (e: Refused) {
            env.log("synchronizacja odrzucona: ${e.code}")
            if (e.code != "busy") trips[key]?.at = 0
            when (e.code) {
                // Obie strony zaczęły naraz: jedna ustępuje na dłużej.
                "busy" -> later(if (id < pid) 300L + random.nextInt(300) else 1500L + random.nextInt(1000))
                "paused" -> later(60_000)
                "unknown" -> { editShare(fid, pid) { it.copy(accepted = false) }; later(60_000) }
                "ended" -> editShare(fid, pid) { it.copy(ended = true) }
                "unpaired" -> if (settled(pid)) forgetPeer(pid) else gone(pid)
                else -> { fail(fid, key, explain(e.code)); later(backoff(key)) }
            }
        } catch (e: SyncException) { trips.remove(key); fail(fid, key, e.message); later(backoff(key)) }
        catch (e: Exception) { env.log("synchronizacja przerwana: $e"); later(backoff(key)) }
        finally {
            settle(fid) { it.copy(scanning = false) }
            lock.release(); active.decrementAndGet()
            folder(fid)?.let(::summarize)
            kick()
        }
    }

    private fun backoff(key: Pair<String, String>): Long {
        val n = failures.merge(key, 1, Int::plus)!!
        return minOf(60_000L, 1000L shl minOf(n, 6))
    }
    private fun fail(fid: String, key: Pair<String, String>, text: String?) = status(fid) { it.copy(error = text) }

    private fun explain(code: String) = when (code) {
        "gone" -> tr("Folder na drugim urządzeniu jest niedostępny", "The folder on the other device is unavailable")
        "space" -> tr("Na drugim urządzeniu brakuje miejsca", "The other device is out of space")
        else -> tr("Druga strona nie mogła zapisać zmian", "The other device couldn't save the changes")
    }

    /** Zwraca true, gdy od razu potrzebny jest następny przebieg. */
    private fun runSync(fid: String, pid: String): Boolean {
        val f = folder(fid) ?: return false
        val share = f.shares[pid] ?: return false
        val p = peer(pid) ?: return false
        val store = store(f)
        status(fid) { it.copy(scanning = true) }
        val local = store.scan()
        connect(p).use { c ->
            val r = c.ask(Msg("begin", folder = fid, hash = store.baseDigest(pid), path = f.path.takeIf { p.mine }))
            place(fid, pid, r.path)
            val mode = meet(share.mode, r.mode ?: throw IOException("Brak kierunku")) ?: throw SyncException(tr("Każde urządzenie ma ustawiony inny kierunek", "Each device is set to a different sync direction"))
            val keep = share.keepDeleted || r.keep
            if (!share.accepted) editShare(fid, pid) { it.copy(accepted = true) }
            r.bases?.let { store.intersectBase(pid, it) }
            val remote = (r.entries ?: emptyList()).associateBy { it.p }
            val ops = plan(mode, keep, local, remote, store.base(pid))
            status(fid) { it.copy(scanning = false, error = null) }

            val work = ops.filter { it !is Op.SetBase }
            val bytes = work.sumOf { o -> when (o) { is Op.Pull, is Op.PullKeepingLocal -> remote[o.path]!!.s; is Op.Push, is Op.PushKeepingRemote -> local[o.path]!!.s; else -> 0L } }
            val meter = Meter(bytes, work.size, mode != Mode.RECEIVE && work.any { it is Op.Push }, trip = trip(fid, pid)) { m -> status(fid) { it.copy(progress = m) } }
            val byHash = HashMap<String, String>(); local.values.forEach { byHash[it.h] = it.p }
            val done = ArrayList<BaseChange>(); val notes = ArrayList<ConflictNote>(); val failed = ArrayList<String>()
            var again = false; var retry = false
            fun size(o: Op) = when (o) { is Op.Pull, is Op.PullKeepingLocal -> remote[o.path]!!.s; is Op.Push, is Op.PushKeepingRemote -> local[o.path]!!.s; else -> 0L }
            fun mark(path: String, h: String?) { store.setBase(pid, path, h); done += BaseChange(path, h) }
            try {
                for (op in ops) {
                    if (closed || config.paused) break
                    if (folder(fid)?.shares?.get(pid)?.mode != share.mode) { again = true; break }
                    try {
                        when (op) {
                            is Op.SetBase -> mark(op.path, op.hash)
                            is Op.DeleteLocal -> { store.toTrash(op.path, op.expectLocal); env.fileChanged(store.resolve(op.path)); mark(op.path, null) }
                            is Op.DeleteRemote -> { c.ask(Msg("del", path = op.path, expect = op.expectRemote)); mark(op.path, null) }
                            is Op.Pull -> { pull(c, store, remote[op.path]!!, op.expectLocal, null, byHash, meter); mark(op.path, remote[op.path]!!.h); received(store, op.path, p) }
                            is Op.PullKeepingLocal -> {
                                val kept = pull(c, store, remote[op.path]!!, op.expectLocal, config.name, byHash, meter)
                                mark(op.path, remote[op.path]!!.h)
                                if (kept != null) { val n = ConflictNote(fid, op.path, kept, p.name); notes += n; note(n) }
                                again = true
                            }
                            is Op.Push -> { push(c, store, local[op.path]!!, op.expectRemote, false, meter); mark(op.path, local[op.path]!!.h); received(store.resolve(op.path), p, true) }
                            is Op.PushKeepingRemote -> {
                                val kept = push(c, store, local[op.path]!!, op.expectRemote, true, meter)
                                mark(op.path, local[op.path]!!.h)
                                if (kept != null && mode == Mode.BOTH) note(ConflictNote(fid, op.path, kept, p.name))
                                again = true
                            }
                        }
                    } catch (e: Refused) {
                        when (e.code) { "changed", "hash" -> retry = true; "space", "gone", "ended" -> throw e; else -> failed += op.path }
                    } catch (e: LocalFileException) { failed += op.path }
                    if (op !is Op.SetBase) meter.file(size(op))
                }
                c.ask(Msg("commit", bases = done, notes = notes.takeIf { mode == Mode.BOTH && it.isNotEmpty() }))
            } finally { store.flush(pid) }
            status(fid) { it.copy(failed = failed, lastSync = it.lastSync + (pid to System.currentTimeMillis())) }
            if (retry) Thread.sleep(200)
            return again || retry
        }
    }

    private fun meet(a: Mode, b: Mode): Mode? = when { a == b -> a; a == Mode.BOTH -> b; b == Mode.BOTH -> a; else -> null }

    private class LocalFileException(e: Exception) : Exception(e)
    private inline fun <T> onDisk(f: () -> T): T = try { f() } catch (e: Refused) { throw e } catch (e: SyncException) { throw e } catch (e: Exception) { throw LocalFileException(e) }

    private fun needSpace(where: File, bytes: Long) { if (where.usableSpace in 1 until bytes + 20_000_000) throw SyncException(tr("Brakuje miejsca na tym urządzeniu", "This device is out of space")) }

    private fun seed(store: FolderStore, hash: String, size: Long, byHash: Map<String, String>): File {
        val part = store.part(hash)
        // Ten sam plik pod inną nazwą (np. po przeniesieniu) kopiujemy z dysku zamiast z sieci.
        val twin = byHash[hash]?.let { try { store.resolve(it) } catch (_: Refused) { null } }
        if (twin != null && twin.isFile && twin.length() == size && part.length() != size) twin.copyTo(part, true)
        if (part.length() > size) part.delete()
        return part
    }

    private fun pull(c: Conn, store: FolderStore, e: Entry, expect: String?, keepAs: String?, byHash: Map<String, String>, meter: Meter): String? {
        store.requireAvailable()
        store.resolve(e.p)
        val part = onDisk { seed(store, e.h, e.s, byHash) }
        needSpace(store.root, e.s - part.length())
        var offset = part.length()
        val md = onDisk { if (offset > 0) hashFile(part) else sha256() }
        meter.bytes(offset)
        if (offset < e.s) {
            val r = c.ask(Msg("get", path = e.p, hash = e.h, offset = offset, run = meter.run))
            if (r.body != e.s - offset) throw IOException("Zła długość pliku")
            appendTo(part, offset).use { out -> c.body(r.body) { b, n -> out.write(b, 0, n); md.update(b, 0, n); meter.bytes(n.toLong()) } }
        } else if (offset == 0L) part.createNewFile()
        if (md.digest().hex() != e.h) { part.delete(); throw Refused("hash") }
        return onDisk { store.install(part, e.p, e.h, e.m, expect, keepAs) }.also { env.fileChanged(store.resolve(e.p)) }
    }

    private fun push(c: Conn, store: FolderStore, e: Entry, expect: String?, keep: Boolean, meter: Meter): String? {
        val file = store.resolve(e.p)
        if (store.current(e.p) != e.h) throw Refused("changed")
        val go = c.ask(Msg("put", path = e.p, hash = e.h, size = e.s, mtime = e.m, expect = expect, keep = keep, run = meter.run))
        if (go.offset !in 0..e.s) throw IOException("Złe miejsce wznowienia")
        meter.bytes(go.offset)
        openAt(file, go.offset).use { c.send(Msg("data", body = e.s - go.offset), it) { n -> meter.bytes(n.toLong()) } }
        return c.reply().text
    }

    private fun note(n: ConflictNote) = edit { c -> c.copy(conflicts = (c.conflicts.filter { it.folderId != n.folderId || it.copy != n.copy } + n).takeLast(200)) }

    private fun place(fid: String, pid: String, path: String?) { if (path != null && peer(pid)?.mine == true && folder(fid)?.shares?.get(pid)?.place != path) editShare(fid, pid) { it.copy(place = path.take(1000)) } }

    private fun received(store: FolderStore, path: String, from: Peer) = received(store.resolve(path), from)
    /** Zapamiętuje, co ostatnio przeszło; [sent] oznacza plik wysłany stąd. */
    @Synchronized private fun received(f: File, from: Peer, sent: Boolean = false) {
        if (!sent) automat.gotFile(from)
        val r = Received(f.path, from.name, System.currentTimeMillis(), sent, from.kind)
        state.update { s -> s.copy(recent = (listOf(r) + s.recent.filter { it.path != r.path }).take(80)) }
        try { writeAtomically(recentFile) { it.write(json.encodeToString(ListSerializer(Received.serializer()), state.value.recent).toByteArray()) } } catch (_: IOException) {}
    }

    /** Postęp całego przebiegu. [total] i [files] to praca, która została; to, co zrobiły wcześniejsze przebiegi, pamięta [trip]. */
    private class Meter(total: Long, files: Int, val sending: Boolean, val label: String = "", private val trip: Trip = Trip(), val show: (Progress) -> Unit) {
        private var all = trip.bytes + total; private var allFiles = trip.files + files
        /** Bajty pliku, który właśnie idzie. */
        private var part = 0L; private var last = 0L; private var from = trip.bytes; private val start = System.currentTimeMillis()
        val run get() = Run(trip.bytes, all, trip.files, allFiles)
        fun follow(r: Run) { if (all == trip.bytes && part == 0L && last == 0L) from = r.bytes; trip.bytes = r.bytes; trip.files = r.files; all = r.total; allFiles = r.of; part = 0 }
        fun bytes(n: Long) { part += n; update() }
        fun file(size: Long) { trip.bytes += size; trip.files++; part = 0; update() }
        private fun update() {
            val now = System.currentTimeMillis(); trip.at = now
            // Drobna zmiana przechodzi w mgnieniu oka, więc nie ma po co mrugać paskiem.
            if (now - last < 150 || trip.top == 0f && now - start < 400) return
            last = now
            val sum = trip.bytes + part
            val x = (if (all > 0) sum.toFloat() / all else if (allFiles > 0) trip.files.toFloat() / allFiles else 1f).coerceIn(0f, 1f)
            // Pasek się nie cofa, chyba że naprawdę przybyło dużo pracy.
            if (x > trip.top || x < trip.top - .15f) trip.top = x
            val spent = now - start; val moved = sum - from
            val left = if (spent > 3000 && moved > 0 && all > sum) (all - sum) * spent / moved / 1000 else null
            show(Progress(label, trip.top, trip.files, allFiles, left, sending))
        }
    }

    /** Kopiowanie jednego folderu od początku do końca, także gdy po drodze zerwie się sieć i zaczyna się nowy przebieg. */
    private class Trip { @Volatile var bytes = 0L; @Volatile var files = 0; @Volatile var top = 0f; @Volatile var at = System.currentTimeMillis() }
    private val trips = ConcurrentHashMap<Pair<String, String>, Trip>()
    private fun trip(fid: String, pid: String): Trip = trips.compute(fid to pid) { _, t -> t?.takeIf { it.at == 0L || System.currentTimeMillis() - it.at < TRIP_LIFE } ?: Trip() }!!
    /** Po zerwaniu postęp zostaje chwilę na ekranie, bo zwykle zaraz idziemy dalej od tego samego miejsca. */
    private fun settle(fid: String, f: (FolderStatus) -> FolderStatus = { it }) {
        val wait = trips.any { (k, t) -> k.first == fid && System.currentTimeMillis() - t.at < TRIP_PAUSE }
        status(fid) { s -> f(if (wait) s else s.copy(progress = null)) }
    }

    private fun summarize(f: Folder) {
        val all = store(f).known()
        val covers = all.asSequence().filter { isMedia(it.p) }.sortedByDescending { it.m }.take(3).map { File(f.path, it.p).path }.toList()
        val shown = config.conflicts.filter { n -> n.folderId != f.id || File(f.path, n.original).exists() || File(f.path, n.copy).exists() }
        if (shown.size != config.conflicts.size) edit { it.copy(conflicts = shown) }
        status(f.id) { it.copy(files = all.size, bytes = all.sumOf { e -> e.s }, covers = covers) }
    }

    /** Pliki folderu, od najnowszych. */
    fun files(fid: String): List<Entry> = folder(fid)?.let { store(it).known().sortedByDescending { e -> e.m } } ?: emptyList()

    // ---- strona odpowiadająca ----
    private fun acceptLoop(s: ServerSocket) {
        while (!closed) {
            val plain = try { s.accept() } catch (e: IOException) { if (closed) return; Thread.sleep(50); continue }
            if (!Conn.isHome(plain.inetAddress) || !strangers.tryAcquire()) { plain.close(); continue }
            try { pool.execute { serve(plain) } } catch (_: Exception) { strangers.release(); plain.close() }
        }
    }

    private fun serve(plain: Socket) {
        var stranger = true
        fun known() { if (stranger) { stranger = false; strangers.release() } }
        try {
            plain.soTimeout = 10_000; plain.tcpNoDelay = true
            val ssl = identity.ssl.socketFactory.createSocket(plain, plain.inetAddress.hostAddress, plain.port, true) as SSLSocket
            ssl.useClientMode = false; ssl.needClientAuth = true; ssl.enabledProtocols = arrayOf("TLSv1.3")
            ssl.startHandshake()
            Conn(ssl).use { c ->
                val first = c.receive()
                when {
                    first.t == "pair" -> servePairByCode(c, first)
                    first.t == "meet" -> servePairNearby(c, first)
                    peer(c.peerId) == null -> c.send(Msg("err", err = "unpaired"))
                    else -> { known(); c.limit = PEER_LIMIT; c.timeout = 120_000; servePeer(c, first) }
                }
            }
        } catch (e: Exception) { env.log("połączenie zakończone: $e") } finally { known(); try { plain.close() } catch (_: IOException) {} }
    }

    private fun <T> waiting(c: Conn, f: () -> T): T {
        val job = CompletableFuture<T>()
        pool.execute { try { job.complete(f()) } catch (e: Throwable) { job.completeExceptionally(e) } }
        while (true) try { return job.get(5, TimeUnit.SECONDS) }
        catch (_: java.util.concurrent.TimeoutException) { c.send(Msg("wait")) }
        catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e }
    }

    private inner class Session(val f: Folder, val store: FolderStore, val pid: String) {
        val byHash = HashMap<String, String>()
        private var meter: Meter? = null
        /** Postęp całego przebiegu, który prowadzi druga strona. Starsza wersja go nie podaje. */
        fun meter(m: Msg, sending: Boolean): Meter? = m.run?.takeIf { it.total >= it.bytes && it.bytes >= 0 && it.of >= it.files && it.files >= 0 }?.let { r ->
            (meter ?: Meter(0, 0, sending, trip = trip(f.id, pid)) { p -> status(f.id) { it.copy(progress = p) } }.also { meter = it }).apply { follow(r) } }
        fun share() = folder(f.id)?.shares?.get(pid)?.takeIf { !it.ended } ?: throw Refused("ended")
        fun mayWrite() { if (share().mode == Mode.SEND) throw Refused("denied") }
        fun mayDelete() { val s = share(); if (s.mode == Mode.SEND || s.mode == Mode.RECEIVE && s.keepDeleted) throw Refused("denied") }
        fun mayRead() { if (share().mode == Mode.RECEIVE) throw Refused("denied") }
    }

    /** Tylko do testów: zrywa trwające przebiegi tak jak znikająca sieć. */
    internal fun dropConnections() { holders.values.forEach { it.second.close() } }

    private fun servePeer(c: Conn, first: Msg) {
        val pid = c.peerId
        var m = first
        var session: Session? = null
        var locked: Semaphore? = null
        try {
            while (!closed) {
                val p = peer(pid) ?: run { c.send(Msg("err", err = "unpaired")); return }
                try {
                    when (m.t) {
                        "ping" -> { lastHeard[pid] = System.currentTimeMillis(); val waiting = config.folders.find { it.shares[pid]?.let { s -> !s.delivered && !s.ended } == true }
                            c.send(Msg("pong", name = config.name, count = dirty.count { it.second == pid }, offer = waiting?.let { offerOf(it, pid) }, path = waiting?.shares?.get(pid)?.remotePath, battery = env.battery(), quiet = env.quietNow().takeIf { p.mine }, rev = if (p.mine) config.rules.rev else -1, app = env.app.takeIf { p.mine }, apk = apkFor(p, m.app))); seen(pid, m.name, c.address.hostAddress, m.port); charge(pid, m.battery); hushed(p, m.quiet); versions(p, m) }
                        "bye" -> { c.send(Msg("ok")); forgetPeer(pid); env.notify(p.name, tr("Urządzenie zostało rozłączone", "The device was disconnected")); return }
                        "offer" -> { val o = m.offer ?: throw Refused("bad"); takeOffer(p, o, m.path); c.send(Msg("ok")) }
                        "took" -> { val f = m.folder ?: throw Refused("bad"); editShare(f, pid) { if (m.mine) it.copy(delivered = true) else it.copy(ended = true) }; c.send(Msg("ok")) }
                        "end" -> { endFromPeer(pid, m.folder ?: throw Refused("bad")); c.send(Msg("ok")) }
                        "mode" -> { modeFromPeer(p, m.folder ?: throw Refused("bad"), m.mode ?: throw Refused("bad"), m.keep, m.manual); c.send(Msg("ok")) }
                        "suggest" -> { if (!p.mine) throw Refused("denied"); val s = waiting(c) { env.suggestions() }; c.send(Msg("ok", suggestions = s, path = newFolderRoot().path)) }
                        "clip" -> { if (!p.mine) throw Refused("denied"); env.setClipboard((m.text ?: "").take(1_000_000)); c.send(Msg("ok")); if (config.notifications) env.notify(p.name, tr("Tekst jest w schowku", "The text is in the clipboard")) }
                        "link" -> { val url = m.text ?: ""; if (!p.mine || !isLink(url)) throw Refused("denied"); env.openLink(p.name, url); c.send(Msg("ok")) }
                        "update" -> { if (!p.mine || env.app == null) throw Refused("denied"); c.send(Msg("ok")); go { try { update(pid) } catch (e: SyncException) { env.notify(tr("Nie zaktualizowano SyncPhone", "SyncPhone wasn't updated"), e.message ?: "") } } }
                        "apk" -> { if (!p.mine) throw Refused("denied"); val (v, f) = env.phoneApp(m.mine) ?: throw Refused("gone")
                            c.send(Msg("apk", apk = v, hash = sha(f), size = f.length(), body = f.length()), f.inputStream().buffered()) }
                        "ringstop" -> { if (!p.mine) throw Refused("denied"); env.stopRing(); c.send(Msg("ok")) }
                        "mute" -> { if (!p.mine || !env.setQuiet(m.mine)) throw Refused("denied"); c.send(Msg("ok", quiet = env.quietNow())) }
                        "ring" -> { if (!p.mine || !env.ring(p.name)) throw Refused("denied"); c.send(Msg("ok")) }
                        "note" -> { if (!p.mine) throw Refused("denied")
                            if (config.showMirrored) env.mirrored(p, DeskNote((m.name ?: "").take(80), (m.title ?: "").take(200), (m.text ?: "").take(2000), m.token?.take(300), m.acts.orEmpty().take(ACTS).map { it.take(LABEL) }, m.mine)); c.send(Msg("ok")) }
                        "notegone" -> { if (!p.mine) throw Refused("denied"); env.mirroredGone(p, m.token ?: throw Refused("bad")); c.send(Msg("ok")) }
                        // Nacisnąć można tylko to, co naprawdę trafiło na telefon.
                        "noteact" -> { val k = m.token ?: throw Refused("bad"); if (!p.mine || p.kind != Kind.PHONE || !config.mirror) throw Refused("denied")
                            if (synchronized(offered) { k !in offered } || !env.pressNote(k, m.count, m.text ?: "")) throw Refused("gone"); c.send(Msg("ok")) }
                        "pnote" -> { if (!p.mine) throw Refused("denied")
                            if (config.showMirrored) env.phoneNote(p, PhoneNote((m.token ?: throw Refused("bad")).take(300), (m.name ?: "").take(80), (m.title ?: "").take(200), (m.text ?: "").take(2000), m.mine, m.note)); c.send(Msg("ok")) }
                        "pgone" -> { if (!p.mine) throw Refused("denied"); env.phoneNoteGone(p, m.token ?: throw Refused("bad")); c.send(Msg("ok")) }
                        "panswer" -> { if (!p.mine || !config.notes) throw Refused("denied"); if (!env.answerNote(m.token ?: "", (m.text ?: "").take(4000))) throw Refused("gone"); c.send(Msg("ok")) }
                        "rules" -> { if (!p.mine) throw Refused("denied"); val r = m.rules; if (r != null) { automat.adopt(r, pid); c.send(Msg("ok")) } else c.send(Msg("ok", rules = config.rules)) }
                        "ev" -> { if (!p.mine) throw Refused("denied"); automat.heard(p, m); c.send(Msg("ok")) }
                        "did" -> { if (!p.mine) throw Refused("denied"); automat.did(m); c.send(Msg("ok")) }
                        "focus" -> { if (!p.mine) throw Refused("denied"); automat.focusFrom(m.mine, m.keep); c.send(Msg("ok")) }
                        "call" -> { if (!p.mine || env.kind != Kind.COMPUTER || !config.rules.call) throw Refused("denied"); val st = CallState.entries.find { it.name == m.name } ?: throw Refused("bad")
                            env.call(p, PhoneCall(st, m.title?.take(100)?.ifBlank { null }, m.mine, m.keep)); c.send(Msg("ok")) }
                        "callact" -> { if (!p.mine || !config.rules.call) throw Refused("denied"); when (env.callAct(m.name ?: "", m.text?.take(600))) { null -> throw Refused("gone"); false -> throw Refused("denied"); true -> c.send(Msg("ok")) } }
                        "who", "people" -> { if (!p.mine || p.kind != Kind.COMPUTER || !config.rules.talk) throw Refused("denied"); val q = m.text?.trim()?.take(60).orEmpty(); if (q.isEmpty()) throw Refused("bad")
                            c.send(if (m.t == "who") Msg("ok", title = env.who(q)) else Msg("ok", people = (env.people(q) ?: throw Refused("denied")).take(PEOPLE))) }
                        "near" -> { if (!p.mine) throw Refused("denied"); if (m.mine) env.measuring(p, true); c.send(Msg("ok", text = env.near(p).first.name)) }
                        "mark" -> { if (!p.mine) throw Refused("denied"); val s = env.near(p).second ?: throw Refused("gone"); edit { it.copy(lockLevel = s + 1) }; env.measuring(p, false); c.send(Msg("ok")) }
                        "silent" -> { if (!p.mine) throw Refused("denied"); env.beaconSilent(p); c.send(Msg("ok")) }
                        "live" -> { if (!p.mine) throw Refused("denied"); live.serve(c, id); return }
                        "send" -> takeFiles(c, p, m)
                        "begin" -> {
                            if (session != null) throw Refused("bad")
                            // Prośba jeszcze czeka na przyjęcie, także po wcześniejszym zakończeniu.
                            if (config.offers.any { it.folderId == m.folder && it.from == pid }) throw Refused("unknown")
                            val f = folder(m.folder ?: "") ?: throw Refused("unknown")
                            val s = f.shares[pid] ?: throw Refused("ended")
                            if (s.ended) throw Refused("ended")
                            if (!runnable(f.id)) throw Refused("paused")
                            // Zerwane połączenie z tego samego urządzenia nie może blokować nowego.
                            holders[f.id]?.let { if (it.first == pid) it.second.close() }
                            val l = lock(f.id)
                            if (!l.tryAcquire(600, TimeUnit.MILLISECONDS)) throw Refused("busy")
                            locked = l; active.incrementAndGet(); holders[f.id] = pid to c
                            val st = store(f); val x = Session(f, st, pid)
                            val entries = try { waiting(c) { st.scan() } } catch (e: SyncException) { throw Refused("gone") }
                            entries.values.forEach { x.byHash[it.h] = it.p }
                            session = x
                            if (!s.accepted) editShare(f.id, pid) { it.copy(accepted = true, delivered = true) }
                            val same = m.hash == st.baseDigest(pid)
                            // Kto tylko wysyła, nie musi widzieć, co odbiorca trzyma obok.
                            c.send(Msg("list", entries = entries.values.toList(), mode = s.mode.mirrored(), keep = s.keepDeleted,
                                path = f.path.takeIf { p.mine }, bases = if (same) null else st.base(pid).map { BaseChange(it.key, it.value) }))
                            place(f.id, pid, m.path)
                            seen(pid, null, null, 0)
                        }
                        "get" -> serveGet(c, session ?: throw Refused("bad"), m)
                        "put" -> servePut(c, session ?: throw Refused("bad"), m, p)
                        "del" -> {
                            val x = session ?: throw Refused("bad"); x.mayDelete()
                            val path = m.path ?: throw Refused("bad")
                            x.store.requireAvailable(); x.store.toTrash(path, m.expect ?: throw Refused("bad")); x.store.setBase(pid, path, null)
                            env.fileChanged(x.store.resolve(path)); c.send(Msg("ok"))
                        }
                        "commit" -> {
                            val x = session ?: throw Refused("bad")
                            m.bases?.forEach { b -> if (b.h == null || b.h.matches(HASH)) x.store.setBase(pid, b.p, b.h) }
                            x.store.flush(pid); trips.remove(x.f.id to pid)
                            m.notes?.take(200)?.forEach { note(it.copy(folderId = x.f.id, otherName = p.name)) }
                            status(x.f.id) { it.copy(error = null, lastSync = it.lastSync + (pid to System.currentTimeMillis())) }
                            c.send(Msg("ok"))
                        }
                        else -> throw Refused("bad")
                    }
                } catch (e: Refused) { env.log("odmowa dla ${m.t}: ${e.code}"); c.send(Msg("err", err = e.code)) }
                catch (e: SyncException) { c.send(Msg("err", err = "gone")) }
                m = c.receive()
            }
        } finally {
            locked?.let {
                val x = session
                if (x != null) try { if (x.store.available()) x.store.flush(pid) } catch (_: Exception) {}
                (x?.f?.id ?: holders.entries.find { h -> h.value.second === c }?.key)?.let { fid ->
                    holders.computeIfPresent(fid) { _, v -> if (v.second === c) null else v }
                    settle(fid)
                }
                it.release(); active.decrementAndGet()
                x?.let { s -> folder(s.f.id)?.let(::summarize) }
            }
        }
    }

    private fun serveGet(c: Conn, x: Session, m: Msg) {
        x.mayRead()
        val path = m.path ?: throw Refused("bad")
        val f = x.store.resolve(path)
        if (x.store.current(path) != m.hash) throw Refused("changed")
        val size = f.length()
        if (m.offset !in 0..size) throw Refused("bad")
        val input = try { openAt(f, m.offset) } catch (_: IOException) { throw Refused("changed") }
        val meter = x.meter(m, true); meter?.bytes(m.offset)
        input.use { c.send(Msg("data", body = size - m.offset), it) { n -> meter?.bytes(n.toLong()) } }
        meter?.file(size)
        peer(x.pid)?.let { received(f, it, true) }
    }

    private fun servePut(c: Conn, x: Session, m: Msg, p: Peer) {
        x.mayWrite()
        val path = m.path ?: throw Refused("bad"); val hash = m.hash ?: throw Refused("bad")
        x.store.requireAvailable()
        if (m.size < 0) throw Refused("bad")
        val now = try { x.store.current(path) } catch (_: IOException) { throw Refused("io") }
        if (now != m.expect && now != hash) throw Refused("changed")
        // Sam odbiorca pilnuje, by nie nadpisać czegoś, czego nadawca nigdy nie widział.
        val keep = m.keep || now != null && now != hash && x.store.base(x.pid)[path] != now
        val part = try { seed(x.store, hash, m.size, x.byHash) } catch (_: IOException) { throw Refused("io") }
        if (x.store.root.usableSpace in 1 until m.size - part.length() + 20_000_000) throw Refused("space")
        val offset = part.length()
        val md = if (offset > 0) hashFile(part) else sha256()
        val meter = x.meter(m, false); meter?.bytes(offset)
        receiveBody(c, part, offset, m.size, md, meter)
        if (md.digest().hex() != hash) { part.delete(); throw Refused("hash") }
        x.mayWrite()
        val kept = try { x.store.install(part, path, hash, m.mtime, now, if (keep && now != hash) config.name else null) }
            catch (_: IOException) { throw Refused("io") }
        x.store.setBase(x.pid, path, hash)
        if (kept != null) note(ConflictNote(x.f.id, path, kept, p.name))
        env.fileChanged(x.store.resolve(path)); received(x.store, path, p); meter?.file(m.size)
        c.send(Msg("ok", text = kept))
    }

    private fun receiveBody(c: Conn, part: File, offset: Long, size: Long, md: MessageDigest, meter: Meter?) {
        val out = try { appendTo(part, offset) } catch (_: IOException) { throw Refused("io") }
        out.use {
            c.send(Msg("go", offset = offset))
            val d = c.receive()
            if (d.t != "data" || d.body != size - offset) throw IOException("Zła długość pliku")
            var broken = false
            c.body(d.body) { b, n -> if (!broken) try { out.write(b, 0, n); md.update(b, 0, n) } catch (_: IOException) { broken = true }; meter?.bytes(n.toLong()) }
            if (broken) throw Refused("space")
        }
    }

    // ---- foldery i udostępnianie ----
    private fun checkPath(path: File, except: String? = null): Folder? {
        val a = path.canonicalFile
        for (f in config.folders) {
            if (f.id == except) continue
            val b = File(f.path).canonicalFile
            if (a == b) return f
            if (a.startsWith(b) || b.startsWith(a)) throw Overlap(tr("Ten folder nakłada się na „${f.name}”", "This folder overlaps with “${f.name}”"))
        }
        return null
    }

    /** Nowy wspólny folder na tym urządzeniu; peers mówi, komu i w którą stronę (z mojej perspektywy). */
    fun addFolder(name: String, path: File, peers: Map<String, Share>, onlyCharging: Boolean = false): String {
        val existing = checkPath(path)
        if (existing != null) { peers.forEach { (p, s) -> share(existing.id, p, s.mode, s.keepDeleted, s.remotePath) }; return existing.id }
        val f = Folder(UUID.randomUUID().toString(), name.trim().take(80).ifEmpty { path.name }, path.absolutePath, peers, onlyCharging)
        store(f).claim()
        edit { it.copy(folders = it.folders + f) }
        peers.keys.forEach { dirty.add(f.id to it); lastContact.remove(it) }
        pool.execute { try { store(f).scan(); summarize(f) } catch (_: Exception) {}; kick() }
        return f.id
    }

    fun share(fid: String, pid: String, mode: Mode, keepDeleted: Boolean = true, remotePath: String? = null) {
        val f = folder(fid) ?: return; val p = peer(pid) ?: return
        val old = f.shares[pid]
        if (old == null || old.ended) {
            store(f).forgetPeer(pid)
            editFolder(fid) { it.copy(shares = it.shares + (pid to Share(mode, keepDeleted, remotePath = remotePath))) }
            edit { c -> c.copy(outbox = c.outbox.filter { !(it.peer.id == pid && it.folder == fid) }) }
        } else if (old.mode != mode || old.keepDeleted != keepDeleted) {
            editShare(fid, pid) { it.copy(mode = mode, keepDeleted = keepDeleted) }
            if (old.delivered) notice(Notice(p, "mode", fid, mode.mirrored(), keepDeleted, System.currentTimeMillis(), f.manual))
        }
        dirty.add(fid to pid); retryAt.remove(fid to pid); lastContact.remove(pid); kick()
    }

    fun unshare(fid: String, pid: String) {
        val p = peer(pid) ?: return
        editFolder(fid) { it.copy(shares = it.shares - pid) }
        holders[fid]?.let { if (it.first == pid) it.second.close() }
        folder(fid)?.let { store(it).forgetPeer(pid) }
        notice(Notice(p, "end", fid, at = System.currentTimeMillis()))
    }

    /**
     * Automatyczny folder jest taki sam wszędzie: zmiany idą w obie strony od razu.
     * Bez automatu kierunek zostaje, ale pliki przechodzą dopiero na życzenie.
     */
    fun setAutomatic(fid: String, on: Boolean) {
        val f = folder(fid) ?: return
        editFolder(fid) { it.copy(manual = !on) }
        for ((pid, s) in f.shares) {
            val p = peer(pid) ?: continue
            if (!p.mine || s.ended) continue
            if (on && s.mode != Mode.BOTH) editShare(fid, pid) { it.copy(mode = Mode.BOTH) }
            val now = folder(fid)!!.shares[pid]!!
            if (s.delivered) notice(Notice(p, "mode", fid, now.mode.mirrored(), now.keepDeleted, System.currentTimeMillis(), !on))
            if (on) { dirty.add(fid to pid); retryAt.remove(fid to pid); lastContact.remove(pid) }
        }
        kick()
    }

    fun setFolderCharging(fid: String, v: Boolean) { editFolder(fid) { it.copy(onlyCharging = v) }; kick() }
    fun renameFolder(fid: String, name: String) = editFolder(fid) { it.copy(name = name.trim().take(80).ifEmpty { it.name }) }

    /** Przestaje synchronizować. Pliki zostają na miejscu. */
    fun removeFolder(fid: String) {
        val f = folder(fid) ?: return
        f.shares.forEach { (pid, s) -> if (!s.ended) unshare(fid, pid) }
        edit { c -> c.copy(folders = c.folders.filter { it.id != fid }, conflicts = c.conflicts.filter { it.folderId != fid }) }
        dirty.removeAll { it.first == fid }
        state.update { it.copy(status = it.status - fid) }
        stores.remove(fid)?.forget()
    }

    private fun offerOf(f: Folder, pid: String): Offer? {
        val s = f.shares[pid] ?: return null; val st = state.value.status[f.id]
        return Offer(f.id, f.name, pid, s.mode.mirrored(), s.keepDeleted, st?.files ?: 0, st?.bytes ?: 0)
    }

    private fun deliverOffers(c: Conn, pid: String) {
        for (f in config.folders) {
            val s = f.shares[pid] ?: continue
            if (s.delivered || s.ended) continue
            val o = offerOf(f, pid) ?: continue
            try {
                c.ask(Msg("offer", offer = o, path = s.remotePath))
                editShare(f.id, pid) { it.copy(delivered = true) }; dirty.add(f.id to pid)
            } catch (e: Refused) {
                if (e.code == "unpaired") throw e
                editShare(f.id, pid) { it.copy(ended = true) }
                status(f.id) { it.copy(error = if (e.code == "overlap") tr("Folder na drugim urządzeniu jest już synchronizowany", "The folder on the other device is already being synced") else tr("Drugie urządzenie nie może użyć tego folderu", "The other device can't use this folder")) }
            }
        }
    }

    private fun takeOffer(p: Peer, o: Offer, wanted: String?) {
        if (!o.folderId.matches(Regex("[0-9a-fA-F-]{36}"))) throw Refused("bad")
        val name = safeName(o.name)
        val have = folder(o.folderId)
        if (have != null) {
            // Znam już ten folder od kogoś innego albo wracamy po rozłączeniu: nikt obcy sam się nie dopisze.
            if (have.shares[p.id]?.ended == false) return
            if (!p.mine) {
                if (have.shares[p.id]?.fromPeer != true || o.mode == Mode.SEND) throw Refused("denied")
                edit { c -> c.copy(offers = c.offers.filter { it.folderId != o.folderId } + o.copy(name = name, from = p.id)) }
                return
            }
            store(have).forgetPeer(p.id)
            editFolder(have.id) { it.copy(shares = it.shares + (p.id to Share(o.mode, o.keepDeleted, delivered = true, accepted = true, fromPeer = true))) }
            dirty.add(have.id to p.id); kick(); return
        }
        val clean = o.copy(name = name, from = p.id)
        if (!p.mine) {
            if (o.mode == Mode.SEND) throw Refused("denied")
            if (config.offers.count { it.from == p.id } >= 20) throw Refused("denied")
            edit { c -> c.copy(offers = c.offers.filter { it.folderId != o.folderId } + clean) }
            if (config.notifications) env.notify(tr("${p.name} udostępnia Ci folder", "${p.name} is sharing a folder with you"), name)
            return
        }
        val target = if (wanted != null) allowed(wanted) ?: throw Refused("denied") else FolderStore.unique(newFolderRoot(), name)
        try { create(clean, p, target) } catch (e: SyncException) { throw Refused(if (e is Overlap) "overlap" else "denied") }
        if (config.notifications) env.notify(tr("Nowy wspólny folder", "New shared folder"), name)
    }

    /** Moje drugie urządzenie może wskazać folder tylko w zwykłych miejscach, nie w ukrytych ani systemowych. */
    private fun allowed(path: String): File? {
        val f = File(path).canonicalFile
        val root = env.allowedRoots().map { it.canonicalFile }.find { f.startsWith(it) && f != it } ?: return null
        return f.takeIf { it.relativeTo(root).invariantSeparatorsPath.split('/').none { s -> s.startsWith(".") } }
    }

    private fun create(o: Offer, p: Peer, target: File) {
        if (checkPath(target) != null) throw Overlap(tr("Ten folder nakłada się na inny wspólny folder", "This folder overlaps with another shared folder"))
        val f = Folder(o.folderId, o.name, target.absolutePath, mapOf(p.id to Share(o.mode, o.keepDeleted, delivered = true, accepted = true, fromPeer = true)))
        stores.remove(f.id); val st = store(f); st.forgetPeer(p.id); st.claim()
        edit { c -> c.copy(folders = c.folders + f, offers = c.offers.filter { it.folderId != o.folderId }) }
        dirty.add(f.id to p.id); lastContact.remove(p.id); kick()
    }

    fun acceptOffer(folderId: String, target: File? = null) {
        val o = config.offers.find { it.folderId == folderId } ?: return
        val p = peer(o.from) ?: return
        val have = folder(folderId)
        if (have == null) { create(o, p, target ?: suggestedPlace(o)); return }
        store(have).forgetPeer(p.id)
        editFolder(folderId) { it.copy(shares = it.shares + (p.id to Share(o.mode, o.keepDeleted, delivered = true, accepted = true, fromPeer = true))) }
        edit { c -> c.copy(offers = c.offers.filter { it.folderId != folderId }) }
        dirty.add(folderId to p.id); kick()
    }
    fun suggestedPlace(o: Offer) = FolderStore.unique(newFolderRoot(), o.name)
    fun declineOffer(folderId: String) {
        val o = config.offers.find { it.folderId == folderId } ?: return
        edit { c -> c.copy(offers = c.offers.filter { it.folderId != folderId }) }
        peer(o.from)?.let { notice(Notice(it, "end", folderId, at = System.currentTimeMillis())) }
    }

    private fun endFromPeer(pid: String, fid: String) {
        edit { c -> c.copy(offers = c.offers.filter { !(it.folderId == fid && it.from == pid) }) }
        editShare(fid, pid) { it.copy(ended = true) }
        val f = folder(fid) ?: return
        if (f.shares[pid]?.ended == true) store(f).forgetPeer(pid)
    }

    private fun modeFromPeer(p: Peer, fid: String, mode: Mode, keep: Boolean, manual: Boolean) {
        val s = folder(fid)?.shares?.get(p.id)
        if (s == null) { edit { c -> c.copy(offers = c.offers.map { if (it.folderId == fid && it.from == p.id && mode != Mode.SEND) it.copy(mode = mode, keepDeleted = keep) else it }) }; return }
        // Osoba, której coś udostępniam, nie może sama podnieść sobie uprawnień.
        if (!p.mine && (!s.fromPeer || mode == Mode.SEND)) throw Refused("denied")
        editShare(fid, p.id) { it.copy(mode = mode, keepDeleted = keep) }
        if (p.mine) editFolder(fid) { it.copy(manual = manual) }
        dirty.add(fid to p.id); kick()
    }

    private fun notice(n: Notice) { edit { c -> c.copy(outbox = c.outbox.filter { !(it.peer.id == n.peer.id && it.folder == n.folder && it.type == n.type) } + n) }; noticeAt.remove(n.peer.id); kick() }
    private val noticeAt = ConcurrentHashMap<String, Long>()
    private val noticing = ConcurrentHashMap.newKeySet<String>()

    private fun sendNotices() {
        val now = System.currentTimeMillis()
        val box = config.outbox
        if (box.any { now - it.at > 30 * 86_400_000L }) edit { c -> c.copy(outbox = c.outbox.filter { now - it.at <= 30 * 86_400_000L }) }
        for ((pid, list) in box.groupBy { it.peer.id }) {
            if ((noticeAt[pid] ?: 0) > now || !noticing.add(pid)) continue
            noticeAt[pid] = now + tickMs * 2
            pool.execute {
                try {
                    connect(peer(pid) ?: list.last().peer).use { c ->
                        for (n in list) {
                            try { c.ask(Msg(n.type, folder = n.folder, mode = n.mode, keep = n.keep, manual = n.manual)) } catch (_: Refused) {}
                            edit { x -> x.copy(outbox = x.outbox - n) }
                        }
                    }
                } catch (_: Exception) {} finally { noticing.remove(pid) }
            }
        }
    }

    // ---- kosz i dwie wersje ----
    fun trash(fid: String) = folder(fid)?.let { store(it).trashItems() } ?: emptyList()
    fun restore(fid: String, item: TrashItem) { folder(fid)?.let { env.fileChanged(store(it).restore(item)) }; touched(fid) }
    fun emptyTrash(fid: String) { folder(fid)?.let { store(it).emptyTrash() } }

    /** Zostawia wybraną wersję, druga trafia do kosza. */
    fun resolveConflict(n: ConflictNote, keepOriginal: Boolean) {
        val f = folder(n.folderId) ?: return; val st = store(f)
        val l = lock(f.id); l.acquire()
        try {
            if (keepOriginal) st.toTrash(n.copy, null) else {
                st.toTrash(n.original, null)
                java.nio.file.Files.move(st.resolve(n.copy).toPath(), st.resolve(n.original).toPath())
            }
        } finally { l.release() }
        keepBoth(n); touched(f.id)
    }
    fun keepBoth(n: ConflictNote) = edit { it.copy(conflicts = it.conflicts - n) }

    private fun touched(fid: String) { folder(fid)?.shares?.keys?.forEach { dirty.add(fid to it) }; pool.execute { folder(fid)?.let { f -> try { val l = lock(fid); l.acquire(); try { store(f).scan() } finally { l.release() } } catch (_: Exception) {}; summarize(f) }; kick() } }

    fun delete(fid: String, path: String) { val f = folder(fid) ?: return; val l = lock(fid); l.acquire(); try { store(f).toTrash(path, null) } finally { l.release() }; touched(fid) }

    /** Kopiuje pliki do wspólnego folderu. */
    fun addFiles(fid: String, sources: List<Source>) {
        val f = folder(fid) ?: return; val st = store(f); st.requireAvailable()
        for (s in sources) {
            val tmp = File(st.part("0".repeat(64)).parentFile, "add-${randomHex(8)}")
            s.open().use { i -> tmp.outputStream().use { i.copyTo(it) } }
            if (s.mtime > 0) tmp.setLastModified(s.mtime)
            val t = FolderStore.unique(st.root, safeName(s.name)); java.nio.file.Files.move(tmp.toPath(), t.toPath()); env.fileChanged(t)
        }
        touched(fid)
    }

    // ---- parowanie ----
    /** Treść kodu QR; z folderem to zaproszenie dla innej osoby, bez niego łączenie własnego urządzenia. */
    fun invite(folderId: String? = null): String {
        val now = System.currentTimeMillis(); tokens.entries.removeAll { it.value.first < now }
        val t = randomHex(16); tokens[t] = now + 10 * 60_000L to folderId
        return Invite(id, config.name, env.kind, Discovery.addresses().ifEmpty { listOf("127.0.0.1") }, port, t, folderId).encode()
    }

    /** Po zeskanowaniu kodu. Wywoływać poza wątkiem interfejsu. */
    fun joinByCode(text: String): Peer {
        val i = Invite.parse(text) ?: throw SyncException(tr("To nie jest kod SyncPhone", "This isn't a SyncPhone code"))
        if (i.id == id) throw SyncException(tr("To kod tego samego urządzenia", "This code belongs to this same device"))
        var last: Exception? = null
        for (h in i.hosts) {
            try {
                Conn.open(identity, h, i.port, 2500).use { c ->
                    if (c.peerId != i.id) throw IOException(tr("inne urządzenie", "another device"))
                    val r = c.ask(Msg("pair", token = i.token, name = config.name, kind = env.kind, port = port))
                    return remember(Peer(i.id, (r.name ?: i.name).take(40), r.kind ?: i.kind, i.folder == null, h, i.port, System.currentTimeMillis()))
                }
            } catch (e: Refused) { throw SyncException(tr("Kod wygasł. Pokaż nowy i spróbuj jeszcze raz.", "The code has expired. Show a new one and try again.")) }
            catch (e: Exception) { last = e }
        }
        throw SyncException(tr("Nie widzę urządzenia ${i.name}. Sprawdź, czy oba są w tej samej sieci i czy zapora komputera nie blokuje portu ${i.port}.", "Can't find ${i.name}. Check that both devices are on the same network and that the computer's firewall isn't blocking port ${i.port}."))
    }

    private fun servePairByCode(c: Conn, m: Msg) {
        val t = tokens.remove(m.token ?: "")
        if (t == null || t.first < System.currentTimeMillis()) { c.send(Msg("err", err = "token")); return }
        val p = remember(Peer(c.peerId, (m.name ?: tr("Urządzenie", "Device")).take(40), m.kind ?: Kind.PHONE, t.second == null, c.address.hostAddress, m.port, System.currentTimeMillis()))
        t.second?.let { fid -> if (folder(fid)?.shares?.get(p.id)?.ended != false) share(fid, p.id, Mode.BOTH) }
        c.send(Msg("ok", name = config.name, kind = env.kind))
        env.notify(tr("Połączono", "Connected"), p.name)
    }

    private val pairedAt = ConcurrentHashMap<String, Long>()
    /** Tuż po połączeniu druga strona mogła jeszcze nie zdążyć nas zapisać, więc „nie znam cię” nic wtedy nie znaczy. */
    private fun settled(pid: String) = System.currentTimeMillis() - (pairedAt[pid] ?: 0) > 30_000

    private fun remember(p: Peer): Peer {
        pairedAt[p.id] = System.currentTimeMillis()
        edit { c ->
            val old = c.peers.find { it.id == p.id }
            // Zaproszenie do folderu nie odbiera statusu własnemu urządzeniu.
            c.copy(peers = c.peers.filter { it.id != p.id } + p.copy(mine = p.mine || old?.mine == true), outbox = c.outbox.filter { !(it.peer.id == p.id && it.type == "bye") })
        }
        seen(p.id, p.name, p.host, p.port); state.update { s -> s.copy(nearby = s.nearby.filter { it.id != p.id }) }
        return peer(p.id)!!
    }

    /** Łączenie z listy „w tej sieci”: obie osoby porównują ten sam kod. */
    fun joinNearby(n: Nearby): Peer? {
        Conn.open(identity, n.host, n.port).use { c ->
            if (c.peerId != n.id) throw SyncException(tr("Pod tym adresem jest inne urządzenie", "A different device is at this address"))
            val mine = randomHex(16)
            val r = try { c.ask(Msg("meet", hash = sha256().digest(mine.toByteArray()).hex(), name = config.name, kind = env.kind, port = port)) }
                catch (e: Refused) { throw SyncException(tr("Otwórz ekran łączenia na drugim urządzeniu", "Open the pairing screen on the other device")) }
            val theirs = r.token ?: throw IOException()
            c.send(Msg("reveal", token = mine))
            return agree(c, Peer(n.id, (r.name ?: n.name).take(40), r.kind ?: n.kind, true, n.host, n.port, System.currentTimeMillis()), sas(id, n.id, mine, theirs))
        }
    }

    private fun servePairNearby(c: Conn, m: Msg) {
        if (!visible || state.value.pairing != null) { c.send(Msg("err", err = "closed")); return }
        val mine = randomHex(16)
        c.send(Msg("nonce", token = mine, name = config.name, kind = env.kind))
        val theirs = c.receive().token ?: return
        if (sha256().digest(theirs.toByteArray()).hex() != m.hash) return
        agree(c, Peer(c.peerId, (m.name ?: tr("Urządzenie", "Device")).take(40), m.kind ?: Kind.PHONE, true, c.address.hostAddress, m.port, System.currentTimeMillis()), sas(c.peerId, id, theirs, mine))
    }

    private fun sas(a: String, b: String, na: String, nb: String): String {
        val d = sha256().digest("$a|$b|$na|$nb".toByteArray())
        val n = ((d[0].toLong() and 255 shl 24) or (d[1].toLong() and 255 shl 16) or (d[2].toLong() and 255 shl 8) or (d[3].toLong() and 255)) % 1_000_000
        return "%06d".format(java.util.Locale.ROOT, n).chunked(3).joinToString(" ")
    }

    private fun agree(c: Conn, p: Peer, code: String): Peer? {
        val mine = CompletableFuture<Boolean>()
        synchronized(this) { if (state.value.pairing != null) { c.send(Msg("no")); return null }; pairDecision = mine; state.update { it.copy(pairing = PairPrompt(p.name, code, false)) } }
        c.timeout = 120_000
        val theirs = CompletableFuture<Boolean>()
        pool.execute { val ok = try { c.receive().t == "yes" } catch (_: Exception) { false }; theirs.complete(ok); if (!ok) mine.complete(false) }
        try {
            val ok = try { mine.get(120, TimeUnit.SECONDS) } catch (_: Exception) { false }
            c.send(Msg(if (ok) "yes" else "no"))
            if (!ok) return null
            state.update { it.copy(pairing = PairPrompt(p.name, code, true)) }
            return if (theirs.get(120, TimeUnit.SECONDS)) remember(p) else null
        } catch (_: Exception) { return null }
        finally { pairDecision = null; state.update { it.copy(pairing = null) } }
    }

    fun answerPairing(ok: Boolean) { pairDecision?.complete(ok) }

    /** Rozłącza na dobre; druga strona dowie się, gdy będzie w sieci. */
    fun disconnect(pid: String) { val p = peer(pid) ?: return; forgetPeer(pid); notice(Notice(p, "bye", at = System.currentTimeMillis())) }

    private fun forgetPeer(pid: String) {
        for (f in config.folders) if (pid in f.shares) store(f).forgetPeer(pid)
        edit { c -> c.copy(peers = c.peers.filter { it.id != pid }, offers = c.offers.filter { it.from != pid }, controllers = c.controllers - pid, viewers = c.viewers - pid, outbox = c.outbox.filter { it.peer.id != pid },
            folders = c.folders.map { it.copy(shares = it.shares - pid) }) }
        dirty.removeAll { it.second == pid }; lastHeard.remove(pid); mirrorBox.remove(pid); live.forget(pid); state.update { it.copy(live = it.live - pid, updates = it.updates - pid) }; gone(pid)
        holders.values.filter { it.first == pid }.forEach { it.second.close() }
    }

    // ---- wysyłanie ----
    fun localSuggestions() = env.suggestions()

    fun suggestionsFrom(pid: String): Pair<List<Suggestion>, String?> =
        connect(peer(pid) ?: throw SyncException(tr("Brak urządzenia", "The device is no longer paired"))).use { c -> c.ask(Msg("suggest")).let { (it.suggestions ?: emptyList()) to it.path } }

    fun sendClipboard(pid: String, text: String) {
        if (text.isEmpty()) throw SyncException(tr("Schowek jest pusty", "The clipboard is empty"))
        reach(pid) { it.ask(Msg("clip", text = text)) }
    }

    /** Otwiera adres w przeglądarce mojego drugiego urządzenia. */
    fun sendLink(pid: String, url: String) = simple(pid, Msg("link", text = url.trim()))

    /** Dzwoni na telefon, nawet gdy jest wyciszony. */
    fun ring(pid: String) { simple(pid, Msg("ring")) }
    fun stopRing(pid: String) { simple(pid, Msg("ringstop")) }
    /** Wycisza dzwonek mojego telefonu albo go włącza. */
    fun mute(pid: String, on: Boolean) { val r = simple(pid, Msg("mute", mine = on), tr("Telefon nie pozwolił zmienić dzwonka. Sprawdź, czy nie ma włączonego trybu „Nie przeszkadzać”.", "The phone didn't allow changing the ringer. Check whether “Do Not Disturb” is on.")); peer(pid)?.let { hushed(it, r.quiet) } }

    private fun simple(pid: String, m: Msg, no: String = tr("Drugie urządzenie odmówiło", "The other device refused")): Msg { try { return reach(pid) { it.ask(m) } }
        catch (e: Refused) { throw SyncException(if (e.code == "bad") tr("Zaktualizuj SyncPhone na drugim urządzeniu", "Update SyncPhone on the other device") else no) }
        catch (e: SyncException) { throw e } catch (e: IOException) { throw SyncException(tr("Połączenie zostało przerwane. Spróbuj jeszcze raz.", "The connection was lost. Try again.")) } }

    private fun hushed(p: Peer, v: Boolean?) { if (p.mine && state.value.quiet[p.id] != v) state.update { it.copy(quiet = if (v == null) it.quiet - p.id else it.quiet + (p.id to v)) } }
    private fun charge(pid: String, level: Int?) { val v = level?.takeIf { it in 0..100 }; if (state.value.battery[pid] != v) state.update { it.copy(battery = if (v == null) it.battery - pid else it.battery + (pid to v)) } }

    // ---- nowe wersje aplikacji ----
    /** Wersja dla tego telefonu albo null, gdy to nie jest mój telefon. */
    private fun apkFor(p: Peer, has: AppVersion?): AppVersion? = if (!p.mine || p.kind != Kind.PHONE) null else env.phoneApp(has?.full == true)?.first

    private val told = ConcurrentHashMap<String, Int>()
    private val awaited = ConcurrentHashMap<String, Int>()

    private fun versions(p: Peer, m: Msg) {
        if (!p.mine) return
        val has = if (env.app != null) env.app else m.app
        val new = (if (env.app != null) m.apk else has?.let { apkFor(p, it) })?.takeIf { has != null && it.code > has.code }
        if (state.value.updates[p.id] != new) state.update { it.copy(updates = if (new == null) it.updates - p.id else it.updates + (p.id to new)) }
        if (env.app != null) { if (new != null && told.put(p.id, new.code) != new.code) env.updateReady(p, new) }
        else if (has != null && has.code >= (awaited[p.id] ?: Int.MAX_VALUE)) { awaited.remove(p.id); env.notify(p.name, tr("SyncPhone jest już w wersji ${has.name}", "SyncPhone is now on version ${has.name}")) }
    }

    /** Komputer: prosi telefon, żeby wziął ode mnie nową wersję. */
    fun offerUpdate(pid: String) { val v = state.value.updates[pid] ?: return; awaited[pid] = v.code; simple(pid, Msg("update")) }

    private val fetching = java.util.concurrent.atomic.AtomicBoolean()

    /** Telefon: pobiera nową wersję z komputera i oddaje ją Androidowi do instalacji. */
    fun update(pid: String) {
        val now = env.app ?: return
        if (!env.mayInstall() || !fetching.compareAndSet(false, true)) return
        val part = File(dir, "nowa.apk")
        var handed = false
        try {
            state.update { it.copy(updating = 0f) }
            var version: AppVersion? = null
            reach(pid) { c ->
                c.timeout = 60_000
                val r = c.ask(Msg("apk", mine = now.full)); val v = r.apk ?: throw Refused("bad")
                if (v.code <= now.code || v.full != now.full) throw Refused("gone")
                if (r.body !in 1..200_000_000L) throw Refused("bad")
                val md = sha256(); var got = 0L; var shown = 0
                part.outputStream().use { o -> c.body(r.body) { b, n ->
                    o.write(b, 0, n); md.update(b, 0, n); got += n
                    val k = (got * 100 / r.body).toInt(); if (k != shown) { shown = k; state.update { it.copy(updating = k / 100f) } }
                } }
                if (md.digest().hex() != r.hash) throw Refused("hash")
                version = v
            }
            env.install(part, version!!); handed = true
        } catch (e: Refused) { part.delete(); throw SyncException(if (e.code == "gone") tr("Na komputerze nie ma już nowszej wersji.", "The computer no longer has a newer version.") else tr("Plik z nową wersją przyszedł uszkodzony. Spróbuj jeszcze raz.", "The new version arrived damaged. Try again.")) }
        catch (e: SyncException) { part.delete(); throw e }
        catch (e: IOException) { part.delete(); throw SyncException(tr("Pobieranie nowej wersji zostało przerwane. Spróbuj jeszcze raz.", "Downloading the new version was interrupted. Try again.")) }
        finally { if (!handed) updateOver(); fetching.set(false) }
    }

    /** Telefon: Android skończył z nową wersją albo jej nie przyjął. */
    fun updateOver() { state.update { it.copy(updating = null) } }

    private fun sha(f: File): String { val md = sha256(); f.inputStream().use { i -> val b = ByteArray(1 shl 16); while (true) { val n = i.read(b); if (n < 0) break; md.update(b, 0, n) } }; return md.digest().hex() }

    // ---- powiadomienia z komputera ----
    private class Mirrored(val msg: Msg, val at: Long, val key: String? = null, val ttl: Long = 10 * 60_000L)
    private val mirrorBox = ConcurrentHashMap<String, java.util.concurrent.ConcurrentLinkedDeque<Mirrored>>()
    private val mirroring = ConcurrentHashMap.newKeySet<String>()
    private val mirrorSeen = LinkedHashMap<String, Long>()
    /** Klucze powiadomień z przyciskami, które trafiły na telefony. */
    private val offered = LinkedHashSet<String>()

    /** Powiadomienie, które pokazał ten komputer. Trafia tylko na moje telefony. */
    fun mirror(n: DeskNote) {
        val c = config; val title = n.title; val text = n.text
        if (!c.mirror || title.isBlank() && text.isBlank()) return
        val from = n.app.trim().take(80).ifEmpty { tr("Komputer", "Computer") }
        val now = System.currentTimeMillis()
        // Pulpit potrafi przekazać to samo powiadomienie kilkoma drogami.
        synchronized(mirrorSeen) { mirrorSeen.values.removeAll { it < now - 3000 }; if (mirrorSeen.put("$title\n$text", now) != null) return }
        if (from !in c.mirrorApps) edit { it.copy(mirrorApps = (it.mirrorApps + from).takeLast(60).sortedBy { a -> a.lowercase() }) }
        if (from in c.mirrorMuted) return
        val key = n.key?.takeIf { n.open || n.acts.isNotEmpty() }
        if (key != null) synchronized(offered) { offered.remove(key); offered += key; if (offered.size > 200) offered.remove(offered.first()) }
        for (p in c.peers) if (p.mine && p.kind == Kind.PHONE) {
            val box = mirrorBox.computeIfAbsent(p.id) { java.util.concurrent.ConcurrentLinkedDeque() }
            box.add(Mirrored(Msg("note", name = from, title = title.take(200), text = text.take(2000), token = key, acts = n.acts.take(ACTS).map { it.take(LABEL) }.takeIf { key != null && it.isNotEmpty() }, mine = key != null && n.open), now))
            while (box.size > 30) box.poll()
            flushMirror(p.id)
        }
    }

    /** Ktoś zamknął powiadomienie na tym komputerze, więc znika też z telefonów. */
    fun mirrorGone(key: String) {
        if (!synchronized(offered) { offered.remove(key) }) return
        for (p in config.peers) if (p.mine && p.kind == Kind.PHONE) { mirrorBox[p.id]?.removeIf { it.msg.token == key }; post(p.id, Msg("notegone", token = key), "gone $key") }
    }

    /** Telefon: naciska przycisk powiadomienia na komputerze. */
    fun pressNote(pid: String, key: String, act: Int, label: String) {
        try { reach(pid) { c -> c.timeout = 15_000; c.ask(Msg("noteact", token = key, count = act, text = label)) } }
        catch (e: Refused) { throw if (e.code == "gone") Gone(tr("Tego powiadomienia nie ma już na laptopie", "This notification is no longer on the laptop")) else SyncException(tr("Laptop nie przyjął polecenia", "The laptop didn't accept the command")) }
        catch (e: IOException) { throw SyncException(tr("Połączenie zostało przerwane. Spróbuj jeszcze raz.", "The connection was lost. Try again.")) }
    }

    /** Powiadomienie, które pokazał ten telefon. Trafia tylko na moje komputery. */
    fun sendNote(n: PhoneNote) = toComputers(n.key, Msg("pnote", token = n.key, name = n.app.take(80), title = n.title.take(200), text = n.text.take(2000), mine = n.reply, note = n.kind))
    /** Powiadomienie zniknęło z telefonu, więc znika też z komputera. */
    fun noteGone(key: String) = toComputers(key, Msg("pgone", token = key))

    /** Wysyła wiadomość, gdy tylko się da; nowsza z tym samym [key] zastępuje czekającą. */
    internal fun post(pid: String, m: Msg, key: String, ttl: Long = 10 * 60_000L) {
        val box = mirrorBox.computeIfAbsent(pid) { java.util.concurrent.ConcurrentLinkedDeque() }
        box.removeIf { it.key == key }; box.add(Mirrored(m, System.currentTimeMillis(), key, ttl)); flushMirror(pid)
    }
    internal fun askPeer(pid: String, m: Msg): Msg = reach(pid) { c -> c.timeout = 15_000; c.ask(m) }
    internal fun go(f: () -> Unit) = try { pool.execute(f) } catch (_: java.util.concurrent.RejectedExecutionException) {}

    private fun toComputers(key: String, m: Msg) {
        if (!config.notes) return
        for (p in config.peers) if (p.mine && p.kind == Kind.COMPUTER) {
            val box = mirrorBox.computeIfAbsent(p.id) { java.util.concurrent.ConcurrentLinkedDeque() }
            // Nowsza treść zastępuje tę, która jeszcze czeka.
            box.removeIf { it.msg.token == key }
            box.add(Mirrored(m, System.currentTimeMillis()))
            while (box.size > 30) box.poll()
            flushMirror(p.id)
        }
    }

    /** Odpowiada z komputera na wiadomość z telefonu. */
    fun answerNote(pid: String, key: String, text: String) {
        try { reach(pid) { c -> c.timeout = 15_000; c.ask(Msg("panswer", token = key, text = text)) } }
        catch (e: Refused) { throw SyncException(if (e.code == "gone") tr("Tej wiadomości nie ma już w powiadomieniach telefonu", "This message is no longer in the phone's notifications") else tr("Telefon nie przyjął odpowiedzi", "The phone didn't accept the reply")) }
        catch (e: IOException) { throw SyncException(tr("Połączenie zostało przerwane. Spróbuj jeszcze raz.", "The connection was lost. Try again.")) }
    }

    private fun flushMirror(pid: String) {
        val box = mirrorBox[pid] ?: return
        if (box.isEmpty() || closed || !mirroring.add(pid)) return
        pool.execute {
            var sent = false
            try {
                connect(peer(pid) ?: return@execute).use { c ->
                    c.timeout = 15_000
                    while (true) {
                        val n = box.peek() ?: break
                        // Stare powiadomienie nikogo już nie zainteresuje.
                        if (System.currentTimeMillis() - n.at < n.ttl) try { c.ask(n.msg) } catch (_: Refused) {}
                        box.remove(n)
                    }
                    sent = true
                }
            } catch (_: Exception) {} finally { mirroring.remove(pid) }
            // Coś mogło dojść w chwili kończenia.
            if (sent) flushMirror(pid)
        }
    }

    private fun <T> reach(pid: String, f: (Conn) -> T): T {
        val p = peer(pid) ?: throw SyncException(tr("Brak urządzenia", "The device is no longer paired"))
        val c = try { connect(p) } catch (e: Exception) { gone(pid); throw SyncException(tr("${p.name} jest poza zasięgiem", "${p.name} is offline")) }
        return c.use(f)
    }

    /** Wysyła pliki do folderu Pobrane drugiego urządzenia. Przerwane wysyłanie można powtórzyć, dokończy od miejsca przerwania. */
    fun sendFiles(pid: String, sources: List<Source>) {
        val p = peer(pid) ?: throw SyncException(tr("Brak urządzenia", "The device is no longer paired"))
        active.incrementAndGet()
        try {
            reach(pid) { c ->
                cancelSending = c
                c.timeout = 60_000
                val total = sources.sumOf { it.size }
                val meter = Meter(total, sources.size, true, p.name) { m -> state.update { it.copy(sending = m) } }
                meter.bytes(0)
                try { c.ask(Msg("send", names = sources.map { it.name }.take(50), count = sources.size, size = total)) }
                catch (e: Refused) { throw SyncException(if (e.code == "space") tr("${p.name}: brakuje miejsca", "${p.name}: not enough space") else tr("${p.name}: pliki nie zostały przyjęte", "${p.name}: the files weren't accepted")) }
                for (s in sources) {
                    val md = sha256(); var size = 0L
                    s.open().use { i -> val b = ByteArray(1 shl 17); while (true) { val n = i.read(b); if (n < 0) break; md.update(b, 0, n); size += n } }
                    val go = c.ask(Msg("file", name = s.name, size = size, mtime = s.mtime, hash = md.digest().hex()))
                    if (go.t == "go") {
                        meter.bytes(go.offset)
                        s.open().use { i -> var skip = go.offset; while (skip > 0) { val n = i.skip(skip); if (n <= 0) throw IOException("Nie mogę wznowić"); skip -= n }
                            c.send(Msg("data", body = size - go.offset), i) { n -> meter.bytes(n.toLong()) } }
                        c.reply()
                    } else meter.bytes(size)
                    meter.file(s.size)
                }
                c.ask(Msg("done"))
            }
        } catch (e: SyncException) { throw e }
        catch (e: Refused) { throw SyncException(tr("${p.name}: ${if (e.code == "space") "brakuje miejsca" else "nie udało się zapisać pliku"}", "${p.name}: ${if (e.code == "space") "not enough space" else "couldn't save the file"}")) }
        catch (e: IOException) { throw SyncException(tr("Wysyłanie przerwane. Wyślij jeszcze raz, a dokończy od tego miejsca.", "Sending was interrupted. Send again and it will pick up where it left off.")) }
        finally { cancelSending = null; active.decrementAndGet(); state.update { it.copy(sending = null) } }
    }
    fun cancelSending() { cancelSending?.close() }

    fun answerIncoming(key: String, ok: Boolean) { decisions[key]?.complete(ok) }

    private fun takeFiles(c: Conn, p: Peer, m: Msg) {
        val total = m.size
        val target = File(env.downloads(), "SyncPhone")
        if (!p.mine) {
            if (state.value.incoming.any { it.from == p.name }) throw Refused("denied")
            val key = randomHex(8); val d = CompletableFuture<Boolean>(); decisions[key] = d
            state.update { it.copy(incoming = it.incoming + IncomingFiles(key, p.name, m.names ?: emptyList(), total)) }
            env.notify(tr("${p.name} wysyła pliki", "${p.name} is sending files"), (m.names ?: emptyList()).take(3).joinToString())
            try { if (!waiting(c) { try { d.get(5, TimeUnit.MINUTES) } catch (_: java.util.concurrent.TimeoutException) { false } }) throw Refused("denied") }
            finally { decisions.remove(key); state.update { s -> s.copy(incoming = s.incoming.filter { it.key != key }) } }
        }
        if (!target.isDirectory && !target.mkdirs()) throw Refused("io")
        if (target.usableSpace in 1 until total + 20_000_000) throw Refused("space")
        val tmp = File(target, META).apply { mkdirs() }
        c.send(Msg("ok"))
        active.incrementAndGet()
        var count = 0
        try {
            while (true) {
                val f = c.receive()
                if (f.t == "done") { c.send(Msg("ok")); break }
                if (f.t != "file" || f.hash?.matches(HASH) != true || f.size < 0) throw Refused("bad")
                val rel = (f.name ?: "plik").split('/').map(::safeName)
                val dest = File(rel.dropLast(1).fold(target) { d, s -> File(d, s) }.apply { mkdirs() }, rel.last())
                if (dest.isFile && dest.length() == f.size && hashFile(dest).digest().hex() == f.hash) { c.send(Msg("have")); count++; continue }
                val tidy = automat.tidyDir(p, f.name ?: "", f.mtime)
                // Wysłany drugi raz już leży na swoim miejscu.
                if (tidy != null && File(tidy, dest.name).let { it.isFile && it.length() == f.size && hashFile(it).digest().hex() == f.hash }) { c.send(Msg("have")); count++; continue }
                val part = File(tmp, "${f.hash}.part")
                if (part.length() > f.size) part.delete()
                val offset = part.length(); val md = if (offset > 0) hashFile(part) else sha256()
                receiveBody(c, part, offset, f.size, md, null)
                if (md.digest().hex() != f.hash) { part.delete(); throw Refused("hash") }
                if (f.mtime > 0) part.setLastModified(f.mtime)
                val home = tidy?.takeIf { (it.isDirectory || it.mkdirs()) && it.canWrite() }
                val final = FolderStore.unique(home ?: dest.parentFile, dest.name)
                try { java.nio.file.Files.move(part.toPath(), final.toPath()) } catch (_: IOException) { throw Refused("io") }
                if (home != null) automat.tidied(dest, final)
                env.fileChanged(final); received(final, p); count++
                c.send(Msg("ok"))
            }
        } finally {
            active.decrementAndGet()
            if (tmp.list()?.isEmpty() == true) tmp.delete()
            if (count > 0 && config.notifications) env.notify("${p.name}: ${plural(count, "nowy plik", "nowe pliki", "nowych plików", "new file", "new files")}", tr("Pobrane / SyncPhone", "Downloads / SyncPhone"))
        }
    }

    companion object {
        /** Numer „przycisku”, który oznacza stuknięcie w samo powiadomienie. */
        const val OPEN = -1
        /** Najwięcej przycisków, jakie przekazujemy; Android i tak pokazuje najwyżej trzy. */
        private const val ACTS = 5
        private const val LABEL = 200
        private const val PEER_LIMIT = 128 * 1024 * 1024
        private const val TRIP_PAUSE = 20_000L
        private const val TRIP_LIFE = 10 * 60_000L
        private val HASH = Regex("[0-9a-f]{64}")
        private val IMAGES = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "avif")
        // Bez „ts”, bo częściej jest to kod w TypeScripcie niż film.
        private val VIDEOS = setOf("mp4", "m4v", "mov", "mkv", "webm", "3gp", "3g2", "avi", "mpg", "mpeg", "mts", "m2ts", "wmv", "flv", "ogv")
        fun isLink(s: String) = s.length <= 4000 && Regex("https?://[^\\s]+", RegexOption.IGNORE_CASE).matches(s.trim())
        fun isImage(name: String) = name.substringAfterLast('.', "").lowercase() in IMAGES
        fun isVideo(name: String) = name.substringAfterLast('.', "").lowercase() in VIDEOS
        /** To, co program pokazuje sam, bez innych programów. */
        fun isMedia(name: String) = isImage(name) || isVideo(name)

        fun safeName(s: String): String = s.replace(Regex("[/\\\\\\u0000-\\u001f:*?\"<>|]"), "_").trim().trimStart('.').take(120).ifEmpty { "plik" }
        /** Liczba z rzeczownikiem: trzy formy polskie i dwie angielskie. */
        fun plural(n: Int, one: String, few: String, many: String, enOne: String, enMany: String) = "$n " + form(n, one, few, many, enOne, enMany)
        fun form(n: Int, one: String, few: String, many: String, enOne: String, enMany: String) =
            if (!Lang.polish) { if (n == 1) enOne else enMany } else if (n == 1) one else if (n % 10 in 2..4 && n % 100 !in 12..14) few else many
    }
}
