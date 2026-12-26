package pl.syncphone.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import pl.syncphone.core.*
import java.io.File

// ---- wspólne kawałki ekranów ----

@Composable
internal fun Page(ui: Ui, wide: Boolean, title: String, about: String? = null, back: Boolean = true, actions: @Composable RowScope.() -> Unit = {}, foot: (@Composable RowScope.() -> Unit)? = null, body: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxSize().then(if (wide) Modifier else Modifier.statusBarsPadding())) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = if (wide) 32.dp else 20.dp, vertical = if (wide) 26.dp else 14.dp), Arrangement.spacedBy(if (wide) 24.dp else 20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (back) IconBtn(Ic.Back, "Wróć", { ui.back() }, p.card)
                Column(Modifier.weight(1f)) { H1(title, if (wide) 34.sp else 28.sp); if (about != null) Mut(about) }
                actions()
            }
            body()
        }
        if (foot != null) Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = if (wide) 32.dp else 20.dp, vertical = 14.dp), Arrangement.spacedBy(10.dp), content = foot)
    }

/** Dwie kolumny na szerokim ekranie, jedna na telefonie. */
@Composable
internal fun Split(wide: Boolean, gap: Dp = 40.dp, a: @Composable ColumnScope.() -> Unit, b: @Composable ColumnScope.() -> Unit) =
    if (wide) Row(horizontalArrangement = Arrangement.spacedBy(gap)) { Column(Modifier.weight(1f), Arrangement.spacedBy(16.dp), content = a); Column(Modifier.weight(1f), Arrangement.spacedBy(16.dp), content = b) }
    else { Column(verticalArrangement = Arrangement.spacedBy(16.dp), content = a); Column(verticalArrangement = Arrangement.spacedBy(16.dp), content = b) }

private fun kindIcon(k: Kind) = if (k == Kind.PHONE) Ic.Phone else Ic.Laptop
@Composable private fun kindColor(k: Kind) = if (k == Kind.PHONE) p.phone else p.computer

private fun direction(m: Mode, phone: Boolean) = if (m == Mode.BOTH) Ic.Sync else if ((m == Mode.SEND) == phone) Ic.Right else Ic.Left

private class Look(val icon: Ic?, val text: String, val phone: Boolean)

/** Krótki stan folderu do etykiety. */
private fun look(s: NodeState, f: Folder, phone: Boolean): Look {
    val st = s.status[f.id]; val shares = f.shares.filterValues { !it.ended }
    val mode = shares.values.map { it.mode }.distinct().singleOrNull() ?: Mode.BOTH
    val icon = direction(mode, phone)
    val pr = st?.progress
    return when {
        s.config.paused -> Look(null, "Wstrzymane", false)
        pr != null -> Look(icon, "${(pr.fraction * 100).toInt()}%", true)
        st?.error != null -> Look(null, "Wymaga uwagi", true)
        shares.isEmpty() -> Look(null, "Tylko tutaj", false)
        f.manual -> Look(null, "Na życzenie", false)
        shares.values.all { !it.accepted } -> Look(icon, "Czeka na przyjęcie", false)
        shares.keys.none { it in s.online } -> Look(icon, "Czeka na sieć", false)
        shares.keys.filter { it in s.online }.all { (st?.lastSync?.get(it) ?: 0) > 0 } -> Look(icon, "Aktualne", false)
        else -> Look(icon, "Sprawdzam", false)
    }
}

private fun withWhom(s: NodeState, f: Folder): String {
    val names = f.shares.filterValues { !it.ended }.keys.mapNotNull { id -> s.config.peers.find { it.id == id && !it.mine }?.name }
    return if (names.isEmpty()) files(s.status[f.id]?.files ?: 0) else "Dostęp: " + names.joinToString()
}

@Composable
private fun PeerRow(peer: Peer, about: String, control: @Composable () -> Unit) = Row(Modifier.fillMaxWidth().heightIn(min = 60.dp), Arrangement.spacedBy(13.dp), Alignment.CenterVertically) {
    if (peer.mine) Icon(kindIcon(peer.kind), 28.dp, kindColor(peer.kind)) else Avatar(peer.name, peer.name.length % 2 == 0)
    Column(Modifier.weight(1f)) { T(peer.name, bold = true, lines = 1); Mut(about, 14.sp) }
    control()
}

@Composable
internal fun Banner(icon: Ic, text: String, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clip(R.m).background(p.phoneTint).clickable(role = Role.Button, onClick = onClick).heightIn(min = 52.dp).padding(16.dp, 8.dp),
    Arrangement.spacedBy(11.dp), Alignment.CenterVertically) { Icon(icon, 21.dp, p.phoneInk); T(text, 15.sp, true, p.phoneInk, Modifier.weight(1f)); Icon(Ic.Right, 18.dp, p.phoneInk) }

// ---- start ----

@Composable
fun StartScreen(ui: Ui, s: NodeState, wide: Boolean) {
    val folders = s.config.folders
    val mine = s.config.peers.filter { it.mine }
    Page(ui, wide, "Twoje foldery", null, back = false, actions = {
        if (wide) { DeviceChips(ui, s, mine); Pill("Dodaj folder", { ui.go(Screen.New) }, icon = Ic.Plus) } else IconBtn(Ic.Plus, "Dodaj folder", { ui.go(Screen.New) }, p.card)
    }) {
        if (!wide) (mine.filter { it.id in s.online }.ifEmpty { mine.take(1) }).forEach { DeviceCard(ui, s, it) }
        Updates(ui, s)
        for (o in s.config.offers) Banner(Ic.Folder, "${s.config.peers.find { it.id == o.from }?.name ?: "Ktoś"} udostępnia Ci folder ${o.name}") { ui.go(Screen.Accept(o.folderId)) }
        s.sending?.let { SendingBar(ui, it) }
        if (folders.isEmpty()) {
            Box(Modifier.fillMaxWidth().height(if (wide) 300.dp else 220.dp).clip(R.l)) { Papers(Modifier.fillMaxSize()) }
            H2("Nie ma jeszcze wspólnych folderów"); Mut("Wybierz folder, a jego zawartość pojawi się na drugim urządzeniu i będzie się aktualizować sama.")
            Row { Pill("Dodaj pierwszy folder", { ui.go(Screen.New) }, icon = Ic.Plus) }
        } else if (wide) {
            Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                Box(Modifier.weight(1f)) { HeroCard(ui, s, folders[0], 372.dp) }
                Column(Modifier.weight(1f), Arrangement.spacedBy(22.dp)) {
                    val rest = folders.drop(1).take(3)
                    for (row in (rest.map { it } + listOf<Folder?>(null)).chunked(2)) Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                        for (f in row) Box(Modifier.weight(1f)) { if (f != null) FolderCard(ui, s, f, 130.dp, false) else DropCard(ui) }
                        if (row.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
            for (row in folders.drop(4).chunked(4)) Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                for (f in row) Box(Modifier.weight(1f)) { FolderCard(ui, s, f, 130.dp, false) }
                repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
            }
            val pics = calm(s, s.recent.filter { !it.sent && Node.isImage(it.path) }.take(5), 5)
            if (pics.isNotEmpty()) {
                H2("Ostatnio odebrane")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (r in pics) key(r.path) { Thumb(ui.host, r.path, 400, Modifier.weight(1f).height(104.dp).clip(R.m).clickable(onClickLabel = "Otwórz") { ui.show(r.path, pics.map { it.path }) }) }
                    repeat(5 - pics.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        } else {
            HeroCard(ui, s, folders[0], 232.dp)
            for (row in folders.drop(1).chunked(2)) Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                for (f in row) Box(Modifier.weight(1f)) { FolderCard(ui, s, f, 118.dp, false) }
                if (row.size == 1) Box(Modifier.weight(1f)) { DashCard(Ic.Plus, "Dodaj folder", 118.dp) { ui.go(Screen.New) } }
            }
        }
        val got = if (wide) emptyList() else calm(s, s.recent.filter { !it.sent }.take(12), 4)
        if (got.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            H2("Ostatnio odebrane")
            Row(Modifier.horizontalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp)) {
                for (r in got) key(r.path) {
                    val m = Modifier.size(92.dp).clip(R.m).clickable(onClickLabel = "Otwórz") { ui.show(r.path, got.map { it.path }) }
                    if (Node.isImage(r.path)) Thumb(ui.host, r.path, 260, m)
                    else Column(m.background(p.card).padding(10.dp), Arrangement.SpaceBetween) { Icon(Ic.Doc, 24.dp, p.computer); T(r.path.substringAfterLast('/'), 13.sp, true, lines = 2) }
                }
            }
        }
    }
}

/** Ostatnie pliki, które stoją w miejscu, dopóki trwa kopiowanie; inaczej każde zdjęcie byłoby widać tylko przez chwilę. */
@Composable
private fun calm(s: NodeState, now: List<Received>, enough: Int): List<Received> {
    var shown by remember { mutableStateOf(now) }
    val busy = s.status.values.any { it.progress != null }
    LaunchedEffect(now, busy) {
        if (busy) { if (shown.size < enough) shown = (shown + now.filter { n -> shown.none { it.path == n.path } }).take(enough) }
        else if (now != shown) { if (shown.isNotEmpty()) delay(2000); shown = now }
    }
    return shown
}

/** Nowe wersje: tego programu i aplikacji w telefonie. */
@Composable
private fun Updates(ui: Ui, s: NodeState) {
    ui.host.fresh?.let { v -> Banner(Ic.Get, if (ui.renewing) "Instaluję SyncPhone $v…" else "SyncPhone $v jest w Pobranych. Zainstaluj") {
        if (!ui.renewing) { ui.renewing = true; ui.run { try { ui.message = ui.host.renew() } finally { ui.renewing = false } } } } }
    val get = s.updating
    if (get != null) Column(Modifier.fillMaxWidth().clip(R.m).background(p.card).padding(16.dp), Arrangement.spacedBy(10.dp)) { T(if (get < 1f) "Pobieram nową wersję z laptopa" else "Instaluję nową wersję", bold = true); Bar(get) }
    else for ((id, v) in s.updates) { val x = s.config.peers.find { it.id == id }?.takeIf { id in s.online } ?: continue
        if (ui.host.phone) Banner(Ic.Get, "Nowa wersja ${v.name} czeka na ${x.name}. Zaktualizuj") { ui.run { ui.node.update(id) } }
        else Banner(Ic.Get, "${x.name} ma starszą wersję SyncPhone. Zaktualizuj") { ui.run { ui.node.offerUpdate(id); ui.message = "${x.name} pobiera wersję ${v.name}" } } }
}

private fun state(s: NodeState, x: Peer) = (when { s.config.paused && x.id in s.online -> "Synchronizacja wstrzymana"; x.id in s.online -> "W domowej sieci"; else -> "Poza zasięgiem, ostatnio ${ago(x.lastSeen)}" }) +
    (s.battery[x.id]?.takeIf { x.id in s.online }?.let { ", bateria $it%" } ?: "")

/** Połączone urządzenia w nagłówku na komputerze. */
@Composable
internal fun DeviceChips(ui: Ui, s: NodeState, mine: List<Peer>) {
    for (x in mine.sortedByDescending { it.id in s.online }.take(2)) {
        val on = x.id in s.online
        Row(Modifier.clip(R.m).clickable(onClickLabel = "Urządzenia") { ui.tab(Screen.Devices) }.padding(8.dp, 5.dp), Arrangement.spacedBy(9.dp), Alignment.CenterVertically) {
            Icon(kindIcon(x.kind), 24.dp, if (on) kindColor(x.kind) else p.mut)
            Column { T(x.name, 15.sp, true, lines = 1, modifier = Modifier.widthIn(max = 220.dp)); Mut(if (on) "W sieci" + (s.battery[x.id]?.let { ", bateria $it%" } ?: "") else "Poza zasięgiem", 14.sp, lines = 1) }
        }
    }
}

/** Urządzenie i to, co można z nim zrobić od ręki. */
@Composable
private fun DeviceCard(ui: Ui, s: NodeState, x: Peer, manage: Boolean = false) = Column(Modifier.fillMaxWidth().clip(R.l).background(p.card).padding(14.dp), Arrangement.spacedBy(13.dp)) {
    val on = x.id in s.online
    Row(horizontalArrangement = Arrangement.spacedBy(13.dp), verticalAlignment = Alignment.CenterVertically) {
        if (x.mine) Tile(kindIcon(x.kind), x.kind == Kind.PHONE, on) else Avatar(x.name, x.name.length % 2 == 0)
        Column(Modifier.weight(1f)) { T(x.name, 17.sp, true, lines = 1); Mut(state(s, x), 14.sp, lines = 2) }
        if (manage) {
            var menu by remember { mutableStateOf(false) }
            Box { IconBtn(Ic.More, "Opcje: ${x.name}", { menu = true }, size = 44.dp)
                Popup(menu, { menu = false }, listOf("Odłącz" to { ui.confirm = Ui.Confirm("Odłączyć ${x.name}?", "Urządzenia przestaną się pamiętać i synchronizować. Pliki zostaną po obu stronach.", "Odłącz") { ui.run { ui.node.disconnect(x.id) } } })) }
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Pill("Wyślij pliki", { ui.host.pickFiles { if (it.isNotEmpty()) { ui.outgoing.value = it; ui.sendTo = x.id; ui.tab(Screen.Send) } } }, Modifier.weight(1f), Ic.Send, enabled = on)
        if (x.mine && x.kind == Kind.PHONE) Pill("Zadzwoń", { ui.run { ui.node.ring(x.id); ui.message = "${x.name} dzwoni przez pół minuty" } }, Modifier.weight(1f), Ic.Bell, Tone.Tint, enabled = on)
        else if (x.mine) Pill("Schowek", { val t = ui.host.clipboard(); ui.run { ui.node.sendClipboard(x.id, t); ui.message = "Schowek jest na ${x.name}" } }, Modifier.weight(1f), Ic.Clip, Tone.Tint, enabled = on)
    }
}

@Composable
fun DevicesScreen(ui: Ui, s: NodeState, wide: Boolean) = Page(ui, wide, "Urządzenia", back = false, actions = { Pill("Połącz nowe", { ui.go(Screen.Pair) }, icon = Ic.Plus) }) {
    val (mine, people) = s.config.peers.partition { it.mine }
    if (s.config.peers.isEmpty()) Mut("Nic jeszcze nie jest połączone.")
    for ((title, list) in listOf("Moje" to mine, "Osoby" to people)) if (list.isNotEmpty()) {
        if (people.isNotEmpty()) H2(title)
        for (row in list.chunked(2)) Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) { for (x in row) Box(Modifier.weight(1f)) { DeviceCard(ui, s, x, true) }; if (row.size == 1) Spacer(Modifier.weight(1f)) }
    }
}

/** Pierwszy folder: duże zdjęcie z nazwą na nim. */
@Composable
private fun HeroCard(ui: Ui, s: NodeState, f: Folder, height: Dp) {
    val st = s.status[f.id] ?: FolderStatus(); val l = look(s, f, ui.host.phone); val pr = st.progress
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.clip(R.l).clickable(onClickLabel = "Otwórz folder") { ui.go(Screen.OfFolder(f.id)) }) {
            Cover(ui.host, st.covers, height, 0.dp)
            Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .72f)))).padding(start = 16.dp, end = 16.dp, top = 52.dp, bottom = 14.dp)) {
                T(f.name, 23.sp, true, Color.White, lines = 1)
                T(if (pr != null) "${pr.filesDone} z ${files(pr.filesTotal)}" + (pr.secondsLeft?.let { ". ${left(it)}" } ?: "") else withWhom(s, f), 14.sp, color = Color.White.copy(alpha = .9f), lines = 1)
            }
            Box(Modifier.align(Alignment.TopStart).padding(12.dp)) { Tag(l.icon, l.text, l.phone) }
        }
        if (pr != null) Bar(pr.fraction)
    }
}

@Composable
private fun FolderCard(ui: Ui, s: NodeState, f: Folder, height: Dp, big: Boolean) {
    val st = s.status[f.id] ?: FolderStatus(); val l = look(s, f, ui.host.phone); val pr = st.progress
    Column(Modifier.clip(RoundedCornerShape(12.dp, 12.dp, 4.dp, 4.dp)).clickable(onClickLabel = "Otwórz folder") { ui.go(Screen.OfFolder(f.id)) }, Arrangement.spacedBy(9.dp)) {
        Cover(ui.host, st.covers, height, wide = big)
        Column { T(f.name, 16.sp, true, lines = 1); Mut(if (pr != null) "${pr.filesDone} z ${files(pr.filesTotal)}" else withWhom(s, f), 14.sp, lines = 1) }
        if (l.text != "Aktualne") Tag(l.icon, l.text, l.phone)
        if (pr != null) Bar(pr.fraction)
    }
}

@Composable
private fun DropCard(ui: Ui) = DashCard(Ic.Send, "Upuść i wyślij", 130.dp) { ui.host.pickFiles { if (it.isNotEmpty()) { ui.outgoing.value = it; ui.tab(Screen.Send) } } }

@Composable
private fun DashCard(icon: Ic, text: String, height: Dp, onClick: () -> Unit) {
    val c = p.mut.copy(alpha = .7f)
    Column(Modifier.fillMaxWidth().height(height).clip(R.l).clickable(role = Role.Button, onClick = onClick)
        .drawBehind { drawRoundRect(c, cornerRadius = CornerRadius(12.dp.toPx()), style = Stroke(1.6.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx())))) },
        Arrangement.spacedBy(10.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) { Icon(icon, 24.dp); T(text, 15.sp, true) }
}

@Composable
private fun SendingBar(ui: Ui, x: Progress) = Column(Modifier.fillMaxWidth().clip(R.l).background(p.phoneTint).padding(16.dp), Arrangement.spacedBy(10.dp)) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { T("Wysyłam na ${x.label}", bold = true); Mut("${x.filesDone} z ${files(x.filesTotal)}" + (x.secondsLeft?.let { ". ${left(it)}" } ?: ""), 14.sp) }
        Pill("Przerwij", { ui.node.cancelSending() }, tone = Tone.Card)
    }
    Bar(x.fraction)
}

// ---- łączenie ----

@Composable
fun PairScreen(ui: Ui, s: NodeState, wide: Boolean) {
    var busy by remember { mutableStateOf(false) }
    var code by remember { mutableStateOf("") }
    DisposableEffect(Unit) { ui.node.setVisible(true); onDispose { ui.node.setVisible(false) } }
    fun join(f: () -> Peer?) { if (!busy) { busy = true; ui.run { try { f() } finally { delay(600); busy = false } } } }
    val camera = ui.host.scanner
    // Aparat widzi ten sam kod wiele razy na sekundę; po nieudanej próbie dajemy chwilę przerwy.
    var tried by remember { mutableStateOf("" to 0L) }
    val list = @Composable {
        H2("Widoczne w tej sieci")
        if (s.nearby.isEmpty()) Mut("Otwórz ten ekran także na drugim urządzeniu, a pojawi się tutaj.")
        for (n in s.nearby) PeerRow(Peer(n.id, n.name, n.kind, true), "Oba ekrany pokażą ten sam kod") { Pill("Połącz", { join { ui.node.joinNearby(n) } }, tone = Tone.Tint, enabled = !busy) }
    }
    val paste = @Composable { Field("Masz skopiowany kod?", code, { code = it }, hint = "Wklej kod syncphone:…") { if (code.isNotBlank()) Pill("Połącz", { join { ui.node.joinByCode(code.trim()) } }, tone = Tone.Tint, enabled = !busy) } }
    val back = s.config.peers.isNotEmpty() || s.config.folders.isNotEmpty()
    // Kod jest jednorazowy i ważny 10 minut, więc odświeżamy go zawczasu.
    var invite by remember { mutableStateOf(ui.node.invite()) }
    LaunchedEffect(Unit) { while (true) { delay(8 * 60_000L); invite = ui.node.invite() } }
    val card = @Composable { m: Modifier ->
        Column(m.clip(R.xl).background(p.computerTint).padding(24.dp), Arrangement.spacedBy(16.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
            Qr(invite, if (wide) 290.dp else 250.dp); T("Jednorazowy kod tego urządzenia", 15.sp, true, p.computerInk)
        }
    }
    val title = if (ui.host.phone) "Połącz z komputerem" else "Połącz telefon"
    if (!wide) Page(ui, false, title, if (camera != null) "Otwórz SyncPhone na komputerze i zeskanuj kod." else "Zeskanuj ten kod w aplikacji na telefonie.", back) {
        var showMine by remember { mutableStateOf(camera == null) }
        if (camera != null && !showMine) Box(Modifier.fillMaxWidth().height(330.dp).clip(R.l).background(Color.Black), Alignment.Center) {
            camera(Modifier.fillMaxSize()) { t -> val now = System.currentTimeMillis(); if (!busy && (t != tried.first || now - tried.second > 6000)) { tried = t to now; join { ui.node.joinByCode(t) } } }
            if (busy) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .6f)), Alignment.Center) { T("Łączę…", 20.sp, true, Color.White) }
        } else card(Modifier.fillMaxWidth())
        // Dwa telefony: jeden skanuje, drugi pokazuje swój kod.
        if (camera != null) Pill(if (showMine) "Zeskanuj kod aparatem" else "Pokaż kod tego telefonu", { showMine = !showMine }, Modifier.fillMaxWidth(), tone = Tone.Card)
        list(); paste()
        Mut("Urządzenia muszą być w tej samej sieci domowej. Raz połączone pamiętają się, aż je odłączysz.", 14.sp)
    } else Row(Modifier.fillMaxSize().padding(32.dp), Arrangement.spacedBy(44.dp), Alignment.CenterVertically) {
        card(Modifier.weight(1f).heightIn(min = 440.dp))
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), Arrangement.spacedBy(18.dp)) {
            H1(title, 40.sp)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { listOf("Zainstaluj SyncPhone na drugim urządzeniu.", "Otwórz tam łączenie i skieruj aparat na kod.", "Gotowe. Urządzenia pamiętają się, aż je odłączysz.").forEachIndexed { i, t -> T("${i + 1}.  $t", 17.sp) } }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { list() }
            paste()
            Mut("Urządzenia muszą być w tej samej sieci domowej.")
        }
    }
}

// ---- nowy folder ----

@Composable
fun NewScreen(ui: Ui, s: NodeState, wide: Boolean) {
    val phone = ui.host.phone
    val mine = s.config.peers.filter { it.mine }
    var target by remember { mutableStateOf(mine.firstOrNull { it.id in s.online }?.id ?: mine.firstOrNull()?.id) }
    val peer = mine.find { it.id == target }
    var here by remember { mutableStateOf<List<Suggestion>>(emptyList()) }
    var there by remember { mutableStateOf<List<Suggestion>>(emptyList()) }
    var pick by remember { mutableStateOf<Suggestion?>(null) }
    var path by remember { mutableStateOf("") }
    var mode by remember { mutableStateOf(Mode.BOTH) }
    var keep by remember { mutableStateOf(true) }
    var charging by remember { mutableStateOf(false) }
    val otherPhone = peer?.kind != Kind.COMPUTER
    if (phone) LaunchedEffect(Unit) { here = withContext(Dispatchers.IO) { ui.node.localSuggestions() }; if (path.isEmpty()) pick = here.firstOrNull() }
    LaunchedEffect(target, target in s.online) {
        there = emptyList(); if (phone || ui.newPath != null) return@LaunchedEffect
        pick = null
        val t = target; if (t != null && t in s.online) try { there = withContext(Dispatchers.IO) { ui.node.suggestionsFrom(t).first }; pick = there.firstOrNull() } catch (_: Exception) {}
    }
    fun localFor(x: Suggestion?) = if (x == null) "" else ui.host.pretty(File(ui.node.newFolderRoot(), x.name).path)
    if (!phone) LaunchedEffect(pick) { if (ui.newPath == null) path = localFor(pick) }
    LaunchedEffect(ui.newPath) { ui.newPath?.let { path = ui.host.pretty(it); pick = null; mode = Mode.BOTH } }
    DisposableEffect(Unit) { onDispose { ui.newPath = null } }
    val options = if (phone) here else there
    val chosen = path.isNotBlank() || phone && pick != null
    fun start() = ui.run {
        val local = if (phone && path.isEmpty()) pick!!.path else expand(ui, path)
        val name = pick?.name ?: File(local).name
        ui.node.addFolder(name, File(local), if (target == null) emptyMap() else mapOf(target!! to Share(mode, keep, remotePath = if (phone) null else pick?.path)), charging)
        ui.tab(Screen.Start)
    }
    val otherName = peer?.name ?: "drugie urządzenie"
    Page(ui, wide, if (wide) "Nowy wspólny folder" else "Co synchronizować?", foot = if (wide) null else ({ Pill("Zacznij synchronizację", ::start, Modifier.weight(1f), big = true, enabled = chosen) })) {
        Split(wide, a = {
            if (options.isNotEmpty() || !phone) H2(if (phone) "Folder w telefonie" else "Folder na: $otherName")
            for (row in options.take(6).chunked(3)) Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for (o in row) SuggestionCard(ui, o, pick == o && (!phone || path.isEmpty()), Modifier.weight(1f)) { pick = o; if (phone) path = "" }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
            if (!phone) {
                if (peer != null && target !in s.online) Mut("${peer.name} jest poza zasięgiem. Nowy folder dotrze tam, gdy urządzenie wróci do sieci.")
                Choice(Ic.Plus, p.computer, "Nowy folder", "Pojawi się tam w miejscu na nowe foldery", pick == null) { pick = null }
                Field("Miejsce na tym komputerze", path, { path = it }, hint = "Wybierz folder") { Pill("Wybierz", { ui.host.pickFolder { path = ui.host.pretty(it) } }, tone = Tone.Card) }
            } else {
                if (path.isNotEmpty()) Tag(Ic.Folder, ui.host.pretty(path), true)
                Pill("Wybierz inny folder", { ui.host.pickFolder { path = it; pick = null } }, Modifier.fillMaxWidth(), Ic.Folder, Tone.Card)
            }
        }, b = {
            if (mine.size > 1) { H2("Z którym urządzeniem?"); for (m in mine) Choice(kindIcon(m.kind), kindColor(m.kind), m.name, if (m.id in s.online) "W domowej sieci" else "Poza zasięgiem", m.id == target) { target = m.id } }
            if (peer == null) Mut("Nie masz jeszcze połączonego urządzenia. Folder możesz potem udostępnić osobie lub urządzeniu.") else {
                H2("Jak synchronizować?")
                val hereName = if (phone) "telefon" else "komputer"
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Choice(Ic.Sync, p.computer, "Automatycznie w obie strony", "Folder jest taki sam na obu urządzeniach", mode == Mode.BOTH) { mode = Mode.BOTH }
                    val send = @Composable { Choice(if (phone) Ic.Right else Ic.Left, if (phone) p.phone else p.computer, "Stąd na ${peer.name}", "${peer.name} tylko odbiera", mode == Mode.SEND) { mode = Mode.SEND } }
                    val get = @Composable { Choice(if (otherPhone && !phone) Ic.Right else Ic.Left, if (otherPhone) p.phone else p.computer, "${peer.name} na ten $hereName", "Ten $hereName tylko odbiera", mode == Mode.RECEIVE) { mode = Mode.RECEIVE } }
                    if (phone) { send(); get() } else { get(); send() }
                }
                if (mode != Mode.BOTH) Tick("Zostaw u odbiorcy pliki usunięte u nadawcy", "Bez tego trafią u odbiorcy do kosza na 30 dni", keep) { keep = it }
                else Mut("Plik usunięty po jednej stronie trafia po drugiej do kosza na 30 dni.", 14.sp)
            }
            if (phone) Tick("Tylko podczas ładowania", "Oszczędza baterię", charging) { charging = it }
            if (wide) Pill("Zacznij synchronizację", ::start, Modifier.fillMaxWidth(), big = true, enabled = chosen)
        })
    }
}

private fun expand(ui: Ui, path: String) = path.trim().let { if (it == "~" || it.startsWith("~/")) System.getProperty("user.home") + it.drop(1) else if (File(it).isAbsolute) it else throw SyncException("Podaj pełną ścieżkę folderu") }

@Composable
private fun SuggestionCard(ui: Ui, x: Suggestion, on: Boolean, modifier: Modifier, pick: () -> Unit) = Column(modifier.clip(R.m).selectable(on, role = Role.RadioButton, onClick = pick), Arrangement.spacedBy(7.dp)) {
    val img = remember(x) { x.preview?.let { try { ui.host.decode(java.util.Base64.getDecoder().decode(it)) } catch (_: Exception) { null } } }
    val box = Modifier.fillMaxWidth().height(96.dp).clip(R.m).then(if (on) Modifier.border(3.dp, p.computer, R.m) else Modifier)
    if (img != null) Image(img, null, box, contentScale = ContentScale.Crop) else Papers(box)
    Column(Modifier.padding(start = 4.dp, bottom = 4.dp)) { T(x.name, 14.sp, true, lines = 1); Mut(files(x.files), 14.sp, lines = 1) }
}

// ---- folder ----

@Composable
fun FolderScreen(ui: Ui, s: NodeState, f: Folder, wide: Boolean) {
    val st = s.status[f.id] ?: FolderStatus()
    val l = look(s, f, ui.host.phone).let { if (it.text == "Aktualne" && automatic(s, f)) Look(Ic.Check, if (f.shares.count { x -> !x.value.ended } > 1) "Takie same na wszystkich urządzeniach" else "Takie same na obu urządzeniach", false) else it }
    var all by remember { mutableStateOf<List<Entry>>(emptyList()) }
    LaunchedEffect(f.id, st.files, st.bytes, st.covers) { all = withContext(Dispatchers.IO) { ui.node.files(f.id) } }
    fun show(path: String) = ui.show(path, all.map { File(f.path, it.p).path })
    val versions = s.config.conflicts.filter { it.folderId == f.id && File(f.path, it.copy).exists() && File(f.path, it.original).exists() }
    val add = { ui.host.pickFiles { if (it.isNotEmpty()) ui.run { ui.node.addFiles(f.id, it) } } }
    val people = f.shares.filterValues { !it.ended }.keys.mapNotNull { id -> s.config.peers.find { it.id == id } }
    val about = "${files(st.files)}, ${bytes(st.bytes)}"
    val chosen = ui.picked.filter { n -> all.any { it.p == n } }
    val sendChosen = { ui.outgoing.value = chosen.map { FileSource(File(f.path, it)) }; ui.tab(Screen.Send) }
    val trashChosen = { ui.picked = emptySet(); ui.run { chosen.forEach { ui.node.delete(f.id, it) }; ui.message = "W koszu: ${files(chosen.size)}" }; Unit }
    val alerts = @Composable {
        if (st.error != null) Banner(Ic.Sync, st.error!!) { ui.node.syncNow() }
        if (st.failed.isNotEmpty()) Mut("Nie udało się skopiować: ${st.failed.take(3).joinToString()}${if (st.failed.size > 3) " i innych" else ""}. Ta nazwa może być niedozwolona na drugim urządzeniu.", 14.sp)
        if (versions.isNotEmpty()) Banner(Ic.Image, plural(versions.size, "plik ma", "pliki mają", "plików ma") + " dwie wersje") { ui.go(Screen.Versions(f.id)) }
        st.progress?.let { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { Mut("${it.filesDone} z ${files(it.filesTotal)}" + (it.secondsLeft?.let { x -> ". ${left(x)}" } ?: ""), 14.sp); Bar(it.fraction) } }
    }
    if (wide) Column(Modifier.padding(32.dp, 26.dp), Arrangement.spacedBy(22.dp)) {
        if (chosen.isNotEmpty()) Row(Modifier.fillMaxWidth().heightIn(min = 62.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            IconBtn(Ic.Close, "Odznacz", { ui.picked = emptySet() }, p.card); H1("Zaznaczono: ${files(chosen.size)}", 26.sp, Modifier.weight(1f), 1)
            Pill("Do kosza", trashChosen, icon = Ic.Trash, tone = Tone.Card); Pill("Wyślij", sendChosen, icon = Ic.Send)
        } else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            IconBtn(Ic.Back, "Wróć", { ui.tab(Screen.Start) }, p.card)
            Column(Modifier.weight(1f)) { H1(f.name, 34.sp, lines = 1); Mut(about) }
            Tag(l.icon, l.text, l.phone); IconBtn(Ic.Folder, "Otwórz na dysku", { ui.open(f.path) }, p.card); IconBtn(Ic.Trash, "Kosz", { ui.go(Screen.Trash(f.id)) }, p.card)
            Pill("Dodaj pliki", add, icon = Ic.Plus)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(32.dp)) {
            LazyVerticalGrid(GridCells.Adaptive(140.dp), Modifier.weight(3f).fillMaxHeight(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                item(span = { GridItemSpan(maxLineSpan) }) { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { alerts(); Cover(ui.host, st.covers, 262.dp) } }
                items(all, { it.p }) { FileTile(ui, f, it, false, ::show) }
            }
            Column(Modifier.weight(2f).fillMaxHeight().verticalScroll(rememberScrollState()), Arrangement.spacedBy(18.dp)) { H2("Synchronizacja"); AutoPanel(ui, s, f, true); SharingPanel(ui, s, f) }
        }
    } else Column(Modifier.fillMaxSize()) {
        LazyVerticalGrid(GridCells.Fixed(3), Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column(Modifier.padding(bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    DisposableEffect(Unit) { ui.host.overPhoto(true); onDispose { ui.host.overPhoto(false) } }
                    Box { Cover(ui.host, st.covers, 300.dp, 0.dp, false)
                        Box(Modifier.fillMaxWidth().height(110.dp).background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = .5f), Color.Transparent))))
                        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(12.dp, 6.dp), Arrangement.SpaceBetween) {
                            val back = Color.Black.copy(alpha = .38f)
                            IconBtn(Ic.Back, "Wróć", { ui.back() }, back, Color.White, 44.dp); IconBtn(Ic.Trash, "Kosz", { ui.go(Screen.Trash(f.id)) }, back, Color.White, 44.dp) }
                        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .75f)))).padding(start = 18.dp, end = 18.dp, top = 60.dp, bottom = 14.dp)) {
                            CompositionLocalProvider(LocalContentColor provides Color.White) { H1(f.name, lines = 2); T(about, 15.sp) } }
                    }
                    Column(Modifier.padding(horizontal = 18.dp), Arrangement.spacedBy(14.dp)) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Tag(l.icon, l.text, l.phone); if (people.isNotEmpty()) Tag(if (people.any { !it.mine }) Ic.User else Ic.Devices, people.joinToString { it.name }, people.any { !it.mine || it.kind == Kind.PHONE }) }
                        alerts(); AutoPanel(ui, s, f, false)
                    }
                }
            }
            items(all, { it.p }) { FileTile(ui, f, it, true, ::show) }
        }
        if (chosen.isNotEmpty()) Row(Modifier.fillMaxWidth().background(p.card).navigationBarsPadding().padding(12.dp, 10.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            IconBtn(Ic.Close, "Odznacz", { ui.picked = emptySet() }); T(files(chosen.size), 16.sp, true, modifier = Modifier.weight(1f), lines = 1)
            IconBtn(Ic.Trash, "Do kosza", trashChosen, p.bg); Pill("Wyślij", sendChosen, icon = Ic.Send)
        } else Row(Modifier.fillMaxWidth().navigationBarsPadding().padding(18.dp, 12.dp), Arrangement.spacedBy(10.dp)) {
            Pill("Dodaj", add, icon = Ic.Plus, tone = Tone.Card, big = true); Pill("Udostępnij", { ui.go(Screen.Sharing(f.id)) }, Modifier.weight(1f), Ic.Share, big = true)
        }
    }
}

/** Czy zmiany z moich urządzeń same przechodzą w obie strony. */
private fun automatic(s: NodeState, f: Folder): Boolean = !f.manual && f.shares.filter { (id, x) -> !x.ended && s.config.peers.any { it.id == id && it.mine } }.values.let { l -> l.isNotEmpty() && l.all { it.mode == Mode.BOTH } }

/** Przełącznik automatu, ostatnie pliki i miejsca, w których leży folder. */
@Composable
private fun AutoPanel(ui: Ui, s: NodeState, f: Folder, wide: Boolean) {
    val mine = s.config.peers.filter { it.mine && f.shares[it.id]?.ended == false }
    if (mine.isNotEmpty()) {
        val on = automatic(s, f); val mode = f.shares[mine[0].id]!!.mode
        Row(Modifier.fillMaxWidth().clip(R.l).background(p.card).padding(14.dp, 4.dp), Arrangement.spacedBy(13.dp), Alignment.CenterVertically) { Tile(Ic.Sync, false, on)
            Tick("Automatyczna synchronizacja", if (on) "Zmiany od razu po obu stronach" else if (f.manual) "Teraz tylko na życzenie" else if ((mode == Mode.SEND) == ui.host.phone) "Teraz tylko z telefonu na laptop" else "Teraz tylko z laptopa na telefon", on) { v ->
                // Folder, który dotąd szedł w jedną stronę, zacznie też przyjmować usunięcia, więc lepiej to potwierdzić.
                if (v && mode != Mode.BOTH) ui.confirm = Ui.Confirm("Ten sam folder po obu stronach?", "Pliki z obu urządzeń się połączą. Od tej pory usunięcie pliku po jednej stronie przeniesie go po drugiej do kosza na 30 dni.", "Włącz") { ui.run { ui.node.setAutomatic(f.id, true) } }
                else ui.run { ui.node.setAutomatic(f.id, v) } } }
        if (on) Mut("Usunięte pliki znikają po obu stronach i czekają w koszu 30 dni.", 14.sp)
        else if (f.manual) Pill("Synchronizuj teraz", { ui.node.syncFolder(f.id); ui.message = if (mine.any { it.id in s.online }) "Sprawdzam folder" else "Zrobię to, gdy ${mine[0].name} wróci do sieci" }, Modifier.fillMaxWidth(), Ic.Sync, Tone.Tint)
    }
    val last = s.recent.filter { it.path.startsWith(f.path + "/") && File(it.path).exists() }.take(3)
    if (last.isNotEmpty()) {
        H2("Ostatnio przyszło")
        val now by produceState(System.currentTimeMillis(), last) { while (true) { value = System.currentTimeMillis(); delay(20_000) } }
        for (r in last) {
            val phone = if (r.sent) ui.host.phone else (r.kind ?: if (ui.host.phone) Kind.COMPUTER else Kind.PHONE) == Kind.PHONE
            Row(Modifier.fillMaxWidth().clip(R.s).clickable(onClickLabel = "Otwórz") { ui.show(r.path, last.map { it.path }) }, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Icon(if (phone) Ic.Phone else Ic.Laptop, 22.dp, if (phone) p.phone else p.computer)
                Column(Modifier.weight(1f)) { T(r.path.substringAfterLast('/'), bold = true, lines = 1); Mut("Z ${if (phone) "telefonu" else "laptopa"}, ${since(r.at, now)}", 14.sp) }
            }
        }
    }
    if (wide && mine.isNotEmpty()) {
        H2("Gdzie jest ten folder")
        for (x in mine) Place(kindIcon(x.kind), x.kind == Kind.PHONE, x.name, f.shares[x.id]!!.place?.let(::shortPath) ?: "Pojawi się po pierwszym połączeniu")
        Place(Ic.Laptop, false, "Ten laptop", ui.host.pretty(f.path))
    }
}

@Composable
private fun Place(i: Ic, phone: Boolean, name: String, path: String) = Row(Modifier.fillMaxWidth().clip(R.l).background(p.card).padding(14.dp), Arrangement.spacedBy(13.dp), Alignment.CenterVertically) { Tile(i, phone); Column(Modifier.weight(1f)) { T(name, bold = true, lines = 1); Mut(path, 14.sp, lines = 2) } }

/** Ścieżka z drugiego urządzenia bez części, która nic nie mówi. */
private fun shortPath(x: String) = x.removePrefix("/storage/emulated/0/").replace(Regex("^/home/[^/]+/"), "~/")

private fun since(t: Long, now: Long): String { val m = (now - t) / 60_000; return if (m < 1) "przed chwilą" else if (m < 60) plural(m.toInt(), "minutę", "minuty", "minut") + " temu" else ago(t) }

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FileTile(ui: Ui, f: Folder, e: Entry, phone: Boolean, show: (String) -> Unit) {
    val full = File(f.path, e.p).path; val name = e.p.substringAfterLast('/')
    var menu by remember { mutableStateOf(false) }
    val on = e.p in ui.picked; val image = Node.isImage(name)
    fun toggle() { ui.picked = if (on) ui.picked - e.p else ui.picked + e.p }
    Box(Modifier.aspectRatio(1f).clip(if (phone) RectangleShape else R.s).background(p.card)
        .combinedClickable(onLongClickLabel = "Zaznacz", onLongClick = { toggle() }, onClickLabel = if (ui.picked.isEmpty()) "Otwórz $name" else "Zaznacz $name") { if (ui.picked.isEmpty()) show(full) else toggle() }) {
        if (image) Thumb(ui.host, full, 320, Modifier.fillMaxSize())
        else Column(Modifier.fillMaxSize().padding(12.dp), Arrangement.SpaceBetween) { Icon(Ic.Doc, 28.dp, p.computer); T(name, 14.sp, true, lines = 2) }
        if (on) Box(Modifier.fillMaxSize().background(p.computer.copy(alpha = .35f)).border(3.dp, p.computer))
        if (ui.picked.isNotEmpty()) Box(Modifier.align(Alignment.TopEnd).padding(8.dp).size(24.dp).clip(R.xs).background(if (on) p.computer else Color.Black.copy(alpha = .35f)).border(1.5.dp, Color.White, R.xs), Alignment.Center) { if (on) Icon(Ic.Check, 18.dp, if (p.dark) p.bg else Color.White) }
        else Box(Modifier.align(Alignment.TopEnd)) {
            Box(Modifier.size(40.dp).clickable(role = Role.Button, onClickLabel = "Opcje pliku $name") { menu = true }, Alignment.Center) {
                // Cień pod kropkami, żeby było je widać na każdym zdjęciu.
                if (image) Box(Modifier.offset(1.dp, 1.dp)) { Icon(Ic.More, 20.dp, Color.Black.copy(alpha = .55f)) }
                Icon(Ic.More, 20.dp, if (image) Color.White else p.mut, "Opcje pliku") }
            val out = ui.host.shareOut
            Popup(menu, { menu = false }, listOfNotNull("Otwórz" to { show(full) }, "Zaznacz" to { toggle() }, "Wyślij…" to { ui.sendPath(full) },
                out?.let { o -> "Udostępnij w innej aplikacji" to { o(full) } }, "Przenieś do kosza" to { ui.run { ui.node.delete(f.id, e.p) }; Unit }))
        }
    }
}

// ---- udostępnianie ----

@Composable
fun SharingScreen(ui: Ui, s: NodeState, f: Folder, wide: Boolean) = Page(ui, wide, "Udostępnij", "${f.name}, ${files(s.status[f.id]?.files ?: 0)}", foot = { Pill("Gotowe", { ui.back() }, Modifier.weight(1f), big = true) }) { SharingPanel(ui, s, f) }

@Composable
private fun SharingPanel(ui: Ui, s: NodeState, f: Folder) {
    val (mine, people) = s.config.peers.partition { it.mine }
    fun off(x: Peer) { ui.confirm = Ui.Confirm("Zakończyć udostępnianie?", "${x.name} zachowa pliki, które już ma, ale nie dostanie nowych.", "Zakończ") { ui.run { ui.node.unshare(f.id, x.id) } } }
    fun seen(x: Peer, sh: Share?) = when {
        sh == null -> if (x.id in s.online) "W domowej sieci" else "Widziano ${ago(x.lastSeen)}"
        sh.ended -> "Udostępnianie zakończone"
        !sh.accepted -> "Czeka na przyjęcie"
        x.id in s.online -> "Połączono"
        else -> "Ostatnio ${ago(x.lastSeen)}"
    }
    if (people.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        H2("Osoby")
        for (x in people) {
            val sh = f.shares[x.id]; val on = sh != null && !sh.ended
            PeerRow(x, if (on && sh!!.fromPeer) "Udostępnia Ci ten folder" else seen(x, sh)) {
                if (on && sh!!.fromPeer) Menu(if (sh.mode == Mode.BOTH) "Dodajesz" else "Oglądasz", listOf("Zakończ" to { off(x) }), "Twój dostęp")
                else Menu(if (!on) "Bez dostępu" else if (sh!!.mode == Mode.BOTH) "Dodaje" else "Ogląda", listOf(
                    "Dodaje i zmienia" to { ui.run { ui.node.share(f.id, x.id, Mode.BOTH) }; Unit }, "Tylko ogląda" to { ui.run { ui.node.share(f.id, x.id, Mode.SEND) }; Unit },
                    "Bez dostępu" to { if (on) off(x) }), "Dostęp: ${x.name}")
            }
        }
    }
    var invite by remember(f.id) { mutableStateOf(ui.node.invite(f.id)) }
    LaunchedEffect(f.id, people.size) { invite = ui.node.invite(f.id); while (true) { delay(8 * 60_000L); invite = ui.node.invite(f.id) } }
    Row(Modifier.fillMaxWidth().clip(R.l).background(p.computerTint).padding(18.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
        Qr(invite, 132.dp)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            T("Zaproś osobę kodem", 17.sp, true, p.computerInk); T("Ta osoba skanuje go w aplikacji, będąc w Twojej sieci.", 14.sp, color = p.computerInk)
            T("Kopiuj kod", 14.sp, true, p.computerInk, Modifier.clip(R.s).clickable(role = Role.Button) { ui.host.copy(invite); ui.message = "Kod skopiowany. Działa raz, przez 10 minut." }.padding(vertical = 8.dp))
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        H2("Twoje urządzenia")
        if (mine.isEmpty()) Mut("Nie masz jeszcze połączonych urządzeń.")
        for (x in mine) {
            val sh = f.shares[x.id]; val on = sh != null && !sh.ended
            PeerRow(x, seen(x, sh)) {
                Menu(if (!on) "Wyłączone" else when (sh!!.mode) { Mode.BOTH -> "W obie strony"; Mode.SEND -> "Tylko odbiera"; Mode.RECEIVE -> "Tylko wysyła" }, listOf(
                    "W obie strony" to { ui.run { ui.node.share(f.id, x.id, Mode.BOTH) }; Unit }, "${x.name} tylko odbiera" to { ui.run { ui.node.share(f.id, x.id, Mode.SEND) }; Unit },
                    "${x.name} tylko wysyła" to { ui.run { ui.node.share(f.id, x.id, Mode.RECEIVE) }; Unit }, "Wyłączone" to { if (on) off(x) }), "Kierunek: ${x.name}")
            }
        }
    }
    Column {
        if (ui.host.phone) Tick("Tylko podczas ładowania", "Oszczędza baterię", f.onlyCharging, onChange = { ui.node.setFolderCharging(f.id, it) })
        Pill("Przestań synchronizować", { ui.confirm = Ui.Confirm("Przestać synchronizować ${f.name}?", "Pliki zostaną na każdym urządzeniu, ale zmiany nie będą już przechodzić.", "Przestań") { ui.run { ui.node.removeFolder(f.id) } } }, Modifier.fillMaxWidth(), tone = Tone.Card)
    }
}

@Composable
fun AcceptScreen(ui: Ui, s: NodeState, o: Offer, wide: Boolean) {
    var target by remember { mutableStateOf(ui.node.suggestedPlace(o).path) }
    val who = s.config.peers.find { it.id == o.from }?.name ?: "Ktoś"
    Page(ui, wide, "$who udostępnia Ci folder ${o.name}", "${files(o.files)}, ${bytes(o.bytes)}. " + if (o.mode == Mode.BOTH) "Możesz oglądać i dodawać." else "Możesz oglądać.", foot = {
        Pill("Odrzuć", { ui.node.declineOffer(o.folderId) }, tone = Tone.Card, big = true)
        Pill("Przyjmij folder", { ui.run { ui.node.acceptOffer(o.folderId, File(target)); ui.stack = listOf(Screen.Start, Screen.OfFolder(o.folderId)) } }, Modifier.weight(1f), big = true)
    }) {
        Box(Modifier.fillMaxWidth().height(260.dp).clip(R.l)) { Papers(Modifier.fillMaxSize()) }
        Row(Modifier.fillMaxWidth().clip(R.l).background(p.card).padding(16.dp, 12.dp), Arrangement.spacedBy(13.dp), Alignment.CenterVertically) {
            Icon(Ic.Folder, 23.dp); Column(Modifier.weight(1f)) { T("Zapisz tutaj", bold = true); Mut(ui.host.pretty(target), 14.sp) }
            Pill("Zmień", { ui.host.pickFolder { target = File(it, Node.safeName(o.name)).path } }, tone = Tone.Tint)
        }
        val left = remember(target) { ui.host.freeSpace(File(target)) - o.bytes }
        Mut(if (left > 0) "Zostanie ${bytes(left)} wolnego miejsca." else "Na tym urządzeniu brakuje miejsca na cały folder.")
    }
}

// ---- wysyłanie ----

@Composable
fun SendScreen(ui: Ui, s: NodeState, wide: Boolean) {
    val items by ui.outgoing.collectAsState()
    val peers = s.config.peers.sortedByDescending { (if (it.id in s.online) 2 else 0) + if (it.mine) 1 else 0 }
    var to by remember { mutableStateOf(ui.sendTo) }
    DisposableEffect(Unit) { onDispose { ui.sendTo = null } }
    val target = peers.find { it.id == to } ?: peers.firstOrNull()
    val size = remember(items) { items.sumOf { it.size } }
    val add = { ui.host.pickFiles { new -> ui.outgoing.value = ui.outgoing.value + new } }
    var clip by remember { mutableStateOf("") }
    if (ui.host.previewsClipboard) LaunchedEffect(Unit) { while (true) { clip = ui.host.clipboard(); delay(1500) } }
    val foot: @Composable RowScope.() -> Unit = {
        Pill("Dodaj", add, icon = Ic.Plus, tone = Tone.Card, big = true)
        Pill(if (items.isEmpty()) "Wyślij" else "Wyślij ${files(items.size)}", { target?.let { ui.send(it, items) } }, Modifier.weight(1f), Ic.Send, big = true, enabled = items.isNotEmpty() && target != null && target.id in s.online && s.sending == null)
    }
    Page(ui, wide, if (items.isEmpty()) "Wyślij" else "${files(items.size)}, ${bytes(size)}", back = false, actions = { if (items.isNotEmpty()) Pill("Wyczyść", { ui.outgoing.value = emptyList() }, tone = Tone.Card) }, foot = foot) {
        s.sending?.let { SendingBar(ui, it) }
        Split(wide, a = {
            if (items.isEmpty()) {
                val c = p.mut
                Column(Modifier.fillMaxWidth().height(200.dp).clip(R.l).clickable(role = Role.Button) { add() }.drawBehind { drawRoundRect(c, cornerRadius = CornerRadius(12.dp.toPx()), style = Stroke(1.6.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx())))) },
                    Arrangement.spacedBy(10.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) { Icon(Ic.Send, 26.dp); T(if (ui.host.phone) "Wybierz pliki" else "Upuść pliki albo kliknij, by wybrać", bold = true) }
            }
            for (row in items.take(9).chunked(3)) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (x in row) {
                    val m = Modifier.weight(1f).height(96.dp).clip(R.m)
                    if (x is FileSource && Node.isImage(x.name)) Thumb(ui.host, x.file.path, 320, m)
                    else Column(m.background(p.card).padding(12.dp), Arrangement.SpaceBetween) { Icon(if (Node.isImage(x.name)) Ic.Image else Ic.Doc, 25.dp, p.computer); T(x.name.substringAfterLast('/'), 13.sp, true, lines = 2) }
                }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
            if (items.size > 9) Mut("i jeszcze ${files(items.size - 9)}")
        }, b = {
            H2("Dokąd?")
            if (peers.isEmpty()) { Mut("Najpierw połącz drugie urządzenie."); Row { Pill("Połącz urządzenie", { ui.go(Screen.Pair) }, icon = Ic.Plus) } }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for (x in peers) Choice(if (x.mine) kindIcon(x.kind) else Ic.User, if (x.mine) kindColor(x.kind) else p.phone, x.name,
                    if (x.id !in s.online) "Poza zasięgiem" else if (x.mine) "Do folderu Pobrane" else "Dostanie prośbę o przyjęcie", x.id == target?.id) { to = x.id }
            }
            if (target?.mine == true) Row(Modifier.fillMaxWidth().clip(R.l).background(p.card).padding(16.dp, 12.dp), Arrangement.spacedBy(13.dp), Alignment.CenterVertically) {
                Icon(Ic.Clip, 23.dp); Column(Modifier.weight(1f)) { T(if (ui.sharedText != null) "Tekst" else "Schowek", bold = true); Mut(ui.sharedText ?: if (!ui.host.previewsClipboard) "Ostatnio skopiowany tekst" else clip.trim().replace('\n', ' ').ifEmpty { "Pusty" }, 14.sp, lines = 1) }
                Pill("Wyślij", { val text = ui.sharedText ?: ui.host.clipboard(); ui.run { ui.node.sendClipboard(target.id, text); ui.sharedText = null; ui.message = "Schowek jest na ${target.name}" } }, tone = Tone.Tint, enabled = (clip.isNotEmpty() || !ui.host.previewsClipboard || ui.sharedText != null) && target.id in s.online)
            }
        })
    }
}

// ---- kosz i wersje ----

@Composable
fun TrashScreen(ui: Ui, s: NodeState, f: Folder, wide: Boolean) {
    var tick by remember { mutableStateOf(0) }
    var items by remember { mutableStateOf<List<TrashItem>?>(null) }
    LaunchedEffect(tick, s.status[f.id]?.files) { items = withContext(Dispatchers.IO) { ui.node.trash(f.id) } }
    fun left(t: TrashItem) = (TRASH_DAYS - (System.currentTimeMillis() - t.deletedAt) / 86_400_000).toInt().coerceAtLeast(0)
    val empty = { ui.confirm = Ui.Confirm("Opróżnić kosz?", "Tych plików nie da się potem odzyskać na tym urządzeniu.", "Opróżnij") { ui.run { ui.node.emptyTrash(f.id); tick++ } } }
    Page(ui, wide, if (wide) "Kosz folderu ${f.name}" else "Kosz", "Po 30 dniach pliki znikają na zawsze.", actions = { if (wide && !items.isNullOrEmpty()) Pill("Opróżnij kosz", empty, tone = Tone.Card) },
        foot = if (wide || items.isNullOrEmpty()) null else ({ Pill("Opróżnij kosz", empty, Modifier.weight(1f), tone = Tone.Card, big = true) })) {
        if (items?.isEmpty() == true) Mut("Kosz jest pusty.")
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for (row in (items ?: emptyList()).take(300).chunked(if (wide) 2 else 1)) Row(horizontalArrangement = Arrangement.spacedBy(32.dp)) {
                for (t in row) Row(Modifier.weight(1f), Arrangement.spacedBy(13.dp), Alignment.CenterVertically) {
                    val box = Modifier.size(58.dp).clip(R.m)
                    if (Node.isImage(t.path)) Thumb(ui.host, t.file.path, 160, box) else Box(box.background(p.computerTint), Alignment.Center) { Icon(Ic.Doc, 26.dp, p.computerInk) }
                    Column(Modifier.weight(1f)) { T(t.path.substringAfterLast('/'), bold = true, lines = 1); Mut("Usunięto ${ago(t.deletedAt)}, zostało ${plural(left(t), "dzień", "dni", "dni")}", 14.sp) }
                    Pill("Przywróć", { ui.run { ui.node.restore(f.id, t); tick++ } }, tone = Tone.Tint)
                }
                if (wide && row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
fun VersionsScreen(ui: Ui, s: NodeState, f: Folder, wide: Boolean) {
    val list = s.config.conflicts.filter { it.folderId == f.id && File(f.path, it.copy).exists() && File(f.path, it.original).exists() }
    val n = list.firstOrNull()
    if (n == null) { LaunchedEffect(Unit) { ui.back() }; return }
    var original by remember(n) { mutableStateOf(true) }
    Page(ui, wide, "Dwie wersje pliku", "Plik ${n.original.substringAfterLast('/')} zmieniono na obu urządzeniach. Obie wersje są bezpieczne." + if (list.size > 1) " Zostało: ${list.size}." else "", foot = {
        Pill("Obie", { ui.node.keepBoth(n) }, tone = Tone.Card, big = true)
        Pill("Zachowaj wybraną", { ui.run { ui.node.resolveConflict(n, original) } }, Modifier.weight(1f), big = true)
    }) {
        Row(Modifier.widthIn(max = 760.dp), Arrangement.spacedBy(14.dp)) {
            for (first in listOf(true, false)) {
                val file = File(f.path, if (first) n.original else n.copy)
                val on = original == first
                Column(Modifier.weight(1f).clip(R.l).selectable(on, role = Role.RadioButton) { original = first }, Arrangement.spacedBy(10.dp)) {
                    val box = Modifier.fillMaxWidth().height(if (wide) 280.dp else 190.dp).clip(R.l).then(if (on) Modifier.border(3.dp, p.computer, R.l) else Modifier)
                    if (Node.isImage(n.original)) Thumb(ui.host, file.path, 500, box) else Papers(box)
                    Column(Modifier.padding(start = 6.dp, bottom = 6.dp)) { T(if (first) "Nowsza wersja" else "Starsza wersja", bold = true); Mut("Zmieniona ${ago(file.lastModified())}, ${bytes(file.length())}", 14.sp) }
                }
            }
        }
        Row { Pill("Otwórz zaznaczoną", { ui.show(File(f.path, if (original) n.original else n.copy).path, listOf(n.original, n.copy).map { File(f.path, it).path }) }, tone = Tone.Tint) }
        Mut("Niewybrana wersja trafi do kosza na 30 dni.")
    }
}

// ---- ustawienia ----

@Composable
fun SettingsScreen(ui: Ui, s: NodeState, wide: Boolean) {
    val c = s.config; val phone = ui.host.phone
    var name by remember { mutableStateOf(c.name) }
    var root by remember { mutableStateOf(ui.host.pretty(ui.node.newFolderRoot().path)) }
    var auto by remember { mutableStateOf(ui.host.autostart) }
    val this_ = @Composable {
        Field("Nazwa tego ${if (phone) "telefonu" else "komputera"}", name, { name = it; if (it.isNotBlank()) ui.node.setName(it) })
        Field("Miejsce na nowe foldery", root, { root = it; try { ui.node.setNewFolderRoot(expand(ui, it)) } catch (_: SyncException) {} }) { Pill("Wybierz", { ui.host.pickFolder { root = ui.host.pretty(it); ui.node.setNewFolderRoot(it) } }, tone = Tone.Card) }
    }
    val sync = @Composable {
        H2("Synchronizacja")
        Group({ Tick("Synchronizuj", if (c.paused) "Teraz wstrzymane" else "Nowe pliki trafiają na miejsce same", !c.paused, Ic.Sync, 16.dp) { ui.node.setPaused(!it) } },
            if (phone) ({ Tick("Działaj w tle", "Także przy zamkniętej aplikacji", c.background, Ic.Phone, 16.dp) { ui.node.setBackground(it) } }) else null,
            if (phone) ({ Tick("Tylko podczas ładowania", "Dla wszystkich folderów", c.onlyCharging, Ic.Bolt, 16.dp) { ui.node.setOnlyCharging(it) } }) else null,
            auto?.let { v -> { Tick("Uruchamiaj po zalogowaniu", "Działa wtedy w tle, z ikoną przy zegarze", v, Ic.Laptop, 16.dp) { ui.host.autostart = it; auto = ui.host.autostart } } })
    }
    val news = @Composable {
        H2("Powiadomienia")
        val mirror = !phone && ui.host.canMirror
        Group({ Tick("O plikach i folderach", "Gdy coś przyjdzie albo ktoś coś udostępni", c.notifications, Ic.Folder, 16.dp) { ui.node.setNotifications(it) } },
            if (phone) ({ Tick("Z komputera", "Włącz je też w ustawieniach na komputerze", c.showMirrored, Ic.Laptop, 16.dp) { ui.node.setShowMirrored(it) } }) else ({ Tick("Z telefonu", "Włącz je też w telefonie, w pełnej wersji aplikacji", c.showMirrored, Ic.Phone, 16.dp) { ui.node.setShowMirrored(it) } }),
            if (phone && ui.host.whole) ({ Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { ui.go(Screen.Notes) }.heightIn(min = 60.dp).padding(16.dp, 8.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) { Icon(Ic.Msg, 23.dp, p.mut)
                Column(Modifier.weight(1f)) { T("Powiadomienia na laptopie", bold = true); Mut(if (c.notes && ui.host.canNotes()) "Włączone" else "Wyłączone", 14.sp) }; Icon(Ic.Go, 22.dp, p.mut) } }) else null,
            if (mirror) ({ Tick("Pokazuj powiadomienia komputera na telefonie", "Trafiają tylko na Twoje własne telefony", c.mirror, Ic.Phone, 16.dp) { ui.node.setMirror(it) } }) else null,
            if (mirror && c.mirror) ({ Tick("Tylko gdy nie używam komputera", "Po minucie bez ruchu albo przy zablokowanym ekranie", c.mirrorAway, Ic.User, 16.dp) { ui.node.setMirrorAway(it) } }) else null)
        if (phone && !ui.host.whole) Mut("Powiadomienia telefonu na laptopie i sterowanie telefonem z laptopa są w pełnej wersji aplikacji.", 14.sp)
        if (mirror && c.mirror) {
            H2("Z których programów")
            if (c.mirrorApps.isEmpty()) Mut("Programy pojawią się tutaj, gdy pokażą pierwsze powiadomienie.")
            else Group(*c.mirrorApps.map<String, @Composable () -> Unit> { a -> { Tick(a, "", a !in c.mirrorMuted, null, 16.dp) { ui.node.setMirrorMuted(a, !it) } } }.toTypedArray())
        }
    }
    val control = @Composable {
        val phones = c.peers.filter { it.mine && it.kind == Kind.PHONE }
        if (!phone && phones.isNotEmpty()) {
            H2("Sterowanie tym laptopem")
            Group(*phones.map<Peer, @Composable () -> Unit> { x -> { Tick(x.name, if (x.id in c.controllers) "Może ruszać myszą, pisać i zmieniać muzykę" else "Najpierw zapyta o zgodę", x.id in c.controllers, Ic.Pad, 16.dp) { ui.node.setController(x.id, it) } } }.toTypedArray())
        }
    }
    Page(ui, wide, "Ustawienia", back = false) {
        Split(wide, 40.dp, {
            if (phone) {
                H2("Urządzenia i osoby")
                if (c.peers.isEmpty()) Mut("Nic jeszcze nie jest połączone.")
                for (x in c.peers) DeviceCard(ui, s, x, true)
                Pill("Połącz nowe urządzenie", { ui.go(Screen.Pair) }, Modifier.fillMaxWidth(), Ic.Plus, Tone.Card)
            } else {
                H2("Wielkość tekstu i ikon")
                Segments(SIZES, SIZES.minBy { kotlin.math.abs(it.second - c.uiScale) }.second) { ui.node.setUiScale(it) }
                Mut("Dopasowuje się też do skali ekranu i wielkości tekstu w systemie. Skróty: Ctrl\u00a0+ i\u00a0Ctrl\u00a0−.", 14.sp)
                this_(); control()
            }
        }, {
            sync(); news(); if (phone) this_()
            Mut("Tryb jasny i ciemny przełącza się razem z ${if (phone) "telefonem" else "systemem"}.", 14.sp)
            Mut("SyncPhone ${ui.host.version}" + if (phone && ui.host.whole) ", pełna wersja" else "", 14.sp)
        })
    }
}

/** Telefon: co z jego powiadomień widać na laptopie. */
@Composable
fun NotesScreen(ui: Ui, s: NodeState, wide: Boolean) {
    val c = s.config; val pcs = c.peers.filter { it.mine && it.kind == Kind.COMPUTER }
    // Zgodę daje się w ustawieniach Androida, więc po powrocie sprawdzamy ją od nowa.
    val can by produceState(ui.host.canNotes()) { while (true) { delay(700); value = ui.host.canNotes() } }
    val on = c.notes && can
    Page(ui, wide, "Powiadomienia na laptopie") {
        Row(Modifier.fillMaxWidth().clip(R.l).background(p.card).padding(14.dp, 4.dp), Arrangement.spacedBy(13.dp), Alignment.CenterVertically) { Tile(Ic.Bell, true, on)
            Tick("Pokazuj na laptopie", (if (pcs.isEmpty()) "Najpierw połącz laptop" else pcs.joinToString { it.name }) + ", tylko w domowej sieci", on) { v -> ui.node.setNotes(v); if (v && !can) ui.host.askNotes() } }
        if (c.notes && !can) Banner(Ic.Bell, "Android czeka na zgodę na dostęp do powiadomień") { ui.host.askNotes() }
        H2("Z których aplikacji")
        Group(*c.noteApps.entries.sortedWith(compareBy({ it.value.kind }, { it.value.name.lowercase() })).map<Map.Entry<String, NoteApp>, @Composable () -> Unit> { (id, a) -> {
            Tick(a.name, when (a.kind) { NoteKind.MESSAGE -> "Odpowiesz z laptopa"; NoteKind.MAIL -> "Tylko podgląd"; NoteKind.CALL -> "Kto dzwoni" }, a.on, when (a.kind) { NoteKind.MESSAGE -> Ic.Msg; NoteKind.MAIL -> Ic.Mail; NoteKind.CALL -> Ic.Call }, 16.dp) { ui.node.setNoteApp(id, a.copy(on = it)) } } }.toTypedArray(),
            { Tick("Pozostałe aplikacje", if (c.noteOthers) "Także gry, sklepy i system" else "Teraz wyłączone", c.noteOthers, Ic.Bell, 16.dp) { ui.node.setNoteOthers(it) } })
        Row(Modifier.fillMaxWidth().clip(R.l).background(p.card).padding(14.dp, 4.dp), Arrangement.spacedBy(13.dp), Alignment.CenterVertically) { Tile(Ic.Lock, true, c.hideCodes)
            Tick("Ukryj kody jednorazowe", "Hasła z banku zostają w telefonie", c.hideCodes) { ui.node.setHideCodes(it) } }
        if (!can) Mut("Android zapyta raz o dostęp do powiadomień.", 14.sp)
    }
}
