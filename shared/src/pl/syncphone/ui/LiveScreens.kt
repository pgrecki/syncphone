package pl.syncphone.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import pl.syncphone.core.*

/** Urządzenia, z którymi można rozmawiać na żywo: telefon z komputerem. */
fun livePeers(s: NodeState, phone: Boolean) = s.config.peers.filter { it.mine && (it.kind == Kind.PHONE) != phone }

private fun DrawScope.shape(vararg xy: Float, color: Color) {
    val q = Path().apply { moveTo(xy[0], xy[1]); for (i in 2 until xy.size step 2) lineTo(xy[i], xy[i + 1]); close() }; drawPath(q, color)
}

/** Żaglówka z makiety. */
private fun DrawScope.sea(at: Offset, box: Size) = clipRect(at.x, at.y, at.x + box.width, at.y + box.height) {
    val k = maxOf(box.width / 640f, box.height / 360f)
    withTransform({ translate(at.x + (box.width - 640 * k) / 2, at.y + (box.height - 360 * k) / 2); scale(k, k, Offset.Zero) }) {
        drawRect(Color(0xffa9d8ea), Offset.Zero, Size(640f, 360f)); drawCircle(Color(0xfffff3c9), 40f, Offset(486f, 86f)); drawRect(Color(0xff2f86ad), Offset(0f, 164f), Size(640f, 130f))
        drawPath(Path().apply { moveTo(0f, 276f); quadraticTo(200f, 232f, 640f, 286f); lineTo(640f, 366f); lineTo(0f, 366f); close() }, Color(0xfff1d7a5))
        shape(196f, 186f, 260f, 62f, 260f, 186f, color = Color.White); shape(272f, 186f, 272f, 88f, 320f, 186f, color = Color(0xffffb38f)); shape(172f, 194f, 338f, 194f, 310f, 224f, 200f, 224f, color = Color(0xff22384a))
    }
}

private fun DrawScope.hills(at: Offset, box: Size) = clipRect(at.x, at.y, at.x + box.width, at.y + box.height) {
    val k = maxOf(box.width / 200f, box.height / 150f)
    withTransform({ translate(at.x + (box.width - 200 * k) / 2, at.y + (box.height - 150 * k) / 2); scale(k, k, Offset.Zero) }) {
        drawRect(Color(0xfff7c9a5), Offset.Zero, Size(200f, 150f)); drawCircle(Color(0xfffff0d2), 17f, Offset(52f, 50f))
        shape(0f, 104f, 50f, 58f, 86f, 92f, 132f, 34f, 200f, 104f, 200f, 150f, 0f, 150f, color = Color(0xff8a7ea6)); shape(132f, 34f, 154f, 57f, 140f, 62f, 130f, 56f, 116f, 58f, color = Color.White)
        shape(0f, 120f, 60f, 98f, 120f, 122f, 200f, 94f, 200f, 150f, 0f, 150f, color = Color(0xff4a5480))
    }
}
private fun DrawScope.cat(at: Offset, box: Size) = clipRect(at.x, at.y, at.x + box.width, at.y + box.height) {
    val k = maxOf(box.width / 200f, box.height / 150f); val fur = Color(0xffe8995c); val dark = Color(0xff2a1d16)
    withTransform({ translate(at.x + (box.width - 200 * k) / 2, at.y + (box.height - 150 * k) / 2); scale(k, k, Offset.Zero) }) {
        drawRect(Color(0xffdfe6d5), Offset.Zero, Size(200f, 150f)); drawRect(Color(0xffc08a5e), Offset(0f, 104f), Size(200f, 46f)); drawOval(Color(0xffe08a4b), Offset(56f, 78f), Size(88f, 140f))
        shape(66f, 78f, 62f, 32f, 87f, 49f, 113f, 49f, 138f, 32f, 134f, 78f, color = fur); drawOval(fur, Offset(66f, 42f), Size(68f, 68f)); drawCircle(dark, 4.5f, Offset(86f, 72f)); drawCircle(dark, 4.5f, Offset(114f, 72f)); shape(96f, 83f, 104f, 83f, 100f, 88f, color = Color(0xff8a3d2c))
    }
}

/** Telefon z albumem na ekranie, jak na makiecie. */
@Composable
private fun AlbumPhone() {
    val edge = if (p.dark) Color(0xff4a525e) else Color(0xff20242b)
    Column(Modifier.size(224.dp, 470.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(30.dp)).background(edge).padding(8.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(22.dp)).background(Color.White)) {
        Canvas(Modifier.fillMaxWidth().height(208.dp)) { sea(Offset.Zero, size) }
        Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) { T("Wakacje 2026", 16.sp, true, Color(0xff20242b)); T("184 zdjęcia", 12.sp, color = Color(0xff5f6672)) }
        Canvas(Modifier.fillMaxSize()) { val g = 2.dp.toPx(); val b = Size((size.width - g) / 2, (size.height - g) / 2)
            hills(Offset.Zero, b); cat(Offset(b.width + g, 0f), b); cat(Offset(0f, b.height + g), b); hills(Offset(b.width + g, b.height + g), b) }
    }
}

@Composable
private fun Device(w: Dp, h: Dp, border: Dp, radius: Dp) {
    val edge = if (p.dark) Color(0xff59616d) else Color(0xff20242b)
    Box(Modifier.size(w, h).clip(androidx.compose.foundation.shape.RoundedCornerShape(radius)).background(edge).padding(border).clip(androidx.compose.foundation.shape.RoundedCornerShape(radius - border))) { Canvas(Modifier.fillMaxSize()) { sea(Offset.Zero, size) } }
}

/** Suwak: cienka linia i okrągły uchwyt. */
@Composable
internal fun Level(v: Float, front: Color, back: Color, modifier: Modifier, set: (Float) -> Unit) {
    val now by rememberUpdatedState(set)
    Canvas(modifier.height(36.dp).semantics { contentDescription = "Głośność"; progressBarRangeInfo = ProgressBarRangeInfo(v, 0f..1f); setProgress { now(it.coerceIn(0f, 1f)); true } }
        .pointerInput(Unit) { val r = 9.dp.toPx(); fun at(x: Float) = ((x - r) / (size.width - 2 * r)).coerceIn(0f, 1f)
            awaitEachGesture { val d = awaitFirstDown(); d.consume(); now(at(d.position.x)); horizontalDrag(d.id) { it.consume(); now(at(it.position.x)) } } }) {
        val r = 9.dp.toPx(); val h = 6.dp.toPx(); val x = r + (size.width - 2 * r) * v; val y = (size.height - h) / 2; val c = CornerRadius(h / 2)
        drawRoundRect(back, Offset(r - h / 2, y), Size(size.width - 2 * r + h, h), c); drawRoundRect(front, Offset(r - h / 2, y), Size(x - r + h, h), c); drawCircle(front, r, Offset(x, size.height / 2))
    }
}

@Composable
internal fun Volume(ui: Ui, f: Feed) {
    var v by remember(f) { mutableStateOf(ui.host.volume(f)) }
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Mut(if (f == Feed.MIC) "Czułość" else "Głośność", 14.sp)
        Level(v, p.computer, p.mut.copy(alpha = .35f), Modifier.weight(1f)) { v = it; ui.host.setVolume(f, it) }
    }
}

@Composable
private fun SoundRow(ui: Ui, s: NodeState, x: Peer, f: Feed) {
    val now = s.live[x.id] ?: LiveState(); val v = now.of(f); val phone = ui.host.phone
    val name = if (f == Feed.PHONE_SOUND) (if (phone) "Ten telefon na laptopie" else "Dźwięk telefonu na laptopie") else if (phone) "Laptop na tym telefonie" else "Dźwięk laptopa na telefonie"
    val about = when {
        v.phase == Phase.ASKING && f.fromPhone && !phone -> "Potwierdź na telefonie"
        v.phase == Phase.ASKING -> "Łączę…"
        v.phase == Phase.ON -> if (f == Feed.PHONE_SOUND) "Gra na laptopie" else "Gra na telefonie"
        v.why != null && v.why != Why.ENDED && !(now.busy && v.why == Why.LOST) && v.why != now.of(Feed.SCREEN).why -> why(v.why!!, x, f)
        f == Feed.PHONE_SOUND -> "Muzyka z telefonu na głośnikach laptopa"
        else -> "Słuchaj laptopa na słuchawkach telefonu"
    }
    // Suwak jest tam, gdzie słychać dźwięk, a na laptopie także przy tym, co wysyła.
    val slider = v.phase == Phase.ON && !(phone && f == Feed.PHONE_SOUND)
    Column(Modifier.fillMaxWidth().clip(R.l).background(p.card).padding(horizontal = 14.dp, vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(13.dp)) {
            Tile(if (f == Feed.PHONE_SOUND) Ic.Volume else Ic.Head, f == Feed.PHONE_SOUND)
            Box(Modifier.weight(1f)) { Tick(name, about, v.phase != Phase.OFF) { on -> ui.live(x.id, f, on) } }
        }
        if (slider) Box(Modifier.padding(bottom = 8.dp)) { Volume(ui, f) }
    }
}

internal fun why(w: Why, x: Peer, f: Feed): String = when (w) {
    Why.LOCKED -> if (f == Feed.SCREEN) "Telefon został zablokowany, więc Android zakończył pokazywanie." else "Dźwięk ucichł, bo telefon został zablokowany."
    Why.DENIED -> "Na telefonie nie było zgody."
    Why.LOST -> "Połączenie z ${x.name} zostało przerwane."
    Why.SILENT -> "Nikt nie odpowiedział na telefonie."
    Why.UNSUPPORTED -> "Zaktualizuj SyncPhone na urządzeniu ${x.name}."
    Why.FAILED -> if (f == Feed.CAMERA) "Kamera telefonu nie ruszyła. Zamknij inne aplikacje z aparatem i spróbuj jeszcze raz." else if (f == Feed.COMPUTER_SOUND) "Laptop nie oddał dźwięku. Zainstaluj pakiet pulseaudio-utils." else "Telefon nie mógł zacząć. Spróbuj jeszcze raz."
    Why.ENDED -> ""
}

@Composable
internal fun Trouble(text: String) = Row(Modifier.fillMaxWidth().clip(R.l).background(p.phoneTint).padding(14.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
    Icon(Ic.Lock, 22.dp, p.phoneInk); T(text, 15.sp, color = p.phoneInk, modifier = Modifier.weight(1f))
}

@Composable
private fun minutes(since: Long): String {
    val now by produceState(System.currentTimeMillis()) { while (true) { delay(10_000); value = System.currentTimeMillis() } }
    val m = ((now - since) / 60_000).toInt()
    return if (m < 1) "Od chwili" else "Od ${plural(m, "minuty", "minut", "minut").trim()}"
}

@Composable
fun LiveScreen(ui: Ui, s: NodeState, wide: Boolean) {
    val peers = livePeers(s, ui.host.phone)
    val x = peers.find { it.id == ui.livePeer } ?: peers.firstOrNull { (s.live[it.id] ?: LiveState()).busy } ?: peers.firstOrNull { it.id in s.online } ?: peers.firstOrNull()
    val live = x?.let { s.live[it.id] } ?: LiveState(); val screen = live.of(Feed.SCREEN); val phone = ui.host.phone
    Page(ui, wide, "Na żywo", back = false, actions = {
        if (x != null && !phone) {
            Row(horizontalArrangement = Arrangement.spacedBy(9.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Ic.Phone, 24.dp, p.phone)
                Column { if (peers.size > 1) Menu(x.name, peers.map { q -> q.name to { ui.livePeer = q.id } }, "Wybierz telefon") else T(x.name, bold = true)
                    Mut(if (x.id in s.online) "W sieci" + (s.battery[x.id]?.let { ", bateria $it%" } ?: "") else "Poza zasięgiem", 14.sp) }
            }
            if (screen.phase == Phase.ON) Pill("Zakończ", { ui.live(x.id, Feed.SCREEN, false) }, icon = Ic.Close, tone = Tone.Card)
        } else if (x != null && peers.size > 1) Menu(x.name, peers.map { q -> q.name to { ui.livePeer = q.id } }, "Wybierz komputer")
    }) {
        if (x == null) {
            Mut(if (phone) "Najpierw połącz telefon z komputerem." else "Najpierw połącz laptop z telefonem."); Pill("Połącz", { ui.go(Screen.Pair) }, icon = Ic.Plus); return@Page
        }
        val problem = when { live.lost -> "Sieć zniknęła na chwilę. Wracam, gdy tylko się pojawi."; screen.why != null && screen.why != Why.ENDED && screen.phase == Phase.OFF -> why(screen.why!!, x, Feed.SCREEN); else -> null }
        if (phone) {
            if (screen.phase == Phase.ON) {
                Column(Modifier.fillMaxWidth().clip(R.l).background(p.phoneTint).padding(18.dp), Arrangement.spacedBy(14.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(13.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(46.dp).clip(R.m).background(p.bg), Alignment.Center) { Icon(Ic.Live, 26.dp, p.phone) }
                        Column { T("${x.name} widzi ten ekran", 19.sp, true, p.phoneInk); T(minutes(screen.since) + if (live.on(Feed.PHONE_SOUND)) ", z dźwiękiem" else ", bez dźwięku", 15.sp, color = p.phoneInk) }
                    }
                    Pill("Zakończ pokazywanie", { ui.live(x.id, Feed.SCREEN, false) }, Modifier.fillMaxWidth(), Ic.Close, big = true)
                }
                if (live.lost) Trouble(problem!!)
                if (ui.host.whole) Box(Modifier.clip(R.l).background(p.card).padding(horizontal = 14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(13.dp)) { Tile(Ic.Mouse, true)
                        Tick("Sterowanie z laptopa", if (live.canControl) "Mysz i klawiatura działają w telefonie" else "Wymaga jednorazowej zgody w ustawieniach", live.control) { ui.host.control(x.id, it) } }
                }
            } else {
                Column(Modifier.fillMaxWidth().clip(R.l).background(p.computerTint).padding(18.dp), Arrangement.spacedBy(14.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Bottom) { Device(112.dp, 76.dp, 5.dp, 9.dp); Device(38.dp, 66.dp, 4.dp, 8.dp) }
                        Column(Modifier.weight(1f)) { T("Pokaż ten ekran na laptopie", 18.sp, true); T(if (x.id in s.online) "Razem z dźwiękiem" else "${x.name} jest poza zasięgiem", 14.sp) }
                    }
                    if (screen.phase == Phase.ASKING) Pill("Anuluj", { ui.live(x.id, Feed.SCREEN, false) }, Modifier.fillMaxWidth(), Ic.Close, big = true)
                    else Pill("Pokaż na ${x.name}", { ui.live(x.id, Feed.SCREEN, true) }, Modifier.fillMaxWidth(), Ic.Live, big = true, enabled = x.id in s.online)
                }
                if (problem != null) Trouble(problem)
            }
            ControlRow(ui, x)
            H2("Do rozmów wideo")
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { CameraRow(ui, s, x); MicRow(ui, s, x) }
            H2(if (screen.phase == Phase.ON) "Dźwięk" else "Sam dźwięk")
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { SoundRow(ui, s, x, Feed.PHONE_SOUND); SoundRow(ui, s, x, Feed.COMPUTER_SOUND) }
        } else if (live.of(Feed.CONTROL).phase == Phase.ASKING) ControlQuestion(ui, s, x)
        else BoxWithConstraints {
            val two = maxWidth >= 740.dp
            val left = @Composable { m: Modifier ->
                if (screen.phase == Phase.ON) Column(m.clip(R.l).background(p.card).padding(16.dp), Arrangement.spacedBy(14.dp), Alignment.CenterHorizontally) {
                    if (live.lost) Trouble(problem!!)
                    ui.host.video?.invoke(Modifier.fillMaxWidth().height(540.dp), x, live)
                    if (live.control) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { NavKeys(ui, x, p.bg, p.ink) }
                } else Hero(ui, s, x, screen, m)
            }
            val right = @Composable { m: Modifier -> Column(m, Arrangement.spacedBy(12.dp)) {
                if (live.on(Feed.CONTROL)) Controlled(ui, x)
                if (problem != null && screen.phase == Phase.OFF) Trouble(problem)
                if (screen.phase == Phase.ON) {
                    H2("Obraz")
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Pill("Pełny ekran", { ui.go(Screen.Film) }, Modifier.weight(1f), Ic.Full); Pill("Zrzut", { ui.host.shot() }, Modifier.weight(1f), Ic.Shot, Tone.Tint) }
                    if (!live.hasControl) Mut("Mysz i klawiatura działają z pełną wersją aplikacji w telefonie.", 14.sp)
                    else Row(Modifier.clip(R.l).background(p.card).padding(horizontal = 14.dp), Arrangement.spacedBy(13.dp), Alignment.CenterVertically) { Tile(Ic.Mouse, true)
                        Tick("Steruj myszą i klawiaturą", if (live.canControl) (if (live.control) "Kliknij obraz i używaj telefonu" else "Tylko podgląd") else "Wymaga jednorazowej zgody w telefonie", live.control) { ui.host.control(x.id, it) } }
                    Spacer(Modifier.height(4.dp))
                }
                if (screen.phase != Phase.ON) { H2("Do rozmów wideo"); CameraRow(ui, s, x); MicRow(ui, s, x); Spacer(Modifier.height(4.dp)) }
                H2(if (screen.phase == Phase.ON) "Dźwięk" else "Sam dźwięk")
                SoundRow(ui, s, x, Feed.PHONE_SOUND); SoundRow(ui, s, x, Feed.COMPUTER_SOUND)
                if (screen.phase == Phase.ON) { Spacer(Modifier.height(4.dp)); H2("Do rozmów wideo"); CameraRow(ui, s, x); MicRow(ui, s, x) }
                Mut("Niektóre aplikacje w telefonie nie pozwalają przekazać dźwięku ani obrazu, na przykład filmy z zabezpieczeniem.", 14.sp)
            } }
            if (two) Row(horizontalArrangement = Arrangement.spacedBy(32.dp)) { left(Modifier.weight(3f)); right(Modifier.weight(2f)) }
            else Column(verticalArrangement = Arrangement.spacedBy(24.dp)) { left(Modifier.fillMaxWidth()); right(Modifier.fillMaxWidth()) }
        }
    }
}

@Composable
private fun Hero(ui: Ui, s: NodeState, x: Peer, screen: FeedState, m: Modifier) = Row(m.clip(R.l).background(p.computerTint).padding(horizontal = 28.dp, vertical = 32.dp), Arrangement.spacedBy(28.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
    Box(Modifier.rotate(-4f)) { AlbumPhone() }
    Column(Modifier.weight(1f), Arrangement.spacedBy(14.dp)) {
        H1(if (screen.phase == Phase.ASKING) "Potwierdź na telefonie" else "Ekran telefonu w oknie na laptopie", 27.sp, lines = 4)
        T(if (screen.phase == Phase.ASKING) "Na ekranie ${x.name} pojawiła się prośba. Jeśli jej nie widać, zajrzyj do powiadomień." else "Zdjęcia, filmy i gry na dużym ekranie, razem z dźwiękiem.")
        if (screen.phase == Phase.ASKING) Pill("Anuluj", { ui.live(x.id, Feed.SCREEN, false) }, icon = Ic.Close, big = true)
        else Pill(if (screen.why == Why.LOCKED) "Poproś jeszcze raz" else "Pokaż ekran telefonu", { ui.live(x.id, Feed.SCREEN, true) }, icon = Ic.Live, big = true, enabled = x.id in s.online)
        Mut("Telefon zapyta o zgodę za każdym razem.", 14.sp)
    }
}

@Composable
private fun NavKeys(ui: Ui, x: Peer, bg: Color, fg: Color) { for ((i, l, k) in listOf(Triple(Ic.Back, "Wstecz", 0), Triple(Ic.Home, "Ekran główny", 1), Triple(Ic.Square, "Ostatnie aplikacje", 2)))
    IconBtn(i, l, { ui.node.live.find(x.id)?.send(LiveMsg("nav", k = k)) }, bg, fg) }

/** Sam obraz na całym ekranie; pasek znika, gdy mysz leży spokojnie. */
@Composable
fun FilmScreen(ui: Ui, s: NodeState) {
    val x = livePeers(s, ui.host.phone).firstOrNull { (s.live[it.id] ?: LiveState()).on(Feed.SCREEN) }
    if (x == null) { LaunchedEffect(Unit) { ui.back() }; return }
    val live = s.live[x.id]!!
    DisposableEffect(Unit) { ui.host.fullscreen(true); onDispose { ui.host.fullscreen(false) } }
    var show by remember { mutableStateOf(true) }; var moved by remember { mutableStateOf(0) }
    LaunchedEffect(moved) { show = true; delay(3000); show = false }
    Box(Modifier.fillMaxSize().background(Color.Black).then(ui.host.onMouse { moved++ })) {
        ui.host.video?.invoke(Modifier.fillMaxSize(), x, live)
        val dark = Color(0xe00f1216)
        if (show || live.lost) Box(Modifier.padding(20.dp).clip(R.m).background(dark).padding(14.dp, 9.dp)) { T(if (live.lost) "Sieć zniknęła na chwilę" else "${x.name} na żywo", 16.sp, true, Color.White) }
        if (show) Row(Modifier.align(Alignment.BottomCenter).padding(24.dp).clip(R.l).background(dark).padding(10.dp, 8.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
            if (live.control) { NavKeys(ui, x, Color.Transparent, Color.White); Box(Modifier.padding(horizontal = 6.dp).size(1.dp, 28.dp).background(Color(0xff59616d))) }
            if (live.on(Feed.PHONE_SOUND)) { Icon(Ic.Volume, 24.dp, Color.White); var v by remember { mutableStateOf(ui.host.volume(Feed.PHONE_SOUND)) }
                Level(v, Color(0xff86a3ff), Color(0xff59616d), Modifier.width(140.dp)) { v = it; moved++; ui.host.setVolume(Feed.PHONE_SOUND, it) } }
            IconBtn(Ic.Shot, "Zrzut ekranu", { ui.host.shot() }, fg = Color.White)
            CompositionLocalProvider(LocalPalette provides Dark) { Pill("Zamknij pełny ekran", { ui.back() }, icon = Ic.Full) }
        }
    }
}

/** Osoba przy biurku z makiety kamery. */
internal fun DrawScope.person() {
    val k = maxOf(size.width / 640f, size.height / 400f)
    withTransform({ translate((size.width - 640 * k) / 2, (size.height - 400 * k) / 2); scale(k, k, Offset.Zero) }) {
        drawRect(Color(0xfff0c9a8), Offset.Zero, Size(640f, 400f)); drawRect(Color(0xffbcd9e8), Offset(60f, 40f), Size(170f, 190f))
        shape(60f, 170f, 120f, 120f, 170f, 160f, 230f, 100f, 230f, 230f, 60f, 230f, color = Color(0xff7ea9bd)); drawRect(Color.White, Offset(141f, 40f), Size(8f, 190f)); drawRect(Color.White, Offset(60f, 131f), Size(170f, 8f))
        drawRect(Color(0xff8f5333), Offset(450f, 70f), Size(140f, 12f)); drawRect(Color(0xff2f5bea), Offset(465f, 28f), Size(16f, 42f)); drawRect(Color(0xffd9480f), Offset(485f, 18f), Size(18f, 52f)); drawRect(Color.White, Offset(508f, 34f), Size(14f, 36f))
        drawPath(Path().apply { moveTo(180f, 400f); cubicTo(180f, 310f, 240f, 275f, 320f, 275f); cubicTo(400f, 275f, 460f, 310f, 460f, 400f); close() }, Color(0xff2f5bea))
        drawRoundRect(Color(0xffc98560), Offset(292f, 220f), Size(56f, 75f), CornerRadius(26f)); drawOval(Color(0xffe0a27c), Offset(262f, 110f), Size(116f, 140f))
        drawPath(Path().apply { moveTo(258f, 180f); cubicTo(246f, 110f, 280f, 76f, 324f, 76f); cubicTo(368f, 76f, 396f, 112f, 382f, 176f); cubicTo(372f, 142f, 354f, 128f, 328f, 126f); cubicTo(298f, 126f, 272f, 140f, 258f, 180f); close() }, Color(0xff3a2119))
        drawPath(Path().apply { moveTo(298f, 208f); quadraticTo(320f, 226f, 342f, 208f) }, Color(0xff8a4a30), style = androidx.compose.ui.graphics.drawscope.Stroke(5f))
        drawCircle(Color(0xff3a2119), 5f, Offset(300f, 178f)); drawCircle(Color(0xff3a2119), 5f, Offset(342f, 178f))
    }
}
