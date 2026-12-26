package pl.syncphone.desktop

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.*
import kotlinx.coroutines.*
import pl.syncphone.core.*
import pl.syncphone.ui.*

/** Połączenie, które właśnie trwa na telefonie. */
class CallDesk(private val node: () -> Node, private val later: (() -> Unit) -> Unit) {
    class Shown(val peer: Peer, val call: PhoneCall, val quieter: Boolean)
    var shown by mutableStateOf<Shown?>(null); private set
    /** Pisanie SMS-a nie znika razem z końcem dzwonienia. */
    var writing by mutableStateOf<Peer?>(null)
    /** Kto dzwonił do otwartego SMS-a. */
    var who by mutableStateOf("")
    private val duck = Duck()
    private var busy: String? = null
    /** Rozmowa idzie przez laptop, więc muzyka stoi, a głośność zostaje dla rozmówcy. */
    private var talking = false
    private var hushed = false
    /** Karty rozmów na laptopie, które ktoś zamknął. */
    var closed by mutableStateOf(emptySet<String>())
    private var watch: Thread? = null

    @Synchronized fun change(p: Peer, c: PhoneCall) {
        if (c.state == CallState.IDLE) { if (busy == p.id || busy == null) end(); return }
        val quieter = !talking && duck.down(); busy = p.id
        later { shown = if (c.state == CallState.RINGING) Shown(p, c, quieter) else null; if (c.state == CallState.ACTIVE) writing = null }
        if (watch == null) watch = Thread({ guard(p.id) }, "syncphone-polaczenie").apply { isDaemon = true; start() }
    }
    /** Zmiana w rozmowie prowadzonej na laptopie. */
    @Synchronized fun talk(t: TalkState, phone: Telephone) {
        val now = t.now != null && (t.here || t.now?.step == TalkStep.DIALING)
        if (now != talking) { talking = now; if (now) { duck.up(); hushed = true; phone.hush(true) } else if (busy != null) duck.down() }
        // Po oddaniu rozmowy telefonowi muzyka czeka dalej, aż rozmowa się skończy.
        if (hushed && t.now == null) { hushed = false; phone.hush(false) }
        val ids = t.calls.map { it.id }.toSet(); later { if (closed.any { it !in ids }) closed = closed.filter { it in ids }.toSet() }
    }
    private fun end() { busy = null; watch?.interrupt(); watch = null; duck.up(); later { shown = null } }
    /** Telefon mógł zniknąć z sieci w trakcie rozmowy; muzyka ma wtedy wrócić. */
    private fun guard(id: String) { try {
        var gone = 0
        while (gone < 12) { Thread.sleep(5000); gone = if (id in node().flow.value.online) 0 else gone + 1 }
        synchronized(this) { if (watch === Thread.currentThread()) { watch = null; end() } }
    } catch (_: InterruptedException) {} }
    fun hide() { shown = null }
    fun close() = duck.up()
}

/** Mała karta nad wszystkimi oknami. Bez [typing] nie zabiera klawiatury temu, co właśnie robisz. */
@Composable
private fun Card(title: String, width: Dp, scale: Float, dark: Boolean, font: FontFamily, typing: Boolean, close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    // Okno zaczyna z przybliżoną wysokością i dopasowuje się do treści. Rozmiar „nieokreślony” potrafi dać na chwilę puste okno, na którym Skia się wywraca.
    val edge = if (CLEAR) 32.dp else 0.dp
    val state = rememberWindowState(size = DpSize((width + edge) * scale, 230.dp * scale), position = WindowPosition(Alignment.TopEnd))
    Window(close, state, title = title, undecorated = true, transparent = CLEAR, resizable = false, focusable = typing, alwaysOnTop = true,
        onPreviewKeyEvent = { e -> (e.type == KeyEventType.KeyDown && e.key == Key.Escape).also { if (it) close() } }) {
        var tall by remember { mutableStateOf<Dp?>(null) }
        // Okno tuż po otwarciu zgłasza swój pierwszy rozmiar i zaciera nasz, więc ustawiamy go do skutku.
        LaunchedEffect(tall) { val h = tall ?: return@LaunchedEffect; repeat(8) { if (state.size.height != h) state.size = DpSize(state.size.width, h); delay(50) } }
        if (typing) LaunchedEffect(Unit) { window.toFront(); window.requestFocus() }
        val d = LocalDensity.current
        CompositionLocalProvider(LocalDensity provides Density(d.density * scale, 1f)) { SyncTheme(dark, font, if (CLEAR) Color.Transparent else null) {
            val box = if (CLEAR) Modifier.padding(16.dp).shadow(12.dp, R.l).clip(R.l) else Modifier
            Box(Modifier.wrapContentHeight(Alignment.Top, unbounded = true).onSizeChanged { if (it.height > 0) tall = kotlin.math.ceil(it.height / d.density).dp }) {
                Column(box.width(width).background(p.bg).border(1.dp, p.mut.copy(alpha = .25f), if (CLEAR) R.l else R.xs).padding(18.dp), Arrangement.spacedBy(14.dp), content = content) }
        } }
    }
}
private val CLEAR = java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.isWindowTranslucencySupported(java.awt.GraphicsDevice.WindowTranslucency.PERPIXEL_TRANSLUCENT)

@Composable
private fun Head(i: Ic, phone: Boolean, name: String, about: String) = Row(horizontalArrangement = Arrangement.spacedBy(13.dp), verticalAlignment = Alignment.CenterVertically) {
    Tile(i, phone); Column(Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }) { T(name, 17.sp, true, lines = 2); Mut(about, 14.sp, lines = 2) } }

private val ANSWERS = listOf("Oddzwonię za chwilę.", "Jestem na spotkaniu. Napisz, proszę.", "Już do Ciebie idę.")

@Composable
fun CallCards(node: Node, desk: CallDesk, talk: Telephone, scale: Float, dark: Boolean, font: FontFamily) {
    val scope = rememberCoroutineScope()
    var trouble by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    fun act(p: Peer, what: String, text: String? = null, done: () -> Unit) {
        if (busy) return
        busy = true; trouble = null
        scope.launch { try { withContext(Dispatchers.IO) { node.automat.callAct(p.id, what, text) }; done() } catch (e: SyncException) { trouble = e.message } finally { busy = false } }
    }
    fun act(f: () -> Unit) { if (busy) return; busy = true; trouble = null; scope.launch { try { withContext(Dispatchers.IO) { f() } } catch (e: SyncException) { trouble = e.message } finally { busy = false } } }
    val t by talk.flow.collectAsState()
    // Bluetooth wie o odebraniu od razu, a wiadomość przez Wi-Fi może się spóźnić.
    val s = desk.shown?.takeIf { t.calls.isEmpty() || t.rings != null }; val w = desk.writing; val ring = t.rings?.takeIf { it.id !in desk.closed }
    val now = t.now?.takeIf { it.id !in desk.closed && (t.here || it.step == TalkStep.DIALING) }
    if (w != null) Card("SMS", 460.dp, scale, dark, font, true, { desk.writing = null }) {
        var text by remember { mutableStateOf("") }
        val focus = remember { FocusRequester() }
        fun send(t: String) { if (t.isNotBlank()) act(w, "sms", t.trim()) { desk.writing = null; desk.hide() } }
        LaunchedEffect(Unit) { focus.requestFocus() }
        Head(Ic.Msg, true, "SMS, odbiorca: ${desk.who}", if (s != null) "Wysłanie odrzuci połączenie" else "Połączenie już się skończyło")
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { for (a in ANSWERS) Box(Modifier.fillMaxWidth().clip(R.m).background(p.card).clickable(enabled = !busy, role = Role.Button) { send(a) }.heightIn(min = 48.dp).padding(14.dp, 6.dp), Alignment.CenterStart) { T(a) } }
        Mut("Albo własna treść", 14.sp)
        Box(Modifier.fillMaxWidth().clip(R.m).border(2.dp, p.computer, R.m).heightIn(min = 48.dp).padding(14.dp, 12.dp)) {
            BasicTextField(text, { text = it }, Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = "Własna treść" }.onPreviewKeyEvent { e -> (e.type == KeyEventType.KeyDown && (e.key == Key.Enter || e.key == Key.NumPadEnter)).also { if (it) send(text) } },
                singleLine = true, cursorBrush = SolidColor(p.computer), textStyle = LocalTextStyle.current.copy(color = p.ink)) }
        trouble?.let { T(it, 14.sp, color = p.phoneInk) }
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp, Alignment.End)) { Pill("Anuluj", { desk.writing = null }, tone = Tone.Card); Pill(if (busy) "Wysyłam…" else "Wyślij", { send(text) }, icon = Ic.Send, enabled = text.isNotBlank() && !busy) }
    } else if (s != null || ring != null) Card("Połączenie", 400.dp, scale, dark, font, false, { desk.hide(); ring?.let { desk.closed += it.id } }) {
        // Nazwę zwykle zna już SyncPhone; Bluetooth podaje sam numer.
        val who = ring?.name ?: s?.call?.who ?: ring?.number?.ifEmpty { null }?.let(::phoneNumber)
        Head(Ic.Call, true, who?.let { "$it dzwoni" } ?: "Ktoś dzwoni", "Na telefon ${s?.peer?.name ?: t.phone?.name ?: ""}")
        if (s?.quieter == true) Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) { Icon(Ic.Volume, 20.dp, p.mut); T("Muzyka ściszona do końca rozmowy", 15.sp) }
        trouble?.let { T(it, 14.sp, color = p.phoneInk) }
        if (ring != null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Pill("Odbierz", { act { talk.answer(ring) } }, Modifier.weight(1f), Ic.Call); Pill("Odrzuć", { act { talk.end(ring) } }, Modifier.weight(1f), Ic.CallEnd, Tone.Card) }
        if (s != null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // Pisanie trwa dłużej niż dzwonek, więc telefon od razu milknie.
            if (s.call.canText) Pill("Odpisz", { desk.who = s.call.who ?: "nieznany numer"; desk.writing = s.peer; act(s.peer, "wycisz") {} }, Modifier.weight(1f), tone = if (ring != null) Tone.Card else Tone.Main)
            Pill("Wycisz", { act(s.peer, "wycisz") { desk.hide() } }, Modifier.weight(1f), tone = Tone.Card)
            if (s.call.canEnd && ring == null) Pill("Odrzuć", { act(s.peer, "odrzuć") { desk.hide() } }, Modifier.weight(1f), tone = Tone.Card)
        }
    }
    else if (now != null) Card("Rozmowa", 400.dp, scale, dark, font, false, { desk.closed += now.id }) {
        Row(verticalAlignment = Alignment.CenterVertically) { Box(Modifier.weight(1f)) { Head(Ic.Call, true, callName(now), when (now.step) { TalkStep.DIALING -> "Dzwonię…"; TalkStep.HELD -> "Czeka"; else -> callTime(now) }) }
            IconBtn(Ic.Close, "Schowaj kartę", { desk.closed += now.id }, size = 40.dp) }
        trouble?.let { T(it, 14.sp, color = p.phoneInk) }
        CallKeys(t, now) { f -> act { f(talk) } }
    }
    LaunchedEffect(s?.peer?.id, s?.call?.who, ring?.id, now?.id) { trouble = null }
}

@Composable
fun LockCard(w: Guard.Warning, guard: Guard, scale: Float, dark: Boolean, font: FontFamily) = Card("Blokada laptopa", 430.dp, scale, dark, font, false, guard::leave) {
    Head(Ic.Lock, false, "Laptop zablokuje się za ${Node.plural(w.left, "sekundę", "sekundy", "sekund")}", "Telefon jest już daleko")
    val front = p.computer; val back = p.card
    Canvas(Modifier.fillMaxWidth().height(8.dp)) { val r = androidx.compose.ui.geometry.CornerRadius(size.height); drawRoundRect(back, cornerRadius = r); drawRoundRect(front, size = androidx.compose.ui.geometry.Size(size.width * w.left / w.all, size.height), cornerRadius = r) }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Pill("Zostaw odblokowany", guard::leave, Modifier.weight(1f)); Pill("Zablokuj", { Thread(guard::lockNow).start() }, tone = Tone.Card) }
}
