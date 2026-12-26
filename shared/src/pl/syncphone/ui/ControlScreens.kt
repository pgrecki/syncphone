package pl.syncphone.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import pl.syncphone.core.*

/** Wejście do sterowania na ekranie „Na żywo” w telefonie. */
@Composable
internal fun ControlRow(ui: Ui, x: Peer) = Row(Modifier.fillMaxWidth().clip(R.l).background(p.card).clickable(role = Role.Button) { ui.livePeer = x.id; ui.go(Screen.Control) }.padding(14.dp), Arrangement.spacedBy(13.dp), Alignment.CenterVertically) {
    Tile(Ic.Pad, false); Column(Modifier.weight(1f)) { T("Steruj laptopem", bold = true); Mut("Touchpad, muzyka i prezentacje", 14.sp) }; Icon(Ic.Go, 22.dp, p.mut)
}

/** Laptop: telefon prosi o sterowanie. */
@Composable
internal fun ControlQuestion(ui: Ui, s: NodeState, x: Peer) = BoxWithConstraints {
    val allowed = x.id in s.config.controllers
    val picture = @Composable { m: Modifier -> Row(m.height(330.dp).clip(R.l).background(p.computerTint), Arrangement.spacedBy(20.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
        Icon(Ic.Phone, 92.dp, p.computerInk); Icon(Ic.Go, 40.dp, p.computerInk); Icon(Ic.Laptop, 124.dp, p.computerInk) } }
    val words = @Composable { m: Modifier -> Column(m, Arrangement.spacedBy(18.dp)) {
        if (allowed) {
            H1("Potwierdź w oknie systemu", 27.sp); T("Linux pyta o to osobno. Włącz tam „Zdalne sterowanie” i kliknij „Udostępnij”. Następnym razem ${x.name} połączy się od razu.")
            Row { Pill("Anuluj", { ui.host.answerControl(x.id, false) }, tone = Tone.Card, big = true) }
        } else {
            H1("${x.name} chce sterować tym laptopem", 27.sp); T("Telefon będzie mógł:")
            for ((i, t) in listOf(Ic.Pad to "Ruszać myszą i pisać na klawiaturze.", Ic.Note to "Zmieniać muzykę i głośność.", Ic.Show to "Przełączać slajdy w prezentacji.")) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { Icon(i, 22.dp, p.computer); T(t) }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { Pill("Zezwól", { ui.host.answerControl(x.id, true) }, big = true); Pill("Odrzuć", { ui.host.answerControl(x.id, false) }, tone = Tone.Card, big = true) }
            Mut("Laptop zapamięta tę zgodę. Cofniesz ją w Ustawieniach.", 14.sp)
        }
    } }
    if (maxWidth >= 640.dp) Row(Modifier.widthIn(max = 940.dp), Arrangement.spacedBy(36.dp), Alignment.CenterVertically) { picture(Modifier.weight(5f)); words(Modifier.weight(6f)) } else words(Modifier.fillMaxWidth())
}

/** Laptop: ktoś właśnie steruje. */
@Composable
internal fun Controlled(ui: Ui, x: Peer) = Row(Modifier.fillMaxWidth().clip(R.l).background(p.computerTint).padding(14.dp), Arrangement.spacedBy(13.dp), Alignment.CenterVertically) {
    Icon(Ic.Pad, 26.dp, p.computerInk); T("${x.name} steruje tym laptopem", bold = true, color = p.computerInk, modifier = Modifier.weight(1f)); Pill("Zakończ", { ui.live(x.id, Feed.CONTROL, false) }, tone = Tone.Card)
}

@Composable
internal fun ControlScreen(ui: Ui, s: NodeState) {
    val x = s.config.peers.filter { it.mine && it.kind == Kind.COMPUTER }.let { l -> l.find { it.id == ui.livePeer } ?: l.firstOrNull() }
    if (x == null) { LaunchedEffect(Unit) { ui.back() }; return }
    val live = s.live[x.id] ?: LiveState(); val v = live.of(Feed.CONTROL); val desk = live.desk
    fun send(m: LiveMsg) { ui.node.live.find(x.id)?.send(m) }
    DisposableEffect(x.id) { ui.live(x.id, Feed.CONTROL, true); onDispose { ui.live(x.id, Feed.CONTROL, false) } }
    DisposableEffect(Unit) { ui.host.awake(true); onDispose { ui.host.awake(false) } }
    BoxWithConstraints(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
        val low = maxHeight < 420.dp && maxWidth > maxHeight
        Column(Modifier.fillMaxSize().padding(20.dp, if (low) 8.dp else 14.dp), Arrangement.spacedBy(if (low) 10.dp else 14.dp)) {
            val tabs = @Composable { m: Modifier -> Tabs3(ui, m) }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                IconBtn(Ic.Back, "Wróć", { ui.back() }, p.card)
                Column(if (low) Modifier else Modifier.weight(1f)) { H1("Steruj laptopem", 22.sp, lines = 1); Mut(x.name + if (live.lost) ", sieć zniknęła na chwilę" else if (x.id in s.online || v.phase == Phase.ON) ", w domowej sieci" else ", poza zasięgiem", 14.sp, lines = 1) }
                if (low && v.phase == Phase.ON) tabs(Modifier.weight(1f))
            }
            if (v.phase != Phase.ON) { Waiting(ui, x, v, Modifier.weight(1f)); return@Column }
            if (!low) tabs(Modifier.fillMaxWidth())
            val stop = if (desk?.locked == true) "Laptop jest zablokowany. Odblokuj go na miejscu." else if (desk?.hands == false) "Ten pulpit Linuxa nie pozwala sterować myszą z zewnątrz. Muzyka i głośność działają." else null
            when (ui.controlTab) {
                0 -> if (stop != null) Notice(stop, Modifier.weight(1f)) else Pad(low, Modifier.weight(1f), ::send)
                1 -> Player(ui, x, live, desk ?: Desk(), low, Modifier.weight(1f), ::send)
                else -> if (stop != null) Notice(stop, Modifier.weight(1f)) else Slides(low, Modifier.weight(1f), ::send)
            }
        }
    }
}

@Composable
private fun Tabs3(ui: Ui, m: Modifier) = Row(m.clip(R.l).background(p.card).padding(4.dp), Arrangement.spacedBy(4.dp)) {
    for ((k, n) in listOf(Ic.Pad to "Touchpad", Ic.Note to "Muzyka", Ic.Show to "Prezentacja").withIndex()) {
        val on = ui.controlTab == k; val c = if (on) p.onBtn else p.ink
        Row(Modifier.weight(if (k == 2) 1.18f else 1f).height(48.dp).clip(R.s).background(if (on) p.btn else Color.Transparent).selectable(on, role = Role.Tab) { ui.controlTab = k }, Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) { Icon(n.first, 18.dp, c); T(n.second, 14.sp, true, c, lines = 1) }
    }
}

@Composable
private fun Notice(t: String, m: Modifier) = Column(m.fillMaxWidth().clip(R.l).background(p.phoneTint).padding(24.dp), Arrangement.spacedBy(12.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) { Icon(Ic.Lock, 36.dp, p.phoneInk); Centered(t, 17.sp, p.phoneInk) }

@Composable
private fun Centered(t: String, size: androidx.compose.ui.unit.TextUnit, color: Color, bold: Boolean = false) =
    androidx.compose.material3.Text(t, Modifier.widthIn(max = 280.dp), color = color, fontSize = size, lineHeight = size * 1.35, textAlign = TextAlign.Center, fontWeight = if (bold) androidx.compose.ui.text.font.FontWeight.Bold else null)

@Composable
private fun Waiting(ui: Ui, x: Peer, v: FeedState, m: Modifier) = Column(m.fillMaxWidth(), Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
    // Przy zapamiętanej zgodzie łączy się od razu, więc prośba nie powinna mignąć.
    var slow by remember { mutableStateOf(false) }
    LaunchedEffect(v.phase) { slow = false; delay(900); slow = true }
    if (v.phase == Phase.ASKING || v.why == null) {
        Icon(Ic.Laptop, 72.dp, p.computer); Centered(if (slow) "Potwierdź na laptopie" else "Łączę z laptopem", 22.sp, p.ink, true)
        if (slow) Centered("Na ekranie ${x.name} pojawiła się prośba. Zgodę wystarczy dać raz.", 15.sp, p.mut)
    } else {
        Icon(Ic.Laptop, 72.dp, p.mut)
        Centered(when (v.why) { Why.DENIED -> "Na laptopie nie było zgody."; Why.SILENT, Why.UNSUPPORTED -> "Laptop nie odpowiedział. Sprawdź, czy ma SyncPhone 2.2 lub nowszy."; Why.ENDED -> "Sterowanie zakończono na laptopie."; else -> "Połączenie z ${x.name} zostało przerwane." }, 17.sp, p.ink)
        Pill("Spróbuj jeszcze raz", { ui.live(x.id, Feed.CONTROL, true) }, big = true)
    }
}

// ---- touchpad ----

@Composable
private fun Pad(low: Boolean, m: Modifier, send: (LiveMsg) -> Unit) {
    var typing by remember { mutableStateOf(false) }
    val area = @Composable { k: Modifier -> Touch(k, typing || low, send) }
    val keys = @Composable { k: Modifier -> Row(k, Arrangement.spacedBy(10.dp)) { Held("Lewy", Modifier.weight(1f)) { send(LiveMsg("btn", k = 1, on = it)) }; Held("Prawy", Modifier.weight(1f)) { send(LiveMsg("btn", k = 3, on = it)) } } }
    if (low && !typing) Row(m, Arrangement.spacedBy(12.dp)) {
        area(Modifier.weight(1f).fillMaxHeight())
        Column(Modifier.width(230.dp).fillMaxHeight(), Arrangement.spacedBy(10.dp)) { keys(Modifier.weight(1f)); Pill("Pisz na laptopie", { typing = true }, Modifier.fillMaxWidth(), Ic.Keys, big = true) }
    } else Column(m, Arrangement.spacedBy(12.dp)) {
        area(Modifier.weight(1f).fillMaxWidth())
        if (typing) Typing(send) { typing = false } else { keys(Modifier.height(60.dp)); Pill("Pisz na laptopie", { typing = true }, Modifier.fillMaxWidth(), Ic.Keys, big = true) }
    }
}

/** Przycisk myszy: działa też przytrzymany, gdy drugi palec przesuwa kursor. */
@Composable
private fun Held(name: String, m: Modifier, press: (Boolean) -> Unit) {
    var down by remember { mutableStateOf(false) }; val now by rememberUpdatedState(press)
    DisposableEffect(Unit) { onDispose { if (down) now(false) } }
    Box(m.fillMaxHeight().clip(R.l).background(if (down) p.computerTint else p.card).semantics { contentDescription = "$name przycisk myszy" }
        .pointerInput(Unit) { awaitEachGesture { awaitFirstDown().consume(); down = true; now(true); try { do { val e = awaitPointerEvent(); e.changes.forEach { it.consume() } } while (e.changes.any { it.pressed }) } finally { down = false; now(false) } } }, Alignment.Center) { T(name, 14.sp, true, if (down) p.computerInk else p.ink) }
}

@Composable
private fun Touch(m: Modifier, small: Boolean, send: (LiveMsg) -> Unit) {
    val now by rememberUpdatedState(send); val feel = LocalHapticFeedback.current
    Column(m.clip(R.l).background(p.computerTint).semantics { contentDescription = "Touchpad" }.pointerInput(Unit) {
        val slop = 8.dp.toPx()
        awaitEachGesture {
            val first = awaitFirstDown(); first.consume()
            var fingers = 1; var road = Offset.Zero; var moved = false; var held = false; val start = first.uptimeMillis; var end = start; var last = start
            try {
                while (true) {
                    // Przytrzymany palec chwyta, tak jak wciśnięty lewy przycisk.
                    val e = if (moved || held || fingers > 1) awaitPointerEvent() else try { withTimeout(maxOf(1, HOLD - (last - start))) { awaitPointerEvent() } } catch (_: PointerEventTimeoutCancellationException) { held = true; feel.performHapticFeedback(HapticFeedbackType.LongPress); now(LiveMsg("btn", k = 1, on = true)); continue }
                    val on = e.changes.filter { it.pressed }; fingers = maxOf(fingers, on.size)
                    val t = e.changes.first().uptimeMillis; val step = maxOf(1, t - last); last = t; end = t
                    if (on.isEmpty()) { e.changes.forEach { it.consume() }; break }
                    val d = on.fold(Offset.Zero) { a, c -> a + c.positionChange() } / on.size.toFloat(); e.changes.forEach { it.consume() }
                    road += d
                    if (!moved && road.getDistance() > slop) moved = true
                    if ((moved || held) && d != Offset.Zero) {
                        val x = d.x / density; val y = d.y / density
                        if (fingers > 1) { if (on.size > 1) now(LiveMsg("scroll", x = -x, y = -y)) }
                        // Szybki ruch przenosi dalej, powolny jest dokładny.
                        else { val k = 1.1f + minOf(2.4f, (Offset(x, y).getDistance() / step) * 1.7f); now(LiveMsg("move", x = x * k, y = y * k)) }
                    }
                }
            } finally { if (held) now(LiveMsg("btn", k = 1, on = false)) }
            if (!moved && !held && end - start < HOLD) now(LiveMsg("click", k = if (fingers > 1) 3 else 1))
        }
    }.padding(24.dp), Arrangement.spacedBy(12.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        if (!small) Icon(Ic.Mouse, 40.dp, p.computerInk)
        Centered("Przesuwaj palcem", 18.sp, p.computerInk, true)
        if (!small) Centered("Stuknięcie to kliknięcie. Dwa palce przewijają stronę.", 15.sp, p.computerInk)
    }
}
private const val HOLD = 450L

/** Zamienia zmianę tekstu w polu na to, co trzeba nacisnąć na laptopie: ile razy skasować i co dopisać. */
internal fun typed(old: String, new: String): Pair<Int, String> {
    var i = 0; while (i < old.length && i < new.length && old[i] == new[i]) i++
    // Emoji składa się z kilku znaków, których nie wolno rozciąć.
    while (i > 0 && (i < old.length && old[i].isLowSurrogate() || i < new.length && new[i].isLowSurrogate())) i--
    val gone = old.substring(i); return gone.codePointCount(0, gone.length) to new.substring(i)
}

@Composable
private fun Typing(send: (LiveMsg) -> Unit, close: () -> Unit) {
    val focus = remember { FocusRequester() }
    // Pierwszy znak jest niewidoczny: gdy zniknie, to znaczy, że naciśnięto Backspace w pustym polu.
    val mark = "\u200b"; val empty = TextFieldValue(mark, TextRange(1))
    var v by remember { mutableStateOf(empty) }
    LaunchedEffect(Unit) { focus.requestFocus() }
    fun change(n: TextFieldValue) {
        val raw = n.text; val old = v.text; val end = TextRange(raw.length)
        if (raw == old) { v = n.copy(selection = end); return }
        val whole = raw.startsWith(mark)
        val (gone, more) = if (whole) typed(old, raw) else if (old == mark && raw.isEmpty()) 1 to "" else typed(old.drop(1), raw)
        repeat(minOf(gone, 500)) { send(LiveMsg("press", k = BACKSPACE)) }
        more.replace(mark, "").let { if (it.isNotEmpty()) send(LiveMsg("text", s = it)) }
        v = if ('\n' in raw) empty else if (whole) n.copy(selection = end) else TextFieldValue(mark + raw, TextRange(raw.length + 1))
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).heightIn(min = 50.dp).clip(R.m).border(2.dp, p.computer, R.m).padding(14.dp, 12.dp), Alignment.CenterStart) {
                BasicTextField(v, ::change, Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = "Tekst dla laptopa" }, maxLines = 2, cursorBrush = SolidColor(p.computer), textStyle = LocalTextStyle.current.copy(color = p.ink),
                    keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, imeAction = ImeAction.None)) { inner -> if (v.text == mark) Mut("Od razu widać to na laptopie", 16.sp, lines = 1); inner() }
            }
            IconBtn(Ic.Close, "Zamknij klawiaturę", close, p.card, size = 50.dp)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((n, k) in listOf("Esc" to 0xff1b, "Tab" to 0xff09, "Enter" to 0xff0d)) Key(Modifier.weight(1.3f), { send(LiveMsg("press", k = k)); if (k == 0xff0d) v = empty }) { T(n, 14.sp, true, lines = 1) }
            for ((i, n, k) in listOf(Triple(Ic.Back, "W lewo", 0xff51), Triple(Ic.Go, "W prawo", 0xff53))) Key(Modifier.weight(1f), { send(LiveMsg("press", k = k)); v = empty }) { Icon(i, 20.dp, label = n) }
            for ((n, k, d) in listOf(Triple("W górę", 0xff52, 180f), Triple("W dół", 0xff54, 0f))) Key(Modifier.weight(1f), { send(LiveMsg("press", k = k)); v = empty }) { Box(Modifier.rotate(d)) { Icon(Ic.Down, 20.dp, label = n) } }
        }
    }
}
private const val BACKSPACE = 0xff08

@Composable
private fun Key(m: Modifier, press: () -> Unit, inside: @Composable () -> Unit) = Box(m.height(46.dp).clip(R.m).background(p.card).clickable(role = Role.Button, onClick = press), Alignment.Center) { inside() }

// ---- muzyka ----

@Composable
private fun Big(i: Ic, name: String, m: Modifier, main: Boolean = false, press: () -> Unit) = Box(m.height(64.dp).clip(R.l).background(if (main) p.btn else p.card).clickable(role = Role.Button, onClick = press), Alignment.Center) { Icon(i, if (main) 30.dp else 28.dp, if (main) p.onBtn else p.ink, name) }

@Composable
private fun Player(ui: Ui, x: Peer, live: LiveState, d: Desk, low: Boolean, m: Modifier, send: (LiveMsg) -> Unit) {
    var art by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(live.art) { art = live.art?.let { a -> withContext(Dispatchers.Default) { try { ui.host.decode(java.util.Base64.getDecoder().decode(a)) } catch (_: Exception) { null } } } }
    val on = d.app.isNotEmpty()
    val cover = @Composable { k: Modifier -> Box(k.clip(R.l).background(p.computerTint), Alignment.Center) { val b = art; if (b != null && on) Image(b, "Okładka", Modifier.fillMaxSize(), contentScale = ContentScale.Crop) else Icon(Ic.Note, 72.dp, p.computerInk) } }
    val rest = @Composable { k: Modifier -> Column(k, Arrangement.spacedBy(if (low) 10.dp else 18.dp)) {
        Column { H1(if (on) d.title.ifEmpty { d.app } else "Nic teraz nie gra", if (low) 20.sp else 24.sp, lines = 2); Mut(if (!on) "Włącz muzykę albo film na laptopie." else if (d.artist.isEmpty()) "W ${d.app}" else "${d.artist}, w ${d.app}", lines = 1) }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Big(Ic.Prev, "Poprzedni utwór", Modifier.weight(1f)) { send(LiveMsg("media", s = "prev")) }
            Big(if (d.playing) Ic.Pause else Ic.Play, if (d.playing) "Wstrzymaj" else "Odtwórz", Modifier.weight(1f), true) { send(LiveMsg("media", s = "play")) }
            Big(Ic.Next, "Następny utwór", Modifier.weight(1f)) { send(LiveMsg("media", s = "next")) }
        }
        d.volume?.let { real ->
            var v by remember { mutableStateOf(real) }; var mine by remember { mutableStateOf(0L) }
            // Dopóki palec trzyma suwak, nie cofa go spóźniona odpowiedź laptopa.
            LaunchedEffect(real, mine) { delay(maxOf(0, mine + 2000 - System.currentTimeMillis())); v = real }
            Row(Modifier.fillMaxWidth().clip(R.l).background(p.card).padding(14.dp, 10.dp), Arrangement.spacedBy(13.dp), Alignment.CenterVertically) {
                Tile(Ic.Volume, false)
                Column(Modifier.weight(1f)) { if (!low) { T("Głośność laptopa", bold = true, lines = 1); if (d.output.isNotEmpty()) Mut(d.output, 14.sp, lines = 1) }
                    Level(v, p.computer, p.mut.copy(alpha = .35f), Modifier.fillMaxWidth()) { v = it; mine = System.currentTimeMillis(); send(LiveMsg("vol", x = it)) } }
            }
        }
    } }
    if (low) Row(m, Arrangement.spacedBy(16.dp)) { cover(Modifier.fillMaxHeight().aspectRatio(1f)); rest(Modifier.weight(1f).verticalScroll(rememberScrollState())) }
    else Column(m, Arrangement.spacedBy(18.dp)) { cover(Modifier.weight(1f).fillMaxWidth()); rest(Modifier.fillMaxWidth()) }
}

// ---- prezentacja ----

@Composable
private fun Slides(low: Boolean, m: Modifier, send: (LiveMsg) -> Unit) {
    val info = @Composable { k: Modifier -> Column(k.fillMaxWidth().clip(R.l).background(p.computerTint).padding(20.dp), Arrangement.spacedBy(10.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        if (!low) Icon(Ic.Show, 44.dp, p.computerInk); Centered("Otwórz prezentację na laptopie. Slajdy zmienisz też przyciskami głośności w telefonie.", 15.sp, p.computerInk) } }
    val next = @Composable { k: Modifier -> Column(k.clip(R.l).background(p.btn).clickable(role = Role.Button) { send(LiveMsg("slide", k = 1)) }, Arrangement.spacedBy(10.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) { Icon(Ic.Go, 60.dp, p.onBtn); T("Następny slajd", 22.sp, true, p.onBtn) } }
    val other = @Composable { k: Modifier -> Row(k, Arrangement.spacedBy(10.dp)) { Pill("Poprzedni", { send(LiveMsg("slide", k = -1)) }, Modifier.weight(1f).height(60.dp), Ic.Back, Tone.Card); Pill("Czarny ekran", { send(LiveMsg("slide", k = 0)) }, Modifier.weight(1f).height(60.dp), Ic.Square, Tone.Card) } }
    if (low) Row(m, Arrangement.spacedBy(12.dp)) { next(Modifier.weight(1f).fillMaxHeight()); Column(Modifier.weight(1f).fillMaxHeight(), Arrangement.spacedBy(10.dp)) { info(Modifier.weight(1f)); other(Modifier.fillMaxWidth()) } }
    else Column(m, Arrangement.spacedBy(12.dp)) { info(Modifier.heightIn(min = 150.dp)); next(Modifier.weight(1f).fillMaxWidth()); other(Modifier.fillMaxWidth()) }
}
