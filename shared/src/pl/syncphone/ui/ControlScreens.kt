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

/** Wiersz prowadzący na osobny ekran. */
@Composable
internal fun Way(i: Ic, name: String, about: String, go: () -> Unit) = Row(Modifier.fillMaxWidth().clip(R.l).background(p.card).clickable(role = Role.Button, onClick = go).padding(14.dp), Arrangement.spacedBy(13.dp), Alignment.CenterVertically) {
    Tile(i, false); Column(Modifier.weight(1f)) { T(name, bold = true); Mut(about, 14.sp) }; Icon(Ic.Go, 22.dp, p.mut)
}

/** Wejście do sterowania na ekranie „Na żywo” w telefonie. */
@Composable
internal fun ControlRow(ui: Ui, x: Peer) = Way(Ic.Pad, tr("Steruj laptopem", "Control the laptop"), tr("Touchpad, muzyka i prezentacje", "Touchpad, music and presentations")) { ui.livePeer = x.id; ui.go(Screen.Control) }

/** Laptop: telefon prosi o sterowanie, a przy [look] także o obraz tego ekranu. */
@Composable
internal fun ControlQuestion(ui: Ui, s: NodeState, x: Peer, look: Boolean) = BoxWithConstraints {
    val allowed = x.id in if (look) s.config.viewers else s.config.controllers
    val picture = @Composable { m: Modifier -> Row(m.height(330.dp).clip(R.l).background(p.computerTint), Arrangement.spacedBy(20.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
        Icon(Ic.Phone, 92.dp, p.computerInk); Icon(Ic.Go, 40.dp, p.computerInk); Icon(Ic.Laptop, 124.dp, p.computerInk) } }
    val words = @Composable { m: Modifier -> Column(m, Arrangement.spacedBy(18.dp)) {
        if (allowed) {
            H1(tr("Potwierdź w oknie systemu", "Confirm in the system window"), 27.sp); T(tr("Linux pyta o to osobno. Włącz tam „Zdalne sterowanie” i kliknij „Udostępnij”. Następnym razem ${x.name} połączy się od razu.", "Linux asks about this separately. Turn on “Allow Remote Interaction” there and click “Share”. Next time ${x.name} will connect right away."))
            if (look) T(tr("Bez włączonego „Zdalnego sterowania” telefon będzie mógł tylko patrzeć.", "Without “Allow Remote Interaction” the phone will only be able to watch."))
            Row { Pill(tr("Anuluj", "Cancel"), { ui.host.answerControl(x.id, false) }, tone = Tone.Card, big = true) }
        } else {
            H1(if (look) tr("${x.name} chce widzieć ten ekran i sterować laptopem", "${x.name} wants to see this screen and control the laptop") else tr("${x.name} chce sterować tym laptopem", "${x.name} wants to control this laptop"), 27.sp); T(tr("Telefon będzie mógł:", "The phone will be able to:"))
            for ((i, t) in if (look) listOf(Ic.Pad to tr("Klikać i pisać na klawiaturze.", "Click and type."), Ic.Note to tr("Słyszeć dźwięk, zmieniać muzykę i głośność.", "Hear the sound, change music and volume."), Ic.Show to tr("Widzieć wszystko, co jest na ekranie.", "See everything on the screen."))
                else listOf(Ic.Pad to tr("Ruszać myszą i pisać na klawiaturze.", "Move the mouse and type."), Ic.Note to tr("Zmieniać muzykę i głośność.", "Change music and volume."), Ic.Show to tr("Przełączać slajdy w prezentacji.", "Switch slides in a presentation."))) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { Icon(i, 22.dp, p.computer); T(t) }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { Pill(tr("Zezwól", "Allow"), { ui.host.answerControl(x.id, true) }, big = true); Pill(tr("Odrzuć", "Decline"), { ui.host.answerControl(x.id, false) }, tone = Tone.Card, big = true) }
            Mut(tr("Laptop zapamięta tę zgodę. Cofniesz ją w Ustawieniach.", "The laptop will remember this. You can undo it in Settings."), 14.sp)
        }
    } }
    if (maxWidth >= 640.dp) Row(Modifier.widthIn(max = 940.dp), Arrangement.spacedBy(36.dp), Alignment.CenterVertically) { picture(Modifier.weight(5f)); words(Modifier.weight(6f)) } else words(Modifier.fillMaxWidth())
}

/** Laptop: ktoś właśnie steruje. */
@Composable
internal fun Controlled(ui: Ui, x: Peer, look: Boolean) = Row(Modifier.fillMaxWidth().clip(R.l).background(p.computerTint).padding(14.dp), Arrangement.spacedBy(13.dp), Alignment.CenterVertically) {
    Icon(Ic.Pad, 26.dp, p.computerInk); T(if (look) tr("${x.name} widzi ten ekran i steruje laptopem", "${x.name} sees this screen and controls the laptop") else tr("${x.name} steruje tym laptopem", "${x.name} is controlling this laptop"), bold = true, color = p.computerInk, modifier = Modifier.weight(1f)); Pill(tr("Zakończ", "End"), { ui.live(x.id, if (look) Feed.DESKTOP else Feed.CONTROL, false) }, tone = Tone.Card)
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
                IconBtn(Ic.Back, tr("Wróć", "Back"), { ui.back() }, p.card)
                Column(if (low) Modifier else Modifier.weight(1f)) { H1(tr("Steruj laptopem", "Control the laptop"), 22.sp, lines = 1); Mut(x.name + if (live.lost) tr(", sieć zniknęła na chwilę", ", network dropped for a moment") else if (x.id in s.online || v.phase == Phase.ON) tr(", w domowej sieci", ", on your home network") else tr(", poza zasięgiem", ", offline"), 14.sp, lines = 1) }
                if (low && v.phase == Phase.ON) tabs(Modifier.weight(1f))
            }
            if (v.phase != Phase.ON) { Waiting(ui, x, v, Feed.CONTROL, Modifier.weight(1f)); return@Column }
            if (!low) tabs(Modifier.fillMaxWidth())
            val stop = if (desk?.locked == true) tr("Laptop jest zablokowany. Odblokuj go na miejscu.", "The laptop is locked. Unlock it in person.") else if (desk?.hands == false) tr("Ten pulpit Linuxa nie pozwala sterować myszą z zewnątrz. Muzyka i głośność działają.", "This Linux desktop doesn't allow remote mouse control. Music and volume still work.") else null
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
    for ((k, n) in listOf(Ic.Pad to "Touchpad", Ic.Note to tr("Muzyka", "Music"), Ic.Show to tr("Prezentacja", "Slides")).withIndex()) {
        val on = ui.controlTab == k; val c = if (on) p.onBtn else p.ink
        Row(Modifier.weight(if (k == 2) 1.18f else 1f).height(48.dp).clip(R.s).background(if (on) p.btn else Color.Transparent).selectable(on, role = Role.Tab) { ui.controlTab = k }, Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) { Icon(n.first, 18.dp, c); T(n.second, 14.sp, true, c, lines = 1) }
    }
}

@Composable
internal fun Notice(t: String, m: Modifier) = Column(m.fillMaxWidth().clip(R.l).background(p.phoneTint).padding(24.dp), Arrangement.spacedBy(12.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) { Icon(Ic.Lock, 36.dp, p.phoneInk); Centered(t, 17.sp, p.phoneInk) }

@Composable
private fun Centered(t: String, size: androidx.compose.ui.unit.TextUnit, color: Color, bold: Boolean = false) =
    androidx.compose.material3.Text(t, Modifier.widthIn(max = 280.dp), color = color, fontSize = size, lineHeight = size * 1.35, textAlign = TextAlign.Center, fontWeight = if (bold) androidx.compose.ui.text.font.FontWeight.Bold else null)

@Composable
internal fun Waiting(ui: Ui, x: Peer, v: FeedState, f: Feed, m: Modifier) = Column(m.fillMaxWidth(), Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
    // Przy zapamiętanej zgodzie łączy się od razu, więc prośba nie powinna mignąć.
    var slow by remember { mutableStateOf(false) }
    LaunchedEffect(v.phase) { slow = false; delay(900); slow = true }
    if (v.phase == Phase.ASKING || v.why == null) {
        Icon(Ic.Laptop, 72.dp, p.computer); Centered(if (slow) tr("Potwierdź na laptopie", "Confirm on the laptop") else tr("Łączę z laptopem", "Connecting to the laptop"), 22.sp, p.ink, true)
        if (slow) Centered(tr("Na ekranie ${x.name} pojawiła się prośba. Zgodę wystarczy dać raz.", "A request appeared on the screen of ${x.name}. You only need to allow it once."), 15.sp, p.mut)
    } else {
        Icon(Ic.Laptop, 72.dp, p.mut)
        val look = f == Feed.DESKTOP
        Centered(when (v.why) { Why.DENIED -> tr("Na laptopie nie było zgody.", "The request was declined on the laptop."); Why.SILENT, Why.UNSUPPORTED -> if (look) tr("Laptop nie odpowiedział. Sprawdź, czy ma SyncPhone 3.0 lub nowszy.", "The laptop didn't respond. Check that it has SyncPhone 3.0 or newer.") else tr("Laptop nie odpowiedział. Sprawdź, czy ma SyncPhone 2.2 lub nowszy.", "The laptop didn't respond. Check that it has SyncPhone 2.2 or newer.")
            Why.FAILED -> if (look) tr("Ten pulpit Linuxa nie oddał obrazu ekranu.", "This Linux desktop didn't share its screen.") else tr("Laptop nie mógł zacząć.", "The laptop couldn't start."); Why.ENDED -> if (look) tr("Podgląd zakończono na laptopie.", "Viewing was ended on the laptop.") else tr("Sterowanie zakończono na laptopie.", "Control was ended on the laptop."); else -> tr("Połączenie z ${x.name} zostało przerwane.", "The connection to ${x.name} was lost.") }, 17.sp, p.ink)
        Pill(tr("Spróbuj jeszcze raz", "Try again"), { ui.live(x.id, f, true) }, big = true)
    }
}

// ---- touchpad ----

@Composable
private fun Pad(low: Boolean, m: Modifier, send: (LiveMsg) -> Unit) {
    var typing by remember { mutableStateOf(false) }
    val area = @Composable { k: Modifier -> Touch(k, typing || low, send) }
    val keys = @Composable { k: Modifier -> Row(k, Arrangement.spacedBy(10.dp)) { Held(tr("Lewy", "Left"), Modifier.weight(1f)) { send(LiveMsg("btn", k = 1, on = it)) }; Held(tr("Prawy", "Right"), Modifier.weight(1f)) { send(LiveMsg("btn", k = 3, on = it)) } } }
    if (low && !typing) Row(m, Arrangement.spacedBy(12.dp)) {
        area(Modifier.weight(1f).fillMaxHeight())
        Column(Modifier.width(230.dp).fillMaxHeight(), Arrangement.spacedBy(10.dp)) { keys(Modifier.weight(1f)); Pill(tr("Pisz na laptopie", "Type on the laptop"), { typing = true }, Modifier.fillMaxWidth(), Ic.Keys, big = true) }
    } else Column(m, Arrangement.spacedBy(12.dp)) {
        area(Modifier.weight(1f).fillMaxWidth())
        if (typing) Typing(send, false, false) { typing = false } else { keys(Modifier.height(60.dp)); Pill(tr("Pisz na laptopie", "Type on the laptop"), { typing = true }, Modifier.fillMaxWidth(), Ic.Keys, big = true) }
    }
}

/** Przycisk myszy: działa też przytrzymany, gdy drugi palec przesuwa kursor. */
@Composable
private fun Held(name: String, m: Modifier, press: (Boolean) -> Unit) {
    var down by remember { mutableStateOf(false) }; val now by rememberUpdatedState(press)
    DisposableEffect(Unit) { onDispose { if (down) now(false) } }
    Box(m.fillMaxHeight().clip(R.l).background(if (down) p.computerTint else p.card).semantics { contentDescription = tr("$name przycisk myszy", "$name mouse button") }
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
        Centered(tr("Przesuwaj palcem", "Slide your finger"), 18.sp, p.computerInk, true)
        if (!small) Centered(tr("Stuknięcie to kliknięcie. Dwa palce przewijają stronę.", "Tap to click. Use two fingers to scroll."), 15.sp, p.computerInk)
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

/** Pole do pisania na laptopie; z [mods] ma też Ctrl, Alt i Super, a przy [low] mieści się w jednym wierszu. */
@Composable
internal fun Typing(send: (LiveMsg) -> Unit, mods: Boolean, low: Boolean, close: () -> Unit) {
    val focus = remember { FocusRequester() }
    // Pierwszy znak jest niewidoczny: gdy zniknie, to znaczy, że naciśnięto Backspace w pustym polu.
    val mark = "\u200b"; val empty = TextFieldValue(mark, TextRange(1))
    var v by remember { mutableStateOf(empty) }
    /** Wciśnięte klawisze Ctrl, Alt i Super czekają na następny. */
    var with by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { focus.requestFocus() }
    fun press(k: Int) { if (with.isEmpty()) send(LiveMsg("press", k = k)) else { send(LiveMsg("combo", s = with, k = k)); with = "" } }
    fun change(n: TextFieldValue) {
        val raw = n.text; val old = v.text; val end = TextRange(raw.length)
        if (raw == old) { v = n.copy(selection = end); return }
        val whole = raw.startsWith(mark)
        val (gone, more) = if (whole) typed(old, raw) else if (old == mark && raw.isEmpty()) 1 to "" else typed(old.drop(1), raw)
        val fresh = more.replace(mark, "")
        if (with.isNotEmpty() && fresh.isNotEmpty()) { combos(with, fresh).forEach(send); with = ""; v = empty; return }
        repeat(minOf(gone, 500)) { press(BACKSPACE) }
        if (fresh.isNotEmpty()) send(LiveMsg("text", s = fresh))
        v = if ('\n' in raw) empty else if (whole) n.copy(selection = end) else TextFieldValue(mark + raw, TextRange(raw.length + 1))
    }
    val field = @Composable { m: Modifier -> Box(m.heightIn(min = if (low) 46.dp else 50.dp).clip(R.m).border(2.dp, p.computer, R.m).padding(14.dp, if (low) 8.dp else 12.dp), Alignment.CenterStart) {
        BasicTextField(v, ::change, Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = tr("Tekst dla laptopa", "Text for the laptop") }, maxLines = if (low) 1 else 2, cursorBrush = SolidColor(p.computer), textStyle = LocalTextStyle.current.copy(color = p.ink),
            keyboardOptions = KeyboardOptions(KeyboardCapitalization.None, imeAction = ImeAction.None)) { inner -> if (v.text == mark) Mut(tr("Od razu widać to na laptopie", "It shows up on the laptop right away"), 16.sp, lines = 1); inner() }
    } }
    val shut = @Composable { IconBtn(Ic.Close, tr("Zamknij klawiaturę", "Close keyboard"), close, p.card, size = if (low) 46.dp else 50.dp) }
    val keys = @Composable { m: Modifier -> Row(if (mods) m.horizontalScroll(rememberScrollState()) else m, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        fun RowScope.wide(k: Float) = if (mods) Modifier.width(53.dp) else Modifier.weight(k)
        if (mods) for ((n, k) in listOf("Ctrl" to 'c', "Alt" to 'a', "Super" to 'w')) { val on = k in with
            Key(wide(1f), { if (!on) with += k else { with = with.replace("$k", ""); if (k == 'w' && with.isEmpty()) send(LiveMsg("combo", s = "w")) } }, on) { T(n, 14.sp, true, if (on) p.onBtn else p.ink, lines = 1) } }
        for ((n, k) in listOf("Esc" to 0xff1b, "Tab" to 0xff09, "Enter" to 0xff0d)) Key(wide(1.3f), { press(k); if (k == 0xff0d) v = empty }) { T(n, 14.sp, true, lines = 1) }
        for ((i, n, k) in listOf(Triple(Ic.Back, tr("W lewo", "Left"), 0xff51), Triple(Ic.Go, tr("W prawo", "Right"), 0xff53))) Key(wide(1f), { press(k); v = empty }) { Icon(i, 20.dp, label = n) }
        for ((n, k, d) in listOf(Triple(tr("W górę", "Up"), 0xff52, 180f), Triple(tr("W dół", "Down"), 0xff54, 0f))) Key(wide(1f), { press(k); v = empty }) { Box(Modifier.rotate(d)) { Icon(Ic.Down, 20.dp, label = n) } }
        if (mods) Key(wide(1f), { press(0xffff); v = empty }) { T("Del", 14.sp, true, lines = 1) }
    } }
    if (low) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { field(Modifier.weight(1f)); keys(Modifier.weight(1.5f)); shut() }
    else Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { field(Modifier.weight(1f)); shut() }; keys(Modifier.fillMaxWidth()) }
}

/** Litery naciśnięte razem z klawiszami [with]; znaków spoza podstawowej klawiatury nie da się tak nacisnąć. */
internal fun combos(with: String, s: String): List<LiveMsg> = s.lowercase().filter { it.code in 0x20..0x7e }.map { LiveMsg("combo", s = with, k = it.code) }
private const val BACKSPACE = 0xff08

@Composable
private fun Key(m: Modifier, press: () -> Unit, on: Boolean = false, inside: @Composable () -> Unit) = Box(m.height(46.dp).clip(R.m).background(if (on) p.btn else p.card).clickable(role = Role.Button, onClick = press), Alignment.Center) { inside() }

// ---- muzyka ----

@Composable
private fun Big(i: Ic, name: String, m: Modifier, main: Boolean = false, press: () -> Unit) = Box(m.height(64.dp).clip(R.l).background(if (main) p.btn else p.card).clickable(role = Role.Button, onClick = press), Alignment.Center) { Icon(i, if (main) 30.dp else 28.dp, if (main) p.onBtn else p.ink, name) }

@Composable
private fun Player(ui: Ui, x: Peer, live: LiveState, d: Desk, low: Boolean, m: Modifier, send: (LiveMsg) -> Unit) {
    var art by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(live.art) { art = live.art?.let { a -> withContext(Dispatchers.Default) { try { ui.host.decode(java.util.Base64.getDecoder().decode(a)) } catch (_: Exception) { null } } } }
    val on = d.app.isNotEmpty()
    val cover = @Composable { k: Modifier -> Box(k.clip(R.l).background(p.computerTint), Alignment.Center) { val b = art; if (b != null && on) Image(b, tr("Okładka", "Cover art"), Modifier.fillMaxSize(), contentScale = ContentScale.Crop) else Icon(Ic.Note, 72.dp, p.computerInk) } }
    val rest = @Composable { k: Modifier -> Column(k, Arrangement.spacedBy(if (low) 10.dp else 18.dp)) {
        Column { H1(if (on) d.title.ifEmpty { d.app } else tr("Nic teraz nie gra", "Nothing is playing"), if (low) 20.sp else 24.sp, lines = 2); Mut(if (!on) tr("Włącz muzykę albo film na laptopie.", "Play music or a video on the laptop.") else if (d.artist.isEmpty()) tr("W ${d.app}", "In ${d.app}") else tr("${d.artist}, w ${d.app}", "${d.artist}, in ${d.app}"), lines = 1) }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Big(Ic.Prev, tr("Poprzedni utwór", "Previous track"), Modifier.weight(1f)) { send(LiveMsg("media", s = "prev")) }
            Big(if (d.playing) Ic.Pause else Ic.Play, if (d.playing) tr("Wstrzymaj", "Pause") else tr("Odtwórz", "Play"), Modifier.weight(1f), true) { send(LiveMsg("media", s = "play")) }
            Big(Ic.Next, tr("Następny utwór", "Next track"), Modifier.weight(1f)) { send(LiveMsg("media", s = "next")) }
        }
        d.volume?.let { real ->
            var v by remember { mutableStateOf(real) }; var mine by remember { mutableStateOf(0L) }
            // Dopóki palec trzyma suwak, nie cofa go spóźniona odpowiedź laptopa.
            LaunchedEffect(real, mine) { delay(maxOf(0, mine + 2000 - System.currentTimeMillis())); v = real }
            Row(Modifier.fillMaxWidth().clip(R.l).background(p.card).padding(14.dp, 10.dp), Arrangement.spacedBy(13.dp), Alignment.CenterVertically) {
                Tile(Ic.Volume, false)
                Column(Modifier.weight(1f)) { if (!low) { T(tr("Głośność laptopa", "Laptop volume"), bold = true, lines = 1); if (d.output.isNotEmpty()) Mut(d.output, 14.sp, lines = 1) }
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
        if (!low) Icon(Ic.Show, 44.dp, p.computerInk); Centered(tr("Otwórz prezentację na laptopie. Slajdy zmienisz też przyciskami głośności w telefonie.", "Open a presentation on the laptop. You can also change slides with the phone's volume buttons."), 15.sp, p.computerInk) } }
    val next = @Composable { k: Modifier -> Column(k.clip(R.l).background(p.btn).clickable(role = Role.Button) { send(LiveMsg("slide", k = 1)) }, Arrangement.spacedBy(10.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) { Icon(Ic.Go, 60.dp, p.onBtn); T(tr("Następny slajd", "Next slide"), 22.sp, true, p.onBtn) } }
    val other = @Composable { k: Modifier -> Row(k, Arrangement.spacedBy(10.dp)) { Pill(tr("Poprzedni", "Previous"), { send(LiveMsg("slide", k = -1)) }, Modifier.weight(1f).height(60.dp), Ic.Back, Tone.Card); Pill(tr("Czarny ekran", "Black screen"), { send(LiveMsg("slide", k = 0)) }, Modifier.weight(1f).height(60.dp), Ic.Square, Tone.Card) } }
    if (low) Row(m, Arrangement.spacedBy(12.dp)) { next(Modifier.weight(1f).fillMaxHeight()); Column(Modifier.weight(1f).fillMaxHeight(), Arrangement.spacedBy(10.dp)) { info(Modifier.weight(1f)); other(Modifier.fillMaxWidth()) } }
    else Column(m, Arrangement.spacedBy(12.dp)) { info(Modifier.heightIn(min = 150.dp)); next(Modifier.weight(1f).fillMaxWidth()); other(Modifier.fillMaxWidth()) }
}
