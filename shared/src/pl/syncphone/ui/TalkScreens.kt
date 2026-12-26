package pl.syncphone.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.*
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import pl.syncphone.core.*

/** „+48 600 700 800”: tak, jak czyta się polskie numery; inne zostają bez zmian. */
fun phoneNumber(n: String): String {
    val d = n.removePrefix("+48"); val pl = d.length == 9 && d.all { it.isDigit() } && (n.startsWith("+48") || n.length == 9)
    return if (pl) (if (n.startsWith("+")) "+48 " else "") + d.chunked(3).joinToString(" ") else n
}
/** Kto jest po drugiej stronie. */
fun callName(c: TalkCall) = c.name ?: c.number.ifEmpty { null }?.let(::phoneNumber) ?: "Nieznany numer"

/** Czas rozmowy, co sekundę nowy. */
@Composable
fun callTime(c: TalkCall): String {
    val now by produceState(System.currentTimeMillis(), c.id) { while (true) { value = System.currentTimeMillis(); delay(1000 - System.currentTimeMillis() % 1000) } }
    val s = ((now - c.since) / 1000).coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

@Composable
private fun Knob(i: Ic, name: String, on: Boolean, modifier: Modifier, onClick: () -> Unit) = Column(
    modifier.clip(R.m).background(if (on) p.btn else p.card).clickable(role = Role.Button, onClick = onClick).heightIn(min = 64.dp).padding(6.dp, 9.dp), Arrangement.spacedBy(5.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
    Icon(i, 23.dp, if (on) p.onBtn else p.ink); T(name, 13.sp, true, if (on) p.onBtn else p.ink, lines = 1) }

/** Przyciski trwającej rozmowy, te same w oknie i na karcie. */
@Composable
fun CallKeys(t: TalkState, c: TalkCall, act: ((Talk) -> Unit) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    var keys by remember(c.id) { mutableStateOf(false) }
    val talking = c.step != TalkStep.DIALING
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (t.here) Knob(if (t.muted) Ic.MicOff else Ic.Mic, if (t.muted) "Wyciszony" else "Mikrofon", t.muted, Modifier.weight(1f)) { act { it.mute(!t.muted) } }
        if (talking) Knob(Ic.Dots, "Klawiatura", keys, Modifier.weight(1f)) { keys = !keys }
        if (talking) Knob(if (t.here) Ic.Phone else Ic.Laptop, if (t.here) "Do telefonu" else "Na laptop", false, Modifier.weight(1f)) { act { it.move(!t.here) } }
    }
    if (keys && talking) Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { for (r in listOf("123", "456", "789", "*0#")) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (k in r) Box(Modifier.weight(1f).height(44.dp).clip(R.m).background(p.card).clickable(role = Role.Button) { act { it.tone(k) } }, Alignment.Center) { T("$k", 19.sp, true) } } }
    t.held?.let { h -> Row(Modifier.fillMaxWidth().clip(R.m).background(p.card).padding(12.dp, 6.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { T(callName(h), 15.sp, true, lines = 1); Mut("Czeka", 13.sp) }; Pill("Zamień", { act { it.swap() } }, tone = Tone.Tint) } }
    Pill("Zakończ", { act { it.end(c) } }, Modifier.fillMaxWidth(), Ic.CallEnd, big = true)
}

/** Rozmowy telefonu prowadzone na laptopie. */
@Composable
fun TalkScreen(ui: Ui, s: NodeState, wide: Boolean) {
    val talk = ui.host.talk ?: return
    val t by talk.flow.collectAsState()
    DisposableEffect(Unit) { talk.watch(true); onDispose { talk.watch(false) } }
    fun act(f: (Talk) -> Unit) { ui.run { f(talk) } }
    val phone = t.phone
    Page(ui, wide, "Rozmowy", back = false, actions = {
        if (phone != null) Row(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, Arrangement.spacedBy(9.dp), Alignment.CenterVertically) { Icon(Ic.Phone, 24.dp, if (t.phase == TalkPhase.ON) p.phone else p.mut)
            Column { T(phone.name, 15.sp, true, lines = 1); Mut(when (t.phase) { TalkPhase.ON -> "Połączony przez Bluetooth"; TalkPhase.CONNECTING -> "Łączę przez Bluetooth…"; else -> "Poza zasięgiem Bluetooth" }, 14.sp) } }
    }) {
        if (phone == null) { Setup(ui, t, ::act); return@Page }
        Split(wide, 32.dp, {
            val now = t.now; val ring = t.rings
            if (ring != null) Column(Modifier.fillMaxWidth().clip(R.l).background(p.phoneTint).padding(18.dp), Arrangement.spacedBy(14.dp)) {
                Caller(callName(ring), "Dzwoni")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Pill("Odbierz", { act { it.answer(ring) } }, Modifier.weight(1f), Ic.Call, big = true); Pill("Odrzuć", { act { it.end(ring) } }, Modifier.weight(1f), Ic.CallEnd, Tone.Card, true) }
            }
            if (now != null) Column(Modifier.fillMaxWidth().clip(R.l).background(p.computerTint).padding(18.dp), Arrangement.spacedBy(14.dp)) {
                Caller(callName(now), when { now.step == TalkStep.DIALING -> "Dzwonię…"; now.step == TalkStep.HELD -> "Czeka"; t.here -> callTime(now); else -> "Trwa w telefonie, " + callTime(now) }); CallKeys(t, now, ::act)
            }
            if (now == null && ring == null) Dial(ui, s, t.phase == TalkPhase.ON, ::act)
        }, {
            H2("Telefon")
            Column(Modifier.fillMaxWidth().clip(R.l).background(p.card).padding(horizontal = 14.dp, vertical = 4.dp)) { Row(horizontalArrangement = Arrangement.spacedBy(13.dp), verticalAlignment = Alignment.CenterVertically) { Tile(Ic.Call, true, t.phase == TalkPhase.ON)
                Box(Modifier.weight(1f)) { Tick("Rozmowy na tym laptopie", phone.name, true) { act { it.use(null) } } } } }
            if (t.phase == TalkPhase.AWAY) Mut("Łączę się sam, gdy telefon jest blisko i ma włączony Bluetooth.")
            H2("Dobrze wiedzieć")
            for ((i, x) in listOf(Ic.Volume to "Gdy telefon jest połączony, dźwięk rozmów idzie przez laptop, także gdy odbierzesz w telefonie. Wróci do niego po naciśnięciu „Do telefonu”.", Ic.Mic to "Laptop używa mikrofonu i głośników wybranych w ustawieniach dźwięku. Ze słuchawkami rozmówca nie usłyszy echa.", Ic.Note to "Jeśli muzyka z telefonu zacznie grać na laptopie, wyłącz „Dźwięk multimediów” przy tym laptopie w ustawieniach Bluetooth telefonu."))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { Icon(i, 22.dp, p.mut); Mut(x, 14.sp, Modifier.weight(1f)) }
        })
    }
}

@Composable
private fun Caller(name: String, about: String) = Row(horizontalArrangement = Arrangement.spacedBy(13.dp), verticalAlignment = Alignment.CenterVertically) { Box(Modifier.size(46.dp).clip(R.m).background(p.bg), Alignment.Center) { Icon(Ic.Call, 26.dp, p.phone) }; Column(Modifier.weight(1f)) { T(name, 21.sp, true, lines = 1); T(about, 15.sp) } }

/** Numer albo szukanie w kontaktach telefonu. */
@Composable
private fun Dial(ui: Ui, s: NodeState, ready: Boolean, act: ((Talk) -> Unit) -> Unit) {
    var text by remember { mutableStateOf("") }
    var found by remember { mutableStateOf<List<Person>?>(emptyList()) }
    var asking by remember { mutableStateOf(false) }
    val online = s.config.peers.any { it.mine && it.kind == Kind.PHONE && it.id in s.online }
    val number = text.trim().takeIf { x -> x.count { it.isDigit() } >= 2 && x.none { it.isLetter() } }
    fun dial(n: String) { if (ready) { act { it.dial(n) }; text = "" } }
    LaunchedEffect(text, online) {
        val q = text.trim(); if (q.length < 2 || !online) { found = emptyList(); asking = false; return@LaunchedEffect }
        delay(250); asking = true; found = withContext(Dispatchers.IO) { ui.node.automat.people(q) }; asking = false
    }
    Field("Zadzwoń", text, { text = it }, Modifier.onPreviewKeyEvent { e -> (e.type == KeyEventType.KeyDown && (e.key == Key.Enter || e.key == Key.NumPadEnter) && number != null).also { if (it) dial(number!!) } }, "Numer albo nazwa kontaktu") {
        if (number != null) Pill("Zadzwoń", { dial(number) }, icon = Ic.Call, enabled = ready) }
    val l = found
    when {
        text.trim().length < 2 -> Mut(if (!ready) "Dzwonić można, gdy telefon jest połączony przez Bluetooth." else "Wpisz numer albo początek imienia. Kontakty podpowiada telefon.", 14.sp)
        !online -> Mut("Telefon jest poza siecią, więc nie podpowie kontaktów. Numer możesz wpisać.", 14.sp)
        l == null -> Mut("Telefon nie podał kontaktów. Otwórz w nim SyncPhone i pozwól na odczyt kontaktów.", 14.sp)
        l.isEmpty() -> if (!asking && number == null) Mut("Nie ma takiego kontaktu.", 14.sp)
        else -> Group(*l.map<Person, @Composable () -> Unit> { x -> { Row(Modifier.fillMaxWidth().padding(14.dp, 9.dp), Arrangement.spacedBy(13.dp), Alignment.CenterVertically) { Avatar(x.name, true)
            Column(Modifier.weight(1f)) { T(x.name, bold = true, lines = 1); Mut(phoneNumber(x.number), 14.sp, lines = 1) }; Pill("Zadzwoń", { dial(x.number) }, icon = Ic.Call, tone = Tone.Tint, enabled = ready) } } }.toTypedArray())
    }
}

/** Pierwsze włączenie: mówi, czego jeszcze brakuje, i samo zauważa, gdy to się pojawi. */
@Composable
private fun Setup(ui: Ui, t: TalkState, act: ((Talk) -> Unit) -> Unit) = Column(Modifier.widthIn(max = 720.dp), Arrangement.spacedBy(20.dp)) {
    val open = @Composable { Pill("Ustawienia Bluetooth", { act { it.settings() } }, icon = Ic.Gear, big = true) }
    Column(Modifier.fillMaxWidth().clip(R.l).background(p.computerTint).padding(24.dp), Arrangement.spacedBy(12.dp)) {
        H1("Odbieraj telefon na laptopie", 27.sp); T("Dzwoniący pojawi się na ekranie, a rozmowę poprowadzisz przez mikrofon i głośniki laptopa. Telefon może leżeć w drugim pokoju.") }
    when (t.phase) {
        TalkPhase.OLD -> { H2("Ten system jeszcze tego nie umie"); T(if (t.version != null) "Dźwiękiem zajmuje się tu PipeWire ${t.version}, a rozmowy działają od wersji 1.4. Ma ją Ubuntu od wydania 25.10." else "Rozmowy potrzebują PipeWire od wersji 1.4. Ma go Ubuntu od wydania 25.10.") }
        TalkPhase.NO_SOUND -> { H2("Brakuje obsługi Bluetooth w dźwięku"); T("Zainstaluj pakiet libspa-0.2-bluetooth i uruchom laptop ponownie.") }
        TalkPhase.NO_BLUETOOTH -> { H2("Włącz Bluetooth w laptopie"); open() }
        TalkPhase.NO_PHONE -> { H2("Sparuj telefon przez Bluetooth")
            for ((i, x) in listOf("Otwórz ustawienia Bluetooth na laptopie i w telefonie.", "Wybierz telefon na liście w laptopie.", "Potwierdź ten sam kod na obu ekranach i wróć tutaj.").withIndex())
                Row(horizontalArrangement = Arrangement.spacedBy(13.dp), verticalAlignment = Alignment.CenterVertically) { Box(Modifier.size(34.dp).clip(R.s).background(p.computerTint), Alignment.Center) { T("${i + 1}", 16.sp, true, p.computerInk) }; T(x, modifier = Modifier.weight(1f)) }
            open(); Mut("Wystarczy raz. Potem laptop i telefon łączą się same.", 14.sp) }
        TalkPhase.CHECKING -> Mut("Sprawdzam Bluetooth…")
        else -> { H2(if (t.phones.size == 1) "Twój telefon jest gotowy" else "Wybierz telefon")
            Group(*t.phones.map<TalkPhone, @Composable () -> Unit> { x -> { Row(Modifier.fillMaxWidth().padding(14.dp, 9.dp), Arrangement.spacedBy(13.dp), Alignment.CenterVertically) { Tile(Ic.Phone, true); T(x.name, bold = true, modifier = Modifier.weight(1f), lines = 1); Pill("Włącz rozmowy", { act { it.use(x) } }, icon = Ic.Call) } } }.toTypedArray()) }
    }
}
