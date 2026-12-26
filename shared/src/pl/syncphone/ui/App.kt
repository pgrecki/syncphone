package pl.syncphone.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import pl.syncphone.core.*
import java.io.File

sealed interface Screen {
    data object Start : Screen
    data object Send : Screen
    data object Live : Screen
    /** Obraz telefonu na całym ekranie. */
    data object Film : Screen
    data object Camera : Screen
    /** Telefon jako touchpad, pilot do muzyki i do prezentacji. */
    data object Control : Screen
    /** Które powiadomienia telefonu widać na laptopie. */
    data object Notes : Screen
    /** Jednorazowe dodanie wirtualnej kamery na komputerze. */
    data object CameraSetup : Screen
    data object Settings : Screen
    data object Rules : Screen
    /** Komputer: rozmowy telefonu na laptopie. */
    data object Talk : Screen
    data class RuleEdit(val id: String?) : Screen
    data object Leaving : Screen
    data object Tidying : Screen
    data object Pair : Screen
    data object Devices : Screen
    data object New : Screen
    data class OfFolder(val id: String) : Screen
    data class Sharing(val id: String) : Screen
    data class Trash(val id: String) : Screen
    data class Versions(val id: String) : Screen
    data class Accept(val folderId: String) : Screen
}

/** Stan aplikacji niezależny od okna: przeżywa obrót ekranu i zamknięcie okna do zasobnika. */
class Ui(val node: Node, val host: Host) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    var stack by mutableStateOf(listOf<Screen>(Screen.Start))
    var message by mutableStateOf<String?>(null)
    var confirm by mutableStateOf<Confirm?>(null)
    /** Pliki wybrane do wysłania, także z innych aplikacji. */
    val outgoing = MutableStateFlow<List<Source>>(emptyList())

    /** Tekst udostępniony z innej aplikacji, do wysłania zamiast schowka. */
    var sharedText by mutableStateOf<String?>(null)

    class Confirm(val title: String, val text: String, val yes: String, val action: () -> Unit)

    var renewing by mutableStateOf(false)
    /** Pliki zaznaczone w otwartym folderze. */
    var picked by mutableStateOf<Set<String>>(emptySet())
    /** Urządzenie wybrane, zanim otworzył się ekran wysyłania. */
    var sendTo by mutableStateOf<String?>(null)
    /** Folder wskazany w menedżerze plików, od którego zaczyna się ekran nowego folderu. */
    var newPath by mutableStateOf<String?>(null)

    /** Urządzenie wybrane na ekranie „Na żywo”. */
    var livePeer by mutableStateOf<String?>(null)
    /** 0 touchpad, 1 muzyka, 2 prezentacja. */
    var controlTab by mutableStateOf(0)
    /** Przyciski głośności telefonu zmieniają slajdy; false, gdy mają działać zwyczajnie. */
    fun slide(k: Int): Boolean {
        if (stack.last() != Screen.Control || controlTab != 2) return false
        val on = node.flow.value.live.entries.firstOrNull { it.value.on(Feed.CONTROL) } ?: return false
        node.live.find(on.key)?.send(LiveMsg("slide", k = k)); return true
    }
    fun live(peer: String, f: Feed, on: Boolean) { host.touched(peer, f, on); scope.launch(Dispatchers.IO) { node.live.want(peer, f, on) } }

    /** Zdjęcia oglądane na całym oknie; null, gdy podgląd jest zamknięty. */
    var album by mutableStateOf<Album?>(null)
    /** Pokazuje zdjęcie w programie razem z sąsiednimi z [around]; inne pliki otwiera system. */
    fun show(path: String, around: List<String> = listOf(path)) {
        if (!Node.isImage(path)) return open(path)
        val l = around.filter { Node.isImage(it) }
        if (album == null) album = Album(l.ifEmpty { listOf(path) }, l.indexOf(path).coerceAtLeast(0))
    }
    private var opened: Pair<String, Long>? = null
    /** Otwiera plik w innym programie; szybki drugi klik nie uruchamia go drugi raz. */
    fun open(path: String) {
        val now = System.nanoTime(); val last = opened
        if (last != null && last.first == path && now - last.second < 1_500_000_000) return
        opened = path to now; host.open(path)
    }

    fun go(s: Screen) { album = null; picked = emptySet(); if (stack.last() != s) stack = stack + s }
    fun tab(s: Screen) { album = null; picked = emptySet(); stack = if (s == Screen.Start) listOf(s) else listOf(Screen.Start, s) }
    fun back(): Boolean { if (album != null) { album = null; return true }; if (picked.isNotEmpty()) { picked = emptySet(); return true }; if (stack.size == 1) return false; stack = stack.dropLast(1); return true }

    fun run(f: suspend () -> Unit) = scope.launch(Dispatchers.IO) {
        try { f() } catch (e: SyncException) { message = e.message } catch (e: CancellationException) { throw e }
        catch (e: Exception) { message = "Coś poszło nie tak. Spróbuj jeszcze raz." }
    }

    private val sendLock = Mutex()
    /** Kolejne wysyłki czekają na swoją kolej. */
    suspend fun deliver(to: String, what: List<Source>) = sendLock.withLock { node.sendFiles(to, what) }

    fun zoom(step: Int) { val i = SIZES.indices.minBy { kotlin.math.abs(SIZES[it].second - node.config.uiScale) }; node.setUiScale(SIZES[(i + step).coerceIn(SIZES.indices)].second) }

    /** Wysyłka z menedżera plików: bez okna, jeśli wiadomo dokąd i telefon jest w sieci. */
    fun quickSend(files: List<File>, device: String?, notify: (String, String) -> Unit, open: () -> Unit) = scope.launch(Dispatchers.IO) {
        val what = sourcesOf(files)
        if (what.isEmpty()) { notify("Nie ma czego wysłać", "Wybrane foldery są puste."); return@launch }
        val phones = node.config.peers.filter { it.mine && it.kind == Kind.PHONE }
        val to = if (device != null) phones.find { it.id == device } else phones.singleOrNull()
        val there = to != null && withTimeoutOrNull(12_000) { if (to.id !in node.flow.value.online) node.recheck(); node.flow.first { to.id in it.online } } != null
        if (!there) { if (to != null) message = "${to.name} jest poza zasięgiem. Wyślij, gdy wróci do sieci."; outgoing.value = what; tab(Screen.Send); open(); return@launch }
        try {
            if (what.sumOf { it.size } > 30_000_000) notify("Wysyłam na ${to!!.name}", "${files(what.size)}, ${bytes(what.sumOf { it.size })}")
            deliver(to!!.id, what); notify("Wysłano na ${to.name}", files(what.size))
        } catch (e: SyncException) { notify("Nie wysłano na ${to!!.name}", e.message ?: "") }
    }

    fun send(to: Peer, what: List<Source>) = run { deliver(to.id, what); outgoing.value = emptyList(); message = "Wysłano: ${files(what.size)} na ${to.name}" }
    fun sendPath(path: String) { val f = File(path); outgoing.value = sourcesOf(listOf(f)); tab(Screen.Send) }
}

val SIZES = listOf("Mała" to .87f, "Zwykła" to 1f, "Duża" to 1.18f, "Największa" to 1.38f)

/** Foldery rozwija do plików z zachowaniem podfolderów. */
fun sourcesOf(files: List<File>): List<Source> = files.flatMap { f ->
    if (f.isDirectory) f.walkTopDown().onEnter { it.name != META }.filter { it.isFile }.map { FileSource(it, f.name + "/" + it.relativeTo(f).invariantSeparatorsPath) }.toList()
    else if (f.isFile) listOf(FileSource(f)) else emptyList()
}

@Composable
fun App(ui: Ui) {
    val s by ui.node.flow.collectAsState()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Skala tekstu może się zmienić bez zmiany rozmiaru okna, więc liczymy z bieżącej gęstości.
        val wide = with(LocalDensity.current) { constraints.maxWidth.toDp() } >= 760.dp
        val screen = ui.stack.last()
        LaunchedEffect(screen, s.config.folders, s.config.offers) {
            val gone = when (screen) {
                is Screen.OfFolder -> s.config.folders.none { it.id == screen.id }; is Screen.Sharing -> s.config.folders.none { it.id == screen.id }
                is Screen.Trash -> s.config.folders.none { it.id == screen.id }; is Screen.Versions -> s.config.folders.none { it.id == screen.id }
                is Screen.Accept -> s.config.offers.none { it.folderId == screen.folderId }; else -> false
            }
            if (gone) ui.tab(Screen.Start)
        }
        var known by remember { mutableStateOf(s.config.peers.map { it.id }.toSet()) }
        LaunchedEffect(s.config.peers) {
            val new = s.config.peers.find { it.id !in known }; known = s.config.peers.map { it.id }.toSet()
            if (new != null) { ui.message = "Połączono z ${new.name}"; if (new.mine && s.config.folders.isEmpty()) ui.tab(Screen.New) else if (screen == Screen.Pair) ui.tab(if (wide) Screen.Devices else Screen.Start) }
        }
        val first = s.config.peers.isEmpty() && s.config.folders.isEmpty() && screen == Screen.Start
        val body = @Composable {
            when {
                first -> PairScreen(ui, s, wide)
                screen == Screen.Start -> StartScreen(ui, s, wide)
                screen == Screen.Send -> SendScreen(ui, s, wide)
                screen == Screen.Live -> LiveScreen(ui, s, wide)
                screen == Screen.Camera -> CameraScreen(ui, s, wide)
                screen == Screen.CameraSetup -> CameraSetupScreen(ui, s, wide)
                screen == Screen.Notes -> NotesScreen(ui, s, wide)
                screen == Screen.Talk -> TalkScreen(ui, s, wide)
                screen == Screen.Rules -> RulesScreen(ui, s, wide)
                screen is Screen.RuleEdit -> RuleScreen(ui, s, screen.id, wide)
                screen == Screen.Leaving -> LeavingScreen(ui, s, wide)
                screen == Screen.Tidying -> TidyScreen(ui, s, wide)
                screen == Screen.Settings -> SettingsScreen(ui, s, wide)
                screen == Screen.Devices -> DevicesScreen(ui, s, wide)
                screen == Screen.Pair -> PairScreen(ui, s, wide)
                screen == Screen.New -> NewScreen(ui, s, wide)
                screen is Screen.OfFolder -> s.config.folders.find { it.id == screen.id }?.let { FolderScreen(ui, s, it, wide) }
                screen is Screen.Sharing -> s.config.folders.find { it.id == screen.id }?.let { SharingScreen(ui, s, it, wide) }
                screen is Screen.Trash -> s.config.folders.find { it.id == screen.id }?.let { TrashScreen(ui, s, it, wide) }
                screen is Screen.Versions -> s.config.folders.find { it.id == screen.id }?.let { VersionsScreen(ui, s, it, wide) }
                screen is Screen.Accept -> s.config.offers.find { it.folderId == screen.folderId }?.let { AcceptScreen(ui, s, it, wide) }
            }
        }
        if (screen == Screen.Film) FilmScreen(ui, s)
        else if (screen == Screen.Camera && ui.host.phone) PhoneCameraScreen(ui, s)
        else if (screen == Screen.Control) ControlScreen(ui, s)
        else if (wide) Row { Rail(ui, if (first) Screen.Pair else screen); Box(Modifier.weight(1f).fillMaxHeight()) { body() } }
        else Column {
            Box(Modifier.weight(1f)) { body() }
            if (!first && (screen == Screen.Start || screen == Screen.Send || screen == Screen.Live || screen == Screen.Rules || screen == Screen.Settings)) Tabs(ui, screen)
        }
        ui.album?.let { key(it) { Viewer(ui, it, wide) } }
        Overlays(ui, s)
    }
}

private val phoneTabs = listOf(Triple("Foldery", Ic.Folder, Screen.Start), Triple("Wyślij", Ic.Send, Screen.Send), Triple("Na żywo", Ic.Live, Screen.Live), Triple("Reguły", Ic.Rule, Screen.Rules), Triple("Ustawienia", Ic.Gear, Screen.Settings))
private val railTabs = listOf(Triple("Foldery", Ic.Folder, Screen.Start), Triple("Dodaj folder", Ic.Plus, Screen.New), Triple("Wyślij", Ic.Send, Screen.Send), Triple("Na żywo", Ic.Live, Screen.Live), Triple("Rozmowy", Ic.Call, Screen.Talk), Triple("Reguły", Ic.Rule, Screen.Rules), Triple("Urządzenia", Ic.Devices, Screen.Devices), Triple("Ustawienia", Ic.Gear, Screen.Settings))

@Composable
private fun Tabs(ui: Ui, now: Screen) = Column(Modifier.fillMaxWidth().background(p.bg)) {
    Box(Modifier.fillMaxWidth().height(1.dp).background(p.mut.copy(alpha = .2f)))
    Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 4.dp, vertical = 6.dp)) {
        for ((n, i, s) in phoneTabs) {
            val on = s == now; val c = if (on) p.computerInk else p.mut
            Column(Modifier.weight(1f).clip(R.m).clickable(role = Role.Tab) { ui.tab(s) }.heightIn(min = 56.dp), Arrangement.spacedBy(3.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
                Box(Modifier.size(54.dp, 30.dp).clip(R.s).background(if (on) p.computerTint else Color.Transparent), Alignment.Center) { Icon(i, 22.dp, c) }
                T(n, 13.sp, true, if (on) p.ink else p.mut, lines = 1)
            }
        }
    }
}

@Composable
private fun Rail(ui: Ui, now: Screen) = Column(Modifier.width(104.dp).fillMaxHeight().background(p.card).verticalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 20.dp), Arrangement.spacedBy(6.dp), Alignment.CenterHorizontally) {
    Logo(); Spacer(Modifier.height(10.dp))
    for ((n, i, s) in railTabs) {
        if (s == Screen.Talk && ui.host.talk == null) continue
        val on = s == now || s == Screen.Live && (now == Screen.Camera || now == Screen.CameraSetup) || s == Screen.Rules && (now is Screen.RuleEdit || now == Screen.Leaving || now == Screen.Tidying) || s == Screen.Devices && now == Screen.Pair || s == Screen.Start && (now is Screen.OfFolder || now is Screen.Sharing || now is Screen.Trash || now is Screen.Versions || now is Screen.Accept)
        Column(Modifier.fillMaxWidth().clip(R.m).background(if (on) p.btn else Color.Transparent).clickable(role = Role.Tab) { ui.tab(s) }.heightIn(min = 66.dp).padding(vertical = 8.dp), Arrangement.spacedBy(4.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
            Icon(i, 25.dp, if (on) p.onBtn else p.ink); T(n, 13.sp, true, if (on) p.onBtn else p.ink, lines = 1)
        }
    }
}

@Composable
private fun BoxScope.Overlays(ui: Ui, s: NodeState) {
    val prompt = s.pairing; val files = s.incoming.firstOrNull(); val ask = ui.confirm
    when {
        prompt != null -> Sheet({}) {
            H1(prompt.code, 44.sp); T("Czy ${prompt.name} pokazuje ten sam kod?")
            if (prompt.waiting) Mut("Teraz potwierdź na drugim urządzeniu.")
            else Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Pill("Nie", { ui.node.answerPairing(false) }, tone = Tone.Card); Pill("Tak, połącz", { ui.node.answerPairing(true) }, Modifier.weight(1f))
            }
        }
        files != null -> Sheet({}) {
            H1("${files.from} wysyła Ci pliki", 26.sp); Mut(files.names.take(4).joinToString("\n") + if (files.names.size > 4) "\n…" else "", lines = 6); T(bytes(files.bytes), bold = true)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Pill("Odrzuć", { ui.node.answerIncoming(files.key, false) }, tone = Tone.Card); Pill("Przyjmij", { ui.node.answerIncoming(files.key, true) }, Modifier.weight(1f))
            }
        }
        ask != null -> Sheet({ ui.confirm = null }) {
            H1(ask.title, 26.sp); Mut(ask.text, lines = 8)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { Pill("Anuluj", { ui.confirm = null }, tone = Tone.Card); Pill(ask.yes, { ui.confirm = null; ask.action() }, Modifier.weight(1f)) }
        }
    }
    val m = ui.message
    if (m != null) {
        LaunchedEffect(m) { delay(5000); if (ui.message == m) ui.message = null }
        Box(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(20.dp).padding(bottom = 64.dp).widthIn(max = 520.dp).clip(R.l).background(p.btn).clickable { ui.message = null }.padding(18.dp, 14.dp)) {
            CompositionLocalProvider(LocalContentColor provides p.onBtn) { T(m, 15.sp, true) }
        }
    }
}
