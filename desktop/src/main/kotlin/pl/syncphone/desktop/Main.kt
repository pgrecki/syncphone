package pl.syncphone.desktop

import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.awtTransferable
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPainter
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.*
import org.jetbrains.skia.*
import kotlinx.coroutines.launch
import pl.syncphone.core.*
import pl.syncphone.ui.*
import java.awt.Toolkit
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.io.File
import java.io.RandomAccessFile
import java.net.InetAddress
import kotlin.system.exitProcess

private val home = File(System.getProperty("user.home"))

private class LinuxEnv(override val live: LiveDesk, val notes: PhoneNotes, val focus: Focus, val guard: Guard, val calls: CallDesk, val buttons: NoteButtons, val desktop: () -> Desktop, val pauseFilm: () -> Unit) : Env {
    override fun phoneNote(peer: Peer, n: PhoneNote) = notes.show(peer, n)
    override fun pressNote(key: String, act: Int, label: String) = buttons.press(key, act, label)
    override fun phoneNoteGone(peer: Peer, key: String) = notes.gone(peer, key)
    override val kind = Kind.COMPUTER
    override val defaultName = (try { File("/etc/hostname").readText().trim() } catch (_: Exception) { "" }).ifEmpty { tr("Komputer", "Computer") }.take(40)
    fun pictures() = dir("PICTURES", "Pictures")
    private fun dir(key: String, fallback: String): File {
        val line = try { File(System.getenv("XDG_CONFIG_HOME") ?: "$home/.config", "user-dirs.dirs").readLines().find { it.startsWith("XDG_${key}_DIR=") } } catch (_: Exception) { null }
        return line?.substringAfter('"')?.substringBefore('"')?.replace("\$HOME", home.path)?.let(::File) ?: File(home, fallback)
    }
    override fun defaultRoot() = File(home, "SyncPhone")
    override fun downloads() = dir("DOWNLOAD", "Downloads")
    override fun allowedRoots() = listOf(home)
    override fun suggestions() = listOf("PICTURES" to "Pictures", "DOCUMENTS" to "Documents", "MUSIC" to "Music").map { (k, n) -> dir(k, n) }
        .filter { it.isDirectory && it != home }.map { Suggestion(it.name, it.path, it.list()?.size ?: 0, false) }
    override fun setClipboard(text: String) = Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
    override fun notify(title: String, text: String) = desktop().notify(title, text)
    override fun openLink(from: String, url: String) { try { ProcessBuilder("xdg-open", url).start() } catch (_: Exception) {} }
    override fun battery() = File("/sys/class/power_supply").listFiles()?.filter { it.name.startsWith("BAT") }
        ?.firstNotNullOfOrNull { try { File(it, "capacity").readText().trim().toInt() } catch (_: Exception) { null } }
    override fun quiet() = desktop().run { pauseFilm(); for (x in players()) if (x.playing) try { player(x.id)?.Pause() } catch (_: Exception) {} }
    private val carried = System.getenv("SYNCPHONE_TELEFON")?.let(::File) ?: System.getProperty("jpackage.app-path")?.let { File(it).parentFile.parentFile.resolve(tr("telefon", "phone")) }
    private val apps = listOf(false, true).associateWith { Updater.phoneApp(carried, it) }
    override fun phoneApp(full: Boolean) = apps[full]
    override fun lock() = guard.lock()
    override fun setFocus(on: Boolean) = focus.set(on)
    override fun call(peer: Peer, c: PhoneCall) = calls.change(peer, c)
    override fun near(peer: Peer) = guard.near(peer.id)
    override fun measuring(peer: Peer, on: Boolean) = guard.measuring(peer.id, on)
    override fun beaconSilent(peer: Peer) = guard.silent(peer.id)
    override fun place(t: Tidy) = when (t) { Tidy.SHOTS -> named(pictures(), "Zrzuty", "Screenshots"); Tidy.PHOTOS -> pictures(); Tidy.DOCS -> named(dir("DOCUMENTS", "Documents"), tr("Z telefonu", "From the phone"), "From phone"); Tidy.MUSIC -> named(dir("MUSIC", "Music"), tr("Z telefonu", "From the phone"), "From phone") }
    /** Folder założony w innym języku służy dalej, żeby po zmianie języka pliki nie rozeszły się w dwa miejsca. */
    private fun named(base: File, pl: String, en: String) = listOf(tr(pl, en), pl, en).map { File(base, it) }.let { l -> l.find { it.isDirectory } ?: l[0] }
    private val debug = System.getenv("SYNCPHONE_LOG") != null
    override fun log(text: String) { if (debug) System.err.println("${java.time.LocalTime.now()} $text") }
}

private class LinuxHost(override val talk: Telephone, val buttons: NoteButtons, val desktop: Desktop, val live: LiveDesk, val pictures: File, val updater: Updater, val restart: () -> Unit) : Host {
    override val version get() = updater.version
    override val fresh get() = updater.fresh?.version
    override fun renew() = updater.install().also { if (it == null) restart() }
    lateinit var ui: Ui
    var full by mutableStateOf(false)
    override fun fullscreen(on: Boolean, wide: Boolean) { full = on }
    private val picture = LivePicture(live) { ui }
    override val video: (@Composable (Modifier, Peer, LiveState) -> Unit) = { m, x, s -> picture.View(m, x, s) }
    override fun onMouse(moved: () -> Unit) = LivePicture.mouse(moved)
    override fun shot() { ui.run { picture.save(pictures)?.let { ui.message = tr("Zapisano: ${pretty(it.path)}", "Saved: ${pretty(it.path)}") } } }
    override fun volume(f: Feed) = when (f) { Feed.PHONE_SOUND -> live.phoneVolume; Feed.MIC -> live.micVolume; else -> live.computerVolume }
    override fun setVolume(f: Feed, v: Float) { when (f) { Feed.PHONE_SOUND -> live.phoneVolume = v; Feed.MIC -> live.micVolume = v; else -> live.computerVolume = v } }
    override val camera: (@Composable (Modifier, Peer, LiveState) -> Unit) = { m, x, _ -> picture.Camera(m, x) }
    override fun setCam(peer: String, c: Cam) { ui.node.live.find(peer)?.setCam(c) }
    override fun cameraReady() = VirtualCamera.device() != null
    override fun addCamera() = VirtualCamera.install()
    override fun answerControl(peer: String, ok: Boolean) {
        val l = ui.node.live.find(peer) ?: return
        val f = if (l.state.of(Feed.DESKTOP).phase == Phase.ASKING) Feed.DESKTOP else Feed.CONTROL
        if (ok) { if (f == Feed.DESKTOP) ui.node.setViewer(peer) else ui.node.setController(peer, true); live.begin(l, f) } else { live.stop(l, f); l.report(f, Phase.OFF, Why.DENIED) }
    }
    override fun control(peer: String, on: Boolean) { ui.node.live.find(peer)?.send(LiveMsg("allow", on = on)); if (on && ui.node.flow.value.live[peer]?.canControl == false) ui.message = tr("Dokończ na telefonie: włącz tam „SyncPhone: sterowanie”.", "Finish on the phone: turn on “SyncPhone: control” there.") }
    override val phone = false
    override var canMirror = false
    override fun buttons() = buttons.state()
    override fun setButtons(on: Boolean) = buttons.set(on)
    fun notifyUser(title: String, text: String) = desktop.notify(title, text)
    private val cache = object : LinkedHashMap<String, ImageBitmap>(64, .75f, true) { override fun removeEldestEntry(e: Map.Entry<String, ImageBitmap>) = size > 400 }
    private val gate = java.util.concurrent.Semaphore(3)

    override fun thumbnail(path: String, px: Int): ImageBitmap? {
        val f = File(path); val key = "$path|${f.lastModified()}|$px"
        synchronized(cache) { cache[key] }?.let { return it }
        val film = Node.isVideo(path)
        if (!f.isFile || !film && f.length() > 80_000_000) return null
        gate.acquire()
        return try { (if (film) Film.still(path, px)?.use { it.toComposeImageBitmap() } ?: return null else scaled(f.readBytes(), px)).also { synchronized(cache) { cache[key] = it } } } catch (_: Throwable) { null } finally { gate.release() }
    }
    private fun scaled(b: ByteArray, px: Int, long: Int = Int.MAX_VALUE): ImageBitmap = Image.makeFromEncoded(b).use { i ->
        val k = shrink(i.width, i.height, px, long); val w = maxOf(1, (i.width * k).toInt()); val h = maxOf(1, (i.height * k).toInt())
        Surface.makeRasterN32Premul(w, h).use { s ->
            s.canvas.drawImageRect(i, Rect.makeWH(i.width.toFloat(), i.height.toFloat()), Rect.makeWH(w.toFloat(), h.toFloat()), FilterMipmap(FilterMode.LINEAR, MipmapMode.LINEAR), null, true)
            s.makeImageSnapshot().use { it.toComposeImageBitmap() }
        }
    }
    override fun decode(bytes: ByteArray) = try { scaled(bytes, 320) } catch (_: Throwable) { null }
    override fun picture(path: String) = try { File(path).takeIf { it.length() <= 200_000_000 }?.let { scaled(it.readBytes(), 2160, 6000) } } catch (_: Throwable) { null }

    override fun movie(path: String): Movie = Film(path)
    /** Pulpit potrafi odpowiadać z opóźnieniem, a kolejność próśb musi zostać. */
    private val patient = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread(r, "syncphone-ekran").apply { isDaemon = true } }
    override fun awake(on: Boolean) { patient.execute { desktop.awake("film", on) } }

    private fun choose(folder: Boolean, done: (List<File>) -> Unit) = Thread {
        val r = desktop.choose(folder)?.map(::File) ?: run {
            var out = emptyList<File>()
            java.awt.EventQueue.invokeAndWait {
                val c = javax.swing.JFileChooser(home); c.isMultiSelectionEnabled = !folder
                if (folder) c.fileSelectionMode = javax.swing.JFileChooser.DIRECTORIES_ONLY
                if (c.showDialog(null, tr("Wybierz", "Choose")) == javax.swing.JFileChooser.APPROVE_OPTION) out = if (folder) listOf(c.selectedFile) else c.selectedFiles.toList()
            }
            out
        }
        if (r.isNotEmpty()) java.awt.EventQueue.invokeLater { done(r) }
    }.apply { isDaemon = true; start() }
    override fun pickFiles(done: (List<Source>) -> Unit) { choose(false) { done(sourcesOf(it)) } }
    override fun pickFolder(done: (String) -> Unit) { choose(true) { done(it.first().path) } }
    override fun open(path: String) { try { ProcessBuilder("xdg-open", path).start() } catch (_: Exception) {} }
    override fun clipboard(): String = try { Toolkit.getDefaultToolkit().systemClipboard.getData(DataFlavor.stringFlavor) as? String ?: "" } catch (_: Exception) { "" }
    override fun copy(text: String) = Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
    override fun pretty(path: String) = if (path == home.path || path.startsWith(home.path + "/")) "~" + path.removePrefix(home.path) else path

    private val launcher: String? = System.getProperty("jpackage.app-path")
    private val entry = File(System.getenv("XDG_CONFIG_HOME") ?: "$home/.config", "autostart/syncphone.desktop")
    override var autostart: Boolean?
        get() = if (launcher == null) null else entry.exists()
        set(v) {
            if (launcher == null) return
            try { if (v == true) { entry.parentFile.mkdirs(); entry.writeText("[Desktop Entry]\nType=Application\nName=SyncPhone\nExec=\"$launcher\" --tlo\nIcon=syncphone\nX-GNOME-Autostart-enabled=true\n") } else entry.delete() } catch (_: Exception) {}
        }
}

@OptIn(ExperimentalComposeUiApi::class)
fun main(args: Array<String>) {
    val dir = File(System.getenv("SYNCPHONE_DATA") ?: (System.getenv("XDG_DATA_HOME") ?: "$home/.local/share") + "/syncphone").apply { mkdirs() }
    var visible by mutableStateOf(args.none { it == "--tlo" || it == "--wyslij" })
    var raise by mutableStateOf(0)
    var dark by mutableStateOf(false)
    lateinit var ui: Ui
    fun later(f: () -> Unit) = java.awt.EventQueue.invokeLater(f)
    val open = { later { visible = true; raise++ } }
    val calls = object : Calls {
        override fun show() { open() }
        override fun devices() = ui.node.flow.value.let { s -> s.config.peers.filter { it.mine && it.kind == Kind.PHONE }.map { "${it.id}\t${it.name}\t${if (it.id in s.online) 1 else 0}" } }
        override fun send(paths: List<String>, device: String) = later { ui.quickSend(paths.map(::File), device.ifEmpty { null }, { t, x -> (ui.host as LinuxHost).notifyUser(t, x) }) { open() } }
        override fun sync(path: String) = later { ui.newPath = path; ui.stack = listOf(Screen.Start, Screen.New); open() }
    }
    val wanted = args.drop(1).map { File(it).absolutePath }
    val order = args.firstOrNull()?.takeIf { wanted.isNotEmpty() }
    val desktop = Desktop(calls)
    // Dwa programy na tych samych danych mogłyby je popsuć.
    val lock = RandomAccessFile(File(dir.also(Lang::load), "lock"), "rw").channel.tryLock()
    if (lock == null) { if (!desktop.tellOther { when (order) { "--wyslij" -> it.Send(wanted, ""); "--synchronizuj" -> it.Sync(wanted[0]); else -> it.Show() } }) System.err.println(tr("SyncPhone już działa.", "SyncPhone is already running.")); exitProcess(0) }
    // Java nazywa okna od wątku, który pierwszy sięgnie po grafikę. Tylko z głównego wychodzi nazwa z pliku .desktop (StartupWMClass),
    // a bez niej pulpit nie wie, czyje to okno, i pokazuje na pasku pustą ikonę.
    Toolkit.getDefaultToolkit()
    val firstRun = !File(dir, "config.json").exists()
    LiveDesk.clean()
    val live = LiveDesk { if (System.getenv("SYNCPHONE_LOG") != null) System.err.println(it) }
    var reply by mutableStateOf<PhoneNotes.Shown?>(null)
    val notes = PhoneNotes({ desktop }) { s -> later { reply = s } }
    lateinit var node: Node
    val debug = { t: String -> if (System.getenv("SYNCPHONE_LOG") != null) System.err.println("${java.time.LocalTime.now()} $t") }
    val focus = Focus { desktop }; val guard = Guard({ node }, { desktop }, debug); val phoneCall = CallDesk({ node }, ::later)
    var warning by mutableStateOf<Guard.Warning?>(null); guard.show = { w -> later { warning = w } }
    var focused by mutableStateOf(false)
    val buttons = NoteButtons { desktop }
    val env = LinuxEnv(live, notes, focus, guard, phoneCall, buttons, { desktop }) { later { ui.movie?.pause() } }
    node = Node(dir, env)
    live.boss = object : LiveDesk.Boss {
        override fun allowed(pid: String, f: Feed) = pid in if (f == Feed.DESKTOP) node.config.viewers else node.config.controllers
        private val asking = java.util.concurrent.ConcurrentHashMap<String, Long>()
        override fun ask(l: Live, f: Feed) {
            desktop.noteShow(0, if (f == Feed.DESKTOP) tr("${l.name} chce widzieć ten ekran i sterować laptopem", "${l.name} wants to see this screen and control the laptop") else tr("${l.name} chce sterować tym laptopem", "${l.name} wants to control this laptop"), tr("Otwórz SyncPhone, żeby odpowiedzieć.", "Open SyncPhone to respond."), listOf("default" to tr("Zobacz", "View"), "zobacz" to tr("Zobacz", "View")))?.let { asking[l.pid] = it }
            later { ui.livePeer = l.pid; ui.tab(Screen.Live); visible = true; raise++ }
        }
        override fun asked(l: Live) { asking.remove(l.pid)?.let(desktop::noteClose) }
        override fun control(l: Live, f: Feed): Control { asked(l); return if (f == Feed.DESKTOP) Control(desktop, l, f, ::systemScale, { node.config.viewToken }, node::setViewToken, env::log) else Control(desktop, l, f, ::systemScale, { node.config.controlToken }, node::setControlToken, env::log) }
    }
    var newsId = 0L
    val updater = Updater(env.downloads(), System.getProperty("jpackage.app-path")) { v -> desktop.noteShow(0, tr("Nowa wersja SyncPhone $v", "New SyncPhone version $v"), tr("Jest w Pobranych. Otwórz SyncPhone, żeby ją zainstalować.", "It's in Downloads. Open SyncPhone to install it."), listOf("default" to tr("Otwórz", "Open"), "zobacz" to tr("Otwórz", "Open")))?.let { newsId = it } }
    val telephone = Telephone({ node }, { desktop }, debug)
    val host = LinuxHost(telephone, buttons, desktop, live, env.pictures(), updater) { updater.relaunch(!visible); later { exitProcess(0) } }
    if (firstRun) { node.setNewFolderRoot(node.newFolderRoot().path); host.autostart = true }
    node.start()
    ui = Ui(node, host); host.ui = ui
    desktop.publish(); guard.start(); updater.start(); telephone.start()
    ui.scope.launch(kotlinx.coroutines.Dispatchers.IO) { telephone.flow.collect { phoneCall.talk(it, telephone) } }
    focus.watch { v -> node.automat.focusSeen(v); later { focused = v } }
    notes.watch { id -> later { ui.tab(if (id == newsId) Screen.Start else Screen.Live); visible = true; raise++ } }
    when (order) { "--wyslij" -> calls.send(wanted, ""); "--synchronizuj" -> calls.sync(wanted[0]) }
    val mirror = Mirror(node, buttons) { !node.config.mirrorAway || desktop.away() }
    host.canMirror = mirror.available; buttons.refresh()
    Thread { mirror.run() }.apply { isDaemon = true; start() }
    desktop.watchDark { d -> java.awt.EventQueue.invokeLater { dark = d } }
    Runtime.getRuntime().addShutdownHook(Thread { phoneCall.close(); telephone.close(); node.close(); live.close() })

    application(exitProcessOnExit = true) {
        val s by node.flow.collectAsState()
        val lang by Lang.choice.collectAsState()
        /** Telefony, które właśnie dzwonią, żeby dało się je znaleźć. */
        var ringing by remember { mutableStateOf(emptyMap<String, Long>()) }
        val quit = { desktop.close(); node.close(); exitApplication() }
        fun page(): String? = host.clipboard().trim().takeIf { it.length < 4000 && Node.isLink(it) }
        // Błędy z menu nie mają gdzie się pokazać, więc trafiają do powiadomień.
        fun tell(f: () -> Unit) { Thread { try { f() } catch (e: SyncException) { desktop.notify("SyncPhone", e.message ?: "") } }.start() }
        /** Szybki panel: to, co z telefonem robi się najczęściej. */
        fun phone(x: Peer): List<MenuItem> {
            val on = x.id in s.online; val rings = x.id in ringing
            val quiet = s.quiet[x.id]
            return listOf(
                MenuItem(tr("Wyślij pliki na telefon…", "Send files to phone…"), icon = "document-send-symbolic", enabled = on) { later { visible = true; raise++; host.pickFiles { if (it.isNotEmpty()) { ui.outgoing.value = it; ui.sendTo = x.id; ui.tab(Screen.Send) } } } },
                MenuItem(if (rings) tr("Zatrzymaj dzwonienie", "Stop ringing") else tr("Znajdź telefon", "Find phone"), icon = "find-location-symbolic", key = "znajdź", enabled = on) { tell {
                    if (rings) { node.stopRing(x.id); later { ringing -= x.id } }
                    else { node.ring(x.id); val mark = System.nanoTime(); later { ringing += x.id to mark }; Thread.sleep(30_000); later { if (ringing[x.id] == mark) ringing -= x.id } } } },
                MenuItem(tr("Wycisz telefon", "Mute phone"), icon = "audio-volume-muted-symbolic", enabled = on, checked = quiet == true, visible = quiet != null) { tell { node.mute(x.id, quiet != true) } })
        }
        fun title(x: Peer) = x.name + if (x.id in s.online) s.battery[x.id]?.let { tr(", bateria $it%", ", battery $it%") } ?: tr(", w sieci", ", online") else tr(", poza zasięgiem", ", offline")
        fun menu(link: String?): List<MenuItem> {
            val phones = s.config.peers.filter { it.mine && it.kind == Kind.PHONE }.sortedByDescending { it.id in s.online }
            val one = phones.singleOrNull()
            return (if (one != null) listOf(MenuItem(title(one), icon = "phone-symbolic", key = one.id) { later { ui.tab(Screen.Devices); visible = true; raise++ } }, MenuItem("", true)) + phone(one)
                else phones.map { MenuItem(title(it), icon = "phone-symbolic", key = it.id, items = phone(it)) }) + (if (phones.isEmpty()) emptyList() else listOf(MenuItem("", true))) +
                MenuItem(tr("Otwórz SyncPhone", "Open SyncPhone"), icon = "window-new-symbolic") { later { visible = true; raise++ } } +
                MenuItem(tr("Więcej", "More"), items = listOfNotNull(
                    if (phones.isEmpty()) null else MenuItem(link?.let { tr("Otwórz na telefonie: ${shortLink(it)}", "Open on phone: ${shortLink(it)}") } ?: tr("Otwórz skopiowaną stronę na telefonie", "Open the copied page on phone"), key = "strona") { Thread { handOver(node, page(), desktop) }.start() },
                    if (s.config.talk == null) null else MenuItem(tr("Zadzwoń…", "Call…")) { later { ui.tab(Screen.Talk); visible = true; raise++ } },
                    MenuItem(tr("Skupienie", "Focus"), checked = focused) { Thread { node.automat.focus(!node.automat.focusOn) }.start() },
                    MenuItem(tr("Reguły", "Rules")) { later { ui.tab(Screen.Rules); visible = true; raise++ } },
                    MenuItem(if (s.config.paused) tr("Wznów synchronizację", "Resume syncing") else tr("Wstrzymaj synchronizację", "Pause syncing"), key = "pauza") { node.setPaused(!node.config.paused) },
                    MenuItem("", true), MenuItem(tr("Zakończ", "Quit")) { later { quit() } }))
        }
        val items = menu(null)
        desktop.fresh = { // Program, z którego skopiowano, może nie odpowiadać, a menu nie będzie na niego czekać.
            node.glance()
            var link: String? = null; val t0 = System.nanoTime(); Thread { link = page() }.apply { isDaemon = true; start(); join(600) }; debug("schowek ${(System.nanoTime() - t0) / 1_000_000} ms, adres: ${link != null}"); menu(link) }
        val working = s.status.values.any { it.progress != null }
        val on = s.config.peers.filter { it.id in s.online }.joinToString { it.name }
        val tip = when { s.config.paused -> tr("Wstrzymane", "Paused"); working -> tr("Kopiuję pliki", "Copying files"); on.isNotEmpty() -> tr("Połączono: $on", "Connected: $on"); else -> tr("Czekam na urządzenia w sieci", "Waiting for devices on the network") }
        LaunchedEffect(Unit) { desktop.startTray(items) }
        LaunchedEffect(lang, items.map { it.look() }, tip) { desktop.updateTray(items, !s.config.paused, tip) }

        val system by produceState(systemScale()) {
            val l = java.beans.PropertyChangeListener { value = systemScale() }
            Toolkit.getDefaultToolkit().addPropertyChangeListener(DPI, l); awaitDispose { Toolkit.getDefaultToolkit().removePropertyChangeListener(DPI, l) }
        }
        // Tekst podstawowy trochę większy niż w Ustawieniach Ubuntu przy tej samej skali ekranu.
        val scale = system * BASE * s.config.uiScale
        val screen = remember { Toolkit.getDefaultToolkit().screenSize }
        val state = rememberWindowState(size = DpSize(minOf(1180 * scale, screen.width * .92f).dp, minOf(780 * scale, screen.height * .88f).dp), position = WindowPosition(androidx.compose.ui.Alignment.Center))
        CallCards(node, phoneCall, telephone, scale, dark, figtree)
        warning?.let { LockCard(it, guard, scale, dark, figtree) }
        reply?.let { r ->
            val k = scale; val size = DpSize((460 * k).dp, (400 * k).dp)
            key(r) { Window({ reply = null }, rememberWindowState(size = size, position = WindowPosition(androidx.compose.ui.Alignment.Center)), title = tr("Odpowiedź: ${r.note.title.ifBlank { r.note.app }}", "Reply: ${r.note.title.ifBlank { r.note.app }}"), icon = remember { Desktop.trayIcon(128, true).toPainter() }, alwaysOnTop = true) {
                LaunchedEffect(Unit) { window.toFront(); window.requestFocus() }
                val d = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(d.density * k, 1f)) { SyncTheme(dark, figtree) { ReplyBox(node, r) { reply = null } } }
            } }
        }
        Window({
            visible = false; ui.movie?.pause()
            if (!desktop.hasTray) desktop.notify(tr("SyncPhone działa w tle", "SyncPhone is running in the background"), tr("Aby wrócić, uruchom program ponownie z menu aplikacji.", "To come back, start it again from the applications menu."))
        }, state, visible, "SyncPhone", remember { Desktop.trayIcon(128, true).toPainter() }, onPreviewKeyEvent = { e -> 
            if (e.type != KeyEventType.KeyDown) false
            else if (e.isCtrlPressed && (e.key == Key.Equals || e.key == Key.Plus || e.key == Key.NumPadAdd)) { ui.zoom(1); true }
            else if (e.isCtrlPressed && (e.key == Key.Minus || e.key == Key.NumPadSubtract)) { ui.zoom(-1); true }
            else if (ui.album != null && ui.confirm == null && !e.isAltPressed && e.key != Key.Escape) ui.album!!.run { touch(); when (e.key) {
                Key.F, Key.F11 -> full = !full
                Key.Spacebar, Key.K, Key.MediaPlayPause -> ui.movie?.run { if (playing) pause() else play() } ?: return@run false
                Key.DirectionLeft, Key.DirectionRight -> { val n = if (e.key == Key.DirectionLeft) -1 else 1; val m = ui.movie; if (m != null && e.isShiftPressed) m.skip(n * 10_000L) else step(n) }
                Key.DirectionUp, Key.DirectionDown -> ui.movie?.run { volume = ((volume ?: 1f) + if (e.key == Key.DirectionUp) .1f else -.1f).coerceIn(0f, 1f) } ?: return@run false
                Key.M -> ui.movie?.mute() ?: return@run false
                Key.PageUp -> step(-1); Key.PageDown -> step(1); Key.MoveHome -> show(0); Key.MoveEnd -> show(paths.lastIndex); else -> return@run false }; true }
            else e.key == Key.Escape && ui.confirm == null && ui.back() }) {
            LaunchedEffect(scale) { window.minimumSize = java.awt.Dimension(minOf((400 * scale).toInt(), screen.width / 2), minOf((520 * scale).toInt(), screen.height / 2)) }
            // Zmaksymalizowane okno wraca z pełnego ekranu zmaksymalizowane.
            var before by remember { mutableStateOf(WindowPlacement.Floating) }
            LaunchedEffect(host.full) { if (host.full) { before = state.placement; state.placement = WindowPlacement.Fullscreen } else if (state.placement == WindowPlacement.Fullscreen) state.placement = before }
            LaunchedEffect(raise) { if (raise > 0) { state.isMinimized = false; window.toFront(); window.requestFocus() } }
            val drop = remember { object : DragAndDropTarget {
                override fun onDrop(event: DragAndDropEvent): Boolean {
                    @Suppress("UNCHECKED_CAST") val files = try { event.awtTransferable.getTransferData(DataFlavor.javaFileListFlavor) as List<File> } catch (_: Exception) { return false }
                    val at = ui.stack.last()
                    if (at is Screen.OfFolder) ui.run { node.addFiles(at.id, sourcesOf(files)) } else { ui.outgoing.value = ui.outgoing.value + sourcesOf(files); ui.tab(Screen.Send) }
                    return true
                }
            } }
            val d = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(d.density * scale, 1f)) { SyncTheme(dark, figtree) { Box(Modifier.fillMaxSize().dragAndDropTarget({ it.awtTransferable.isDataFlavorSupported(DataFlavor.javaFileListFlavor) }, drop)) { App(ui) } } }
        }
    }
}

private fun shortLink(u: String) = u.substringAfter("://").removePrefix("www.").trimEnd('/').let { if (it.length > 34) it.take(33) + "…" else it }

/** Otwiera skopiowaną stronę na telefonie. */
private fun handOver(node: Node, link: String?, desktop: Desktop) {
    if (link == null) { desktop.notify(tr("Najpierw skopiuj adres strony", "Copy a page address first"), tr("Potem wybierz to jeszcze raz.", "Then choose this again.")); return }
    val phones = node.config.peers.filter { it.mine && it.kind == Kind.PHONE }; val to = phones.find { it.id in node.flow.value.online } ?: phones.firstOrNull() ?: return
    try { node.sendLink(to.id, link); desktop.notify(tr("Strona czeka na ${to.name}", "The page is waiting on ${to.name}"), shortLink(link)) } catch (e: SyncException) { desktop.notify(tr("Nie wysłano strony", "The page wasn't sent"), e.message ?: "") }
}

internal val figtree = FontFamily(Font("font/figtree_400.ttf", FontWeight.Normal), Font("font/figtree_700.ttf", FontWeight.Bold))

private const val DPI = "gnome.Xft/DPI"
private const val BASE = 1.12f

/** Skala ekranu i tekstu z ustawień systemu, której Java sama nie zauważa (np. 125% albo 200% i „Duży tekst” w Ubuntu). */
private fun systemScale(): Float {
    val java = java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration.defaultTransform.scaleX.toFloat()
    val dpi = (Toolkit.getDefaultToolkit().getDesktopProperty(DPI) as? Int)?.let { it / 1024f } ?: xrdbDpi ?: 96f
    return (dpi / 96f / java).coerceIn(.75f, 4f)
}
/** KDE i inne pulpity bez usługi XSETTINGS. */
private val xrdbDpi: Float? by lazy { try { ProcessBuilder("xrdb", "-query").start().inputStream.bufferedReader().readLines().find { it.startsWith("Xft.dpi:") }?.substringAfter(':')?.trim()?.toFloat() } catch (_: Exception) { null } }
