package pl.syncphone.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pl.syncphone.core.*

private fun state(s: NodeState, x: Peer) = s.live[x.id] ?: LiveState()

/** Kamera i mikrofon ruszają razem, bo w rozmowie prawie zawsze potrzebne są oba. */
private fun startCamera(ui: Ui, x: Peer) {
    if (!ui.host.cameraReady()) { ui.livePeer = x.id; ui.go(Screen.CameraSetup); return }
    ui.livePeer = x.id; ui.live(x.id, Feed.CAMERA, true); ui.live(x.id, Feed.MIC, true)
    if (!ui.host.phone) ui.go(Screen.Camera)
}
private fun endCamera(ui: Ui, x: Peer) { ui.live(x.id, Feed.CAMERA, false); ui.live(x.id, Feed.MIC, false) }

private fun lensName(l: Int) = when (l) { 1 -> tr("Szeroka", "Wide"); 2 -> tr("Przednia", "Front"); else -> tr("Tylna", "Back") }

@Composable
internal fun CameraRow(ui: Ui, s: NodeState, x: Peer) {
    val v = state(s, x).of(Feed.CAMERA); val phone = ui.host.phone
    val about = when { v.phase == Phase.ASKING -> if (phone) tr("Łączę…", "Connecting…") else tr("Potwierdź na telefonie", "Confirm on the phone"); v.phase == Phase.ON -> tr("Działa jako „SyncPhone”", "Working as “SyncPhone”"); v.why != null && v.why != Why.ENDED -> why(v.why!!, x, Feed.CAMERA); else -> tr("W Meet, Zoom i OBS", "In Meet, Zoom and OBS") }
    val button = @Composable { m: Modifier -> when (v.phase) {
        Phase.OFF -> Pill(if (phone) tr("Włącz", "Turn on") else tr("Włącz kamerę", "Turn on camera"), { startCamera(ui, x) }, m, if (phone) null else Ic.Video, enabled = x.id in s.online)
        Phase.ASKING -> Pill(tr("Anuluj", "Cancel"), { endCamera(ui, x) }, m, tone = Tone.Tint)
        Phase.ON -> Pill(tr("Podgląd", "Preview"), { ui.livePeer = x.id; ui.go(Screen.Camera) }, m, if (phone) null else Ic.Video, Tone.Tint)
    } }
    Column(Modifier.fillMaxWidth().clip(R.l).background(p.card).padding(14.dp, 12.dp), Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(13.dp)) {
            Tile(Ic.Video, true)
            Column(Modifier.weight(1f)) { T(if (phone) tr("Kamera dla laptopa", "Camera for the laptop") else tr("Telefon jako kamera", "Phone as a camera"), bold = true); Mut(about, 14.sp) }
            if (phone) button(Modifier)
        }
        if (!phone) button(Modifier.fillMaxWidth())
    }
}

@Composable
internal fun MicRow(ui: Ui, s: NodeState, x: Peer, inCall: Boolean = false) {
    val now = state(s, x); val v = now.of(Feed.MIC); val phone = ui.host.phone
    val about = when { v.phase == Phase.ASKING -> if (phone) tr("Łączę…", "Connecting…") else tr("Potwierdź na telefonie", "Confirm on the phone"); v.phase == Phase.ON || inCall && v.why == null -> tr("W rozmowie jako „SyncPhone”", "In your call as “SyncPhone”")
        v.why != null && v.why != Why.ENDED && v.why != now.of(Feed.CAMERA).why -> why(v.why!!, x, Feed.MIC); else -> tr("Działa też bez kamery", "Works without the camera too") }
    Column(Modifier.fillMaxWidth().clip(R.l).background(p.card).padding(horizontal = 14.dp, vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(13.dp)) {
            Tile(Ic.Mic, true)
            Box(Modifier.weight(1f)) { Tick(if (inCall) tr("Mikrofon telefonu", "Phone microphone") else if (phone) tr("Mikrofon dla laptopa", "Microphone for the laptop") else tr("Telefon jako mikrofon", "Phone as a microphone"), about, v.phase != Phase.OFF) { ui.live(x.id, Feed.MIC, it) } }
        }
        if (v.phase == Phase.ON && !phone) Box(Modifier.padding(bottom = 8.dp)) { Volume(ui, Feed.MIC) }
    }
}

private fun peer(ui: Ui, s: NodeState): Peer? { val l = livePeers(s, ui.host.phone); return l.find { state(s, it).of(Feed.CAMERA).phase != Phase.OFF } ?: l.find { it.id == ui.livePeer } ?: l.firstOrNull() }

/** Kamera na komputerze: podgląd tego, co widzą inni, i ustawienia. */
@Composable
internal fun CameraScreen(ui: Ui, s: NodeState, wide: Boolean) {
    val x = peer(ui, s); if (x == null) { LaunchedEffect(Unit) { ui.back() }; return }
    val now = state(s, x); val v = now.of(Feed.CAMERA); val cam = now.cam ?: Cam()
    fun set(c: Cam) = ui.host.setCam(x.id, c)
    val ready = remember(v.phase) { ui.host.cameraReady() }
    // Zakończenie w telefonie też zamyka ten ekran.
    // Tuż po włączeniu widać jeszcze stary stan, więc liczy się dopiero koniec tego, co działało.
    var worked by remember { mutableStateOf(false) }
    LaunchedEffect(v.phase, v.why) { if (v.phase != Phase.OFF) worked = true else if (worked && v.why == Why.ENDED) ui.back() }
    Page(ui, wide, tr("Kamera", "Camera"), actions = { if (v.phase != Phase.OFF) Pill(if (v.phase == Phase.ON) tr("Zakończ", "End") else tr("Anuluj", "Cancel"), { endCamera(ui, x); ui.back() }, icon = Ic.Close, tone = Tone.Card) }) {
        BoxWithConstraints {
            val left = @Composable { m: Modifier -> Column(m, Arrangement.spacedBy(14.dp)) {
                Box(Modifier.fillMaxWidth().aspectRatio(16f / 9).clip(R.l).background(if (v.phase == Phase.ON) Color.Black else p.computerTint), Alignment.Center) {
                    if (v.phase == Phase.ON) ui.host.camera?.invoke(Modifier.fillMaxSize(), x, now)
                    else Column(Modifier.padding(24.dp), Arrangement.spacedBy(14.dp), Alignment.CenterHorizontally) {
                        Icon(Ic.Video, 40.dp, p.computer)
                        H1(if (v.phase == Phase.ASKING) tr("Potwierdź na telefonie", "Confirm on the phone") else tr("Kamera jest wyłączona", "The camera is off"), 24.sp)
                        T(if (v.phase == Phase.ASKING) tr("Jeśli nie widać tam prośby, zajrzyj do powiadomień.", "If you don't see the request there, check the notifications.") else v.why?.let { why(it, x, Feed.CAMERA) } ?: "")
                        if (v.phase == Phase.OFF) Pill(tr("Włącz kamerę", "Turn on camera"), { startCamera(ui, x) }, icon = Ic.Video, big = true, enabled = x.id in s.online)
                    }
                }
                if (now.lost) Trouble(tr("Sieć zniknęła na chwilę. Wracam, gdy tylko się pojawi.", "The network dropped for a moment. It will resume as soon as it's back."))
                if (ready) Column(Modifier.fillMaxWidth().clip(R.l).background(p.computerTint).padding(18.dp, 16.dp)) {
                    T(tr("W rozmowie wybierz kamerę „SyncPhone”", "In your call, choose the “SyncPhone” camera"), 17.sp, true, p.computerInk); T(tr("Znajdziesz ją w ustawieniach kamery w Meet, Zoom albo OBS. Obraz jest poziomy, więc najlepiej połóż telefon na boku.", "You'll find it in the camera settings in Meet, Zoom or OBS. The picture is horizontal, so it's best to lay the phone on its side."), 15.sp, color = p.computerInk)
                }
                else Column(Modifier.fillMaxWidth().clip(R.l).background(p.computerTint).padding(18.dp, 16.dp), Arrangement.spacedBy(12.dp)) {
                    T(tr("Inne programy jeszcze nie widzą tej kamery. Potrzebny jest jeden dodatek do systemu.", "Other programs can't see this camera yet. Your system needs one add-on."), 15.sp, color = p.computerInk); Pill(tr("Zainstaluj dodatek", "Install the add-on"), { ui.go(Screen.CameraSetup) })
                }
            } }
            val right = @Composable { m: Modifier -> Column(m, Arrangement.spacedBy(12.dp)) {
                if (v.phase == Phase.ON) {
                    H2(tr("Kamera", "Camera"))
                    if (cam.lenses.size > 1) Segments(cam.lenses.map { lensName(it) to it }, cam.lens) { set(cam.copy(lens = it)) }
                    Segments(listOf("720p" to false, "1080p" to true), cam.hd) { set(cam.copy(hd = it)) }
                    Option(Ic.Flip, tr("Odbicie lustrzane", "Mirror image"), tr("Tak jak w lustrze", "Like looking in a mirror"), cam.mirror) { set(cam.copy(mirror = it)) }
                    if (cam.hasLight) Option(Ic.Light, tr("Lampa telefonu", "Phone light"), tr("Doświetla twarz", "Lights up your face"), cam.light) { set(cam.copy(light = it)) }
                    Spacer(Modifier.height(4.dp))
                }
                H2(tr("Mikrofon", "Microphone")); MicRow(ui, s, x, v.phase == Phase.ON)
            } }
            if (maxWidth >= 740.dp) Row(horizontalArrangement = Arrangement.spacedBy(32.dp)) { left(Modifier.weight(3f)); right(Modifier.weight(2f)) }
            else Column(verticalArrangement = Arrangement.spacedBy(24.dp)) { left(Modifier.fillMaxWidth()); right(Modifier.fillMaxWidth()) }
        }
    }
}

@Composable
private fun Option(i: Ic, name: String, about: String, on: Boolean, set: (Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth().clip(R.l).background(p.card).padding(horizontal = 14.dp, vertical = 4.dp), Arrangement.spacedBy(13.dp), Alignment.CenterVertically) { Tile(i, true); Box(Modifier.weight(1f)) { Tick(name, about, on, onChange = set) } }

/** Kamera w telefonie: duży podgląd i to, co przydaje się w trakcie rozmowy. */
@Composable
internal fun PhoneCameraScreen(ui: Ui, s: NodeState) {
    val x = peer(ui, s); val now = x?.let { state(s, it) } ?: LiveState()
    if (x == null || now.of(Feed.CAMERA).phase == Phase.OFF) { LaunchedEffect(Unit) { ui.back() }; return }
    DisposableEffect(Unit) { ui.host.overPhoto(true); onDispose { ui.host.overPhoto(false) } }
    val cam = now.cam ?: Cam(); val mic = now.of(Feed.MIC).phase != Phase.OFF
    val look = @Composable { m: Modifier -> Box(m.background(Color.Black)) {
        if (now.on(Feed.CAMERA)) ui.host.camera?.invoke(Modifier.fillMaxSize(), x, now)
        Box(Modifier.statusBarsPadding().padding(20.dp, 12.dp).clip(R.m).background(Color(0xe00f1216)).padding(14.dp, 8.dp)) { T(if (now.lost) tr("Sieć zniknęła na chwilę", "The network dropped for a moment") else tr("${x.name} widzi kamerę", "${x.name} sees the camera"), bold = true, color = Color.White) }
    } }
    val panel = @Composable { m: Modifier, tall: Boolean -> Column(m.background(p.bg).navigationBarsPadding().padding(20.dp, 18.dp), Arrangement.spacedBy(12.dp)) {
        Column { H1(tr("Kamera dla laptopa", "Camera for the laptop"), 20.sp); if (tall) Mut(tr("Połóż telefon na boku, a obraz wypełni cały kadr.", "Lay the phone on its side and the picture will fill the frame."), 14.sp) }
        if (cam.lenses.size > 1) Segments(cam.lenses.map { lensName(it) to it }, cam.lens) { ui.host.setCam(x.id, cam.copy(lens = it)) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Quick(Ic.Mic, if (mic) tr("Wycisz", "Mute") else tr("Włącz głos", "Unmute"), !mic, Modifier.weight(1f)) { ui.live(x.id, Feed.MIC, !mic) }
            if (cam.hasLight) Quick(Ic.Light, tr("Lampa", "Light"), cam.light, Modifier.weight(1f)) { ui.host.setCam(x.id, cam.copy(light = !cam.light)) }
            Quick(Ic.Flip, tr("Lustro", "Mirror"), cam.mirror, Modifier.weight(1f)) { ui.host.setCam(x.id, cam.copy(mirror = !cam.mirror)) }
        }
        Pill(tr("Zakończ", "End"), { endCamera(ui, x) }, Modifier.fillMaxWidth(), Ic.Close, big = true)
    } }
    // Do rozmowy telefon zwykle leży na boku, więc wtedy panel jest obok podglądu.
    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (maxWidth > maxHeight) Row { look(Modifier.weight(1f).fillMaxHeight()); panel(Modifier.width(320.dp).fillMaxHeight().verticalScroll(rememberScrollState()), false) }
        else Column { look(Modifier.weight(1f).fillMaxWidth()); panel(Modifier.fillMaxWidth(), true) }
    }
}

@Composable
private fun Quick(i: Ic, name: String, on: Boolean, m: Modifier, click: () -> Unit) =
    Column(m.heightIn(min = 64.dp).clip(R.m).background(if (on) p.btn else p.card).clickable(role = Role.Button, onClick = click).padding(4.dp, 8.dp), Arrangement.spacedBy(4.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        Icon(i, 23.dp, if (on) p.onBtn else p.ink); T(name, 13.sp, true, if (on) p.onBtn else p.ink, lines = 1) }

/** Pierwsze włączenie: wirtualna kamera to moduł systemu, więc trzeba podać hasło. */
@Composable
internal fun CameraSetupScreen(ui: Ui, s: NodeState, wide: Boolean) {
    val x = peer(ui, s); val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }; var trouble by remember { mutableStateOf<String?>(null) }
    fun add() { busy = true; trouble = null; scope.launch { val r = withContext(Dispatchers.IO) { ui.host.addCamera() }; busy = false; trouble = r; if (r == null) { ui.back(); if (x != null && state(s, x).of(Feed.CAMERA).phase == Phase.OFF) startCamera(ui, x) } } }
    Page(ui, wide, tr("Kamera", "Camera")) {
        BoxWithConstraints(Modifier.widthIn(max = 900.dp)) {
            val picture = @Composable { m: Modifier -> Canvas(m.height(300.dp).clip(R.l)) { person() } }
            val text = @Composable { m: Modifier -> Column(m, Arrangement.spacedBy(18.dp)) {
                H1(tr("Kamera potrzebuje jednego dodatku", "The camera needs one add-on"), 27.sp); T(tr("Robisz to raz. Bez niego inne programy nie zobaczą kamery telefonu.", "You do this once. Without it, other programs can't see the phone's camera."))
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { for (l in listOf(tr("Ubuntu poprosi o Twoje hasło.", "Ubuntu will ask for your password."), tr("Doinstaluje się moduł v4l2loopback z repozytorium Ubuntu.", "The v4l2loopback module will be installed from the Ubuntu repository."), tr("Kamera „SyncPhone” pojawi się w Meet, Zoom i OBS.", "The “SyncPhone” camera will appear in Meet, Zoom and OBS.")))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { Icon(Ic.Check, 22.dp, p.computer); T(l, modifier = Modifier.weight(1f)) } }
                if (trouble != null) Trouble(trouble!!)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { Pill(if (busy) tr("Instaluję…", "Installing…") else if (trouble != null) tr("Spróbuj jeszcze raz", "Try again") else tr("Zainstaluj dodatek", "Install the add-on"), ::add, big = true, enabled = !busy); Pill(tr("Nie teraz", "Not now"), { ui.back() }, tone = Tone.Card, big = true, enabled = !busy) }
                Mut(if (busy) tr("Może to potrwać kilka minut.", "This may take a few minutes.") else tr("Mikrofon, ekran i dźwięk działają bez tego dodatku.", "The microphone, screen and sound work without this add-on."), 14.sp)
            } }
            if (maxWidth >= 700.dp) Row(horizontalArrangement = Arrangement.spacedBy(36.dp), verticalAlignment = Alignment.CenterVertically) { picture(Modifier.weight(1f)); text(Modifier.weight(1.15f)) }
            else Column(verticalArrangement = Arrangement.spacedBy(24.dp)) { picture(Modifier.fillMaxWidth()); text(Modifier.fillMaxWidth()) }
        }
    }
}
