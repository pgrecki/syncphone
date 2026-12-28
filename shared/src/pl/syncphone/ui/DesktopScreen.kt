package pl.syncphone.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventTimeoutCancellationException
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import pl.syncphone.core.*
import kotlin.math.abs
import kotlin.math.roundToInt

/** Obraz ekranu laptopa odbierany przez telefon. */
interface DeskPicture {
    /** Szerokość do wysokości; 0, dopóki nie ma pierwszego obrazu. */
    val shape: Float
    @Composable fun Picture(modifier: Modifier)
}

/** Które miejsce ekranu laptopa widać i jak duże. Punkt [x], [y] obrazu (od 0 do 1) leży na środku okna. */
internal class Lens {
    var zoom by mutableStateOf(1f); private set
    var x by mutableStateOf(.5f); private set
    var y by mutableStateOf(.5f); private set
    var box by mutableStateOf(Size.Zero); private set
    var shape by mutableStateOf(0f); private set

    /** Cały obraz wpisany w okno. */
    val fit get() = if (shape <= 0f || box.minDimension <= 0f) Size.Zero else if (box.width / box.height > shape) Size(box.height * shape, box.height) else Size(box.width, box.width / shape)
    val size get() = fit * zoom
    val corner get() = Offset(box.width / 2 - x * size.width, box.height / 2 - y * size.height)

    fun fitTo(b: Size, s: Float) { box = b; shape = s; hold() }
    /** Punkt okna jako miejsce na ekranie laptopa; null poza obrazem. */
    fun at(p: Offset): Offset? { if (size.width <= 0f) return null; val q = (p - corner).let { Offset(it.x / size.width, it.y / size.height) }; return q.takeIf { it.x in 0f..1f && it.y in 0f..1f } }
    /** To samo, ale palec, który zjechał z obrazu, trzyma się krawędzi. */
    fun near(p: Offset): Offset = if (size.width <= 0f) Offset(.5f, .5f) else (p - corner).let { Offset((it.x / size.width).coerceIn(0f, 1f), (it.y / size.height).coerceIn(0f, 1f)) }

    fun move(d: Offset) { if (size.width <= 0f) return; x -= d.x / size.width; y -= d.y / size.height; hold() }
    /** Miejsce pod palcami zostaje pod palcami. */
    fun zoom(by: Float, around: Offset) {
        if (size.width <= 0f || !by.isFinite()) return
        val p = (around - corner).let { Offset(it.x / size.width, it.y / size.height) }
        zoom = (zoom * by).coerceIn(1f, MOST)
        x = p.x + (box.width / 2 - around.x) / size.width; y = p.y + (box.height / 2 - around.y) / size.height; hold()
    }
    /** Pokazuje z bliska miejsce [p] ekranu laptopa. */
    fun closer(p: Offset) { zoom = maxOf(zoom, CLOSE); x = p.x; y = p.y; hold() }
    fun whole() { zoom = 1f; hold() }
    /** Obraz mniejszy od okna leży na środku, a większy nie odsłania tła. */
    private fun hold() {
        fun one(v: Float, window: Float, all: Float) = if (all <= window || all <= 0f) .5f else v.coerceIn(window / 2 / all, 1 - window / 2 / all)
        x = one(x, box.width, size.width); y = one(y, box.height, size.height)
    }
    companion object { const val MOST = 6f; const val CLOSE = 2.4f }
}

/** Wejście do podglądu laptopa na ekranie „Na żywo” w telefonie. */
@Composable
internal fun DesktopRow(ui: Ui, x: Peer) = Way(Ic.Laptop, tr("Zobacz ekran laptopa", "See the laptop's screen"), tr("Oglądaj, klikaj palcem i pisz", "Watch, tap to click and type")) { ui.livePeer = x.id; ui.go(Screen.Desktop) }

private val under = Color(0xff0b0e12)

/** Ekran laptopa na telefonie: stuknięcie klika w tym samym miejscu. */
@Composable
internal fun DesktopScreen(ui: Ui, s: NodeState) = CompositionLocalProvider(LocalPalette provides Dark, LocalContentColor provides Dark.ink) {
    val x = s.config.peers.filter { it.mine && it.kind == Kind.COMPUTER }.let { l -> l.find { it.id == ui.livePeer } ?: l.firstOrNull() }
    val view = ui.host.desk
    if (x == null || view == null) { LaunchedEffect(Unit) { ui.back() }; return@CompositionLocalProvider }
    val live = s.live[x.id] ?: LiveState(); val v = live.of(Feed.DESKTOP); val desk = live.desk ?: Desk(); val on = v.phase == Phase.ON
    fun send(m: LiveMsg) { ui.node.live.find(x.id)?.send(m) }
    // Dźwięk włączony tutaj gaśnie razem z tym ekranem, a włączony wcześniej gra dalej.
    var ours by remember { mutableStateOf(false) }; val loud = live.of(Feed.COMPUTER_SOUND).phase != Phase.OFF
    DisposableEffect(x.id) { ui.live(x.id, Feed.DESKTOP, true); onDispose { ui.live(x.id, Feed.DESKTOP, false); if (ours) ui.live(x.id, Feed.COMPUTER_SOUND, false) } }
    DisposableEffect(Unit) { ui.host.awake(true); ui.host.overPhoto(true); onDispose { ui.host.awake(false); ui.host.overPhoto(false) } }
    var full by remember { mutableStateOf(false) }; var typing by remember { mutableStateOf(false) }
    DisposableEffect(full) { if (full) { ui.host.fullscreen(true); ui.host.systemBars(false) }; onDispose { if (full) { ui.host.systemBars(true); ui.host.fullscreen(false) } } }
    val look = remember { Lens() }; var last by remember { mutableStateOf<Offset?>(null) }
    val able = desk.hands && !desk.locked
    LaunchedEffect(on, able) { if (!on || !able) typing = false }

    BoxWithConstraints(Modifier.fillMaxSize().background(under).then(if (full) Modifier else Modifier.statusBarsPadding().navigationBarsPadding()).imePadding()) {
        val low = maxHeight < 480.dp && maxWidth > maxHeight
        val hint = when { live.lost -> tr("Sieć zniknęła na chwilę", "The network dropped for a moment"); !on -> tr("Ekran laptopa", "The laptop's screen"); !able -> tr("Tylko podgląd", "View only"); look.zoom > 1f -> tr("Powiększony fragment", "Zoomed in"); else -> tr("Stuknij, żeby kliknąć", "Tap to click") }
        fun type() {
            typing = !typing
            // Pod klawiaturą zostaje mało miejsca, więc od razu widać z bliska to, w co ostatnio kliknięto.
            if (typing && !low && look.zoom == 1f) last?.let(look::closer)
        }
        val tools = @Composable { m: Modifier ->
            if (desk.screens > 1) Tool(Ic.Show, tr("Pokaż następny ekran", "Show the next screen"), false, m) { send(LiveMsg("screen", k = (desk.screen + 1) % desk.screens)); look.whole(); last = null }
            Tool(if (loud) Ic.Volume else Ic.Silent, if (loud) tr("Wycisz dźwięk laptopa", "Mute the laptop's sound") else tr("Włącz dźwięk laptopa na telefonie", "Play the laptop's sound on the phone"), loud, m) { ours = !loud; ui.live(x.id, Feed.COMPUTER_SOUND, !loud) }
            Tool(Ic.Full, if (full) tr("Zamknij pełny ekran", "Exit full screen") else tr("Pełny ekran", "Full screen"), full, m) { full = !full }
        }
        Column(Modifier.fillMaxSize()) {
            if (!low) Row(Modifier.fillMaxWidth().padding(16.dp, 12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                IconBtn(Ic.Back, tr("Wróć", "Back"), { ui.back() }, p.card)
                Column(Modifier.weight(1f)) { H1(x.name, 20.sp, lines = 1); Mut(hint, 14.sp, lines = 1) }
            }
            if (on && !live.lost && !desk.hands && !desk.locked && !low) Row(Modifier.fillMaxWidth().background(p.phoneTint).padding(16.dp, 10.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                T(tr("Żeby klikać, połącz się jeszcze raz i włącz na laptopie „Zdalne sterowanie”.", "To click, connect again and turn on “Allow Remote Interaction” on the laptop."), 14.sp, color = p.phoneInk, modifier = Modifier.weight(1f))
                Pill(tr("Połącz", "Reconnect"), { ui.again(x.id, Feed.DESKTOP) })
            }
            Box(Modifier.weight(1f).fillMaxWidth().background(if (on) Color.Black else under), Alignment.Center) {
                if (!on) Waiting(ui, x, v, Feed.DESKTOP, Modifier.fillMaxSize().padding(24.dp))
                else {
                    Glass(view, look, able, ::send) { last = it }
                    if (desk.locked) Box(Modifier.fillMaxSize().background(Color(0xb3000000)).padding(24.dp), Alignment.Center) { Notice(tr("Laptop jest zablokowany. Odblokuj go na miejscu.", "The laptop is locked. Unlock it in person."), Modifier.widthIn(max = 420.dp)) }
                }
                if (low && !typing) Column(Modifier.align(Alignment.CenterEnd).padding(10.dp).clip(R.l).background(under).padding(6.dp), Arrangement.spacedBy(6.dp)) {
                    IconBtn(Ic.Back, tr("Wróć", "Back"), { ui.back() }, p.card)
                    if (on && able) IconBtn(Ic.Keys, tr("Pisz na laptopie", "Type on the laptop"), ::type, p.card)
                    if (on) tools(Modifier)
                }
            }
            if (typing) Box(Modifier.padding(if (low) PaddingValues(10.dp, 6.dp) else PaddingValues(16.dp, 12.dp))) { Typing(::send, true, low) { typing = false } }
            else if (!low && on) Row(Modifier.fillMaxWidth().padding(16.dp, 12.dp), Arrangement.spacedBy(8.dp)) {
                Pill(tr("Pisz", "Type"), ::type, Modifier.weight(1f).height(52.dp), Ic.Keys, Tone.Card, enabled = able); tools(Modifier.size(52.dp))
            }
        }
    }
}

@Composable
private fun Tool(i: Ic, name: String, on: Boolean, m: Modifier, press: () -> Unit) = IconBtn(i, name, press, if (on) p.btn else p.card, if (on) p.onBtn else p.ink, modifier = m)

/** Obraz laptopa, który przyjmuje dotyk. */
@Composable
private fun Glass(view: DeskPicture, look: Lens, able: Boolean, send: (LiveMsg) -> Unit, clicked: (Offset) -> Unit) {
    val now by rememberUpdatedState(send); val can by rememberUpdatedState(able); val done by rememberUpdatedState(clicked); val feel = LocalHapticFeedback.current
    var box by remember { mutableStateOf(Size.Zero) }; val shape = view.shape
    LaunchedEffect(box, shape) { look.fitTo(box, shape) }
    Box(Modifier.fillMaxSize().clipToBounds().onSizeChanged { box = it.toSize() }
        .semantics { contentDescription = tr("Ekran laptopa. Stuknięcie klika, przytrzymanie to prawy przycisk.", "The laptop's screen. Tap to click, touch and hold for a right click.") }
        .pointerInput(Unit) { touches(look, { can }, { now(it) }, { done(it) }) { feel.performHapticFeedback(HapticFeedbackType.LongPress) } }) {
        // Widok zostaje w tym samym miejscu drzewa także przed pierwszym obrazem, bo dopiero on daje dekoderowi miejsce na klatki.
        view.Picture(Modifier.layout { m, c ->
            val w = look.fit.width.roundToInt().coerceAtLeast(1); val h = look.fit.height.roundToInt().coerceAtLeast(1)
            val q = m.measure(Constraints.fixed(w, h)); layout(c.maxWidth, c.maxHeight) { q.placeWithLayer(0, 0) { transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0f); scaleX = look.zoom; scaleY = look.zoom; translationX = look.corner.x; translationY = look.corner.y } }
        })
    }
}

/**
 * Dotyk na obrazie laptopa: stuknięcie klika, przytrzymanie to prawy przycisk, a przytrzymanie i ruch przeciąga.
 * Jeden palec przewija, a na powiększonym obrazie go przesuwa. Dwa palce powiększają albo przewijają.
 */
internal suspend fun PointerInputScope.touches(look: Lens, able: () -> Boolean, send: (LiveMsg) -> Unit, clicked: (Offset) -> Unit, buzz: () -> Unit) {
    val slop = 8.dp.toPx(); var lastAt = 0L; var lastSpot = Offset.Zero; var lastPlace = Offset.Zero
    fun tap(at: Offset, k: Int) { if (able()) { clicked(at); send(LiveMsg("tap", x = at.x, y = at.y, k = k)) } }
    fun scroll(d: Offset) {
        // Cały ekran laptopa jest na telefonie mały, więc ten sam ruch palca przewija tam dalej.
        val k = (SCREEN / (look.size.width / density)).coerceIn(1f, 3f); send(LiveMsg("scroll", x = -d.x / density * k, y = -d.y / density * k))
    }
    awaitEachGesture {
        val first = awaitFirstDown(); first.consume(); val start = first.position; val begin = first.uptimeMillis; val place = look.at(start)
        var road = Offset.Zero; var moved = false; var held = false; var dragged = false; var two = false; var pinch = false; var wheel = false; var now = begin
        var gap = 0f; var gap0 = 0f; var center = Offset.Zero; var center0 = Offset.Zero; var ids = emptySet<Any>()
        try {
            while (true) {
                val e = if (moved || held || two || place == null) awaitPointerEvent() else try { withTimeout(maxOf(1, HOLD - (now - begin))) { awaitPointerEvent() } } catch (_: PointerEventTimeoutCancellationException) { held = true; if (able()) buzz(); continue }
                val on = e.changes.filter { it.pressed }; now = e.changes.first().uptimeMillis
                if (on.isEmpty()) { e.changes.forEach { it.consume() }; break }
                if (on.size > 1 && !dragged) {
                    val a = on[0].position; val b = on[1].position; val c = (a + b) / 2f; val g = (a - b).getDistance()
                    if (!two || ids != setOf<Any>(on[0].id, on[1].id)) { if (!two) { gap0 = g; center0 = c }; two = true; held = false; gap = g; center = c; ids = setOf(on[0].id, on[1].id) }
                    if (!pinch && !wheel) {
                        if (abs(g - gap0) > slop * 1.5f) pinch = true
                        else if ((c - center0).getDistance() > slop * 1.5f) { wheel = true; if (able()) look.near(center0).let { send(LiveMsg("at", x = it.x, y = it.y)) } }
                    }
                    if (pinch) { if (gap > 0f) look.zoom(g / gap, c); look.move(c - center) } else if (wheel && able() && c != center) scroll(c - center)
                    gap = g; center = c
                } else if (!two) { // Po uniesieniu jednego z dwóch palców drugi już niczego nie zmienia.
                    val c = on.first(); val d = c.position - c.previousPosition; road += d
                    if (!moved && road.getDistance() > slop) {
                        moved = true
                        if (able() && place != null) { if (held) { dragged = true; send(LiveMsg("at", x = place.x, y = place.y)); send(LiveMsg("btn", k = 1, on = true)) } else if (look.zoom == 1f) send(LiveMsg("at", x = place.x, y = place.y)) }
                    }
                    if (moved && d != Offset.Zero) {
                        if (dragged) look.near(c.position).let { send(LiveMsg("at", x = it.x, y = it.y)) }
                        else if (look.zoom > 1f) look.move(d) else if (able() && place != null) scroll(d)
                    }
                }
                e.changes.forEach { it.consume() }
            }
        } finally { if (dragged) send(LiveMsg("btn", k = 1, on = false)) }
        if (two) { if (!pinch && !wheel && now - begin < HOLD) look.at(center0)?.let { tap(it, 3) }; if (pinch && look.zoom < 1.05f) look.whole() }
        else if (!moved && place != null) {
            if (held) tap(place, 3)
            else {
                // Drugie szybkie stuknięcie trafia dokładnie w to samo miejsce, żeby laptop widział dwuklik.
                val again = begin - lastAt < DOUBLE && (start - lastSpot).getDistance() < 24.dp.toPx(); val at = if (again) lastPlace else place
                lastAt = now; lastSpot = start; lastPlace = at; tap(at, 1)
            }
        }
    }
}
private const val HOLD = 450L
private const val DOUBLE = 350L
/** Typowa szerokość pulpitu, do której odnosimy przewijanie. */
private const val SCREEN = 1400f
