package pl.syncphone.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.material3.Text
import androidx.compose.ui.text.font.FontWeight
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import pl.syncphone.core.*
import java.io.File

// Reguły „gdy… to…”, takie same na wszystkich moich urządzeniach.

internal fun whenIcon(w: When) = when (w) { When.HEADPHONES -> Ic.Head; When.HOME -> Ic.House; When.CALL -> Ic.Call; When.CHARGER -> Ic.Plug; When.BATTERY -> Ic.Battery; When.TIME -> Ic.Clock; When.FILE -> Ic.Doc; When.AWAY -> Ic.Lock }
private fun whenName(w: When) = when (w) { When.HEADPHONES -> "Słuchawki"; When.HOME -> "Powrót do domu"; When.CALL -> "Ktoś dzwoni"; When.CHARGER -> "Ładowarka"; When.BATTERY -> "Słaba bateria"; When.TIME -> "O godzinie"; When.FILE -> "Nowy plik"; When.AWAY -> "Odejście" }
private fun thenIcon(t: Then) = when (t) { Then.SOUND -> Ic.Volume; Then.FOLDER -> Ic.Folder; Then.QUIET -> Ic.Pause; Then.FOCUS -> Ic.Moon; Then.TELL -> Ic.Bell; Then.LOCK -> Ic.Lock }
private fun thenName(t: Then) = when (t) { Then.SOUND -> "Przenieś dźwięk"; Then.FOLDER -> "Wyślij folder"; Then.QUIET -> "Wycisz muzykę"; Then.FOCUS -> "Włącz skupienie"; Then.TELL -> "Daj znać"; Then.LOCK -> "Zablokuj laptop" }
private fun ruleName(r: Rule) = when (r.gdy) { When.HEADPHONES -> "Słuchawki w telefonie"; When.CHARGER -> "Telefon się ładuje"; When.BATTERY -> "Słaba bateria telefonu"; When.TIME -> "O ${Automat.clock(r.at)}"; When.FILE -> "Nowy plik z telefonu"; When.AWAY -> "Odejście od laptopa"; else -> whenName(r.gdy) }
private fun String.up() = replaceFirstChar { it.uppercase() }

/** Zgody sprawdzamy na nowo, bo daje się je w ustawieniach Androida. */
@Composable
private fun missing(ui: Ui, r: Rules): List<Need> = key(r) { produceState(ui.host.missing(r)) { while (true) { delay(700); value = ui.host.missing(r) } }.value }

@Composable
fun RulesScreen(ui: Ui, s: NodeState, wide: Boolean) {
    val r = s.config.rules; val a = ui.node.automat; val phone = ui.host.phone
    val mine = s.config.peers.filter { it.mine }
    val add = { ui.go(Screen.RuleEdit(null)) }
    Page(ui, wide, "Reguły", back = false, actions = { if (wide) { DeviceChips(ui, s, mine.filter { it.kind == Kind.PHONE }); Pill("Nowa reguła", add, icon = Ic.Plus) } }) {
        if (mine.isEmpty()) Mut("Reguły zaczną działać, gdy połączysz telefon z laptopem.")
        for (n in missing(ui, r)) Banner(Ic.Lock, n.text) { ui.host.ask(n) }
        Split(wide, 32.dp, {
            H2("Gotowe")
            fun set(need: Need?, on: Boolean, f: (Rules) -> Rules) { a.set(f); if (on && need != null && need in ui.host.missing(a.rules)) ui.host.ask(need) }
            Group({ RuleRow(Ic.Call, "Ktoś dzwoni", "Muzyka na laptopie cichnie", r.call, null) { v -> set(Need.CALLS, v) { it.copy(call = v) } } },
                { RuleRow(Ic.Moon, "Wspólne skupienie", "„Nie przeszkadzać” na obu naraz", r.focus, null) { v -> set(Need.FOCUS, v) { it.copy(focus = v) } } },
                { RuleRow(Ic.Sort, "Porządek w plikach", "Zrzuty i dokumenty do folderów", r.tidy, if (phone) null else ({ ui.go(Screen.Tidying) })) { v -> a.set { it.copy(tidy = v) } } },
                { RuleRow(Ic.House, "Powrót do domu", "Nowe zdjęcia idą na laptop", r.home, null) { v -> a.set { it.copy(home = v) } } },
                { RuleRow(Ic.Battery, "Słaba bateria telefonu", "Przy ${Automat.LOW}% laptop da znać", r.battery, null) { v -> a.set { it.copy(battery = v) } } },
                { RuleRow(Ic.Lock, "Blokada po odejściu", "Laptop blokuje się bez telefonu", r.lock, { ui.go(Screen.Leaving) }) { v -> set(Need.BLUETOOTH, v) { it.copy(lock = v) }; if (v) ui.go(Screen.Leaving) } })
            Mut("Reguły są wspólne dla Twoich urządzeń. Zmiana na jednym pojawi się na drugim.", 14.sp)
        }, {
            H2("Twoje")
            if (r.own.isEmpty()) Mut("Złóż własną, na przykład: gdy podłączę słuchawki, puść w nich dźwięk laptopa.")
            else Group(*r.own.map<Rule, @Composable () -> Unit> { x -> { RuleRow(whenIcon(x.gdy), ruleName(x), Automat.then(x, folderName(s, x)).up(), x.on, { ui.go(Screen.RuleEdit(x.id)) }) { a.put(x.copy(on = it)) } } }.toTypedArray())
            if (!wide) Pill("Nowa reguła", add, Modifier.fillMaxWidth(), Ic.Plus, big = true)
            if (!phone && s.config.fired.isNotEmpty()) {
                Spacer(Modifier.height(8.dp)); H2("Ostatnio zadziałały")
                for (f in s.config.fired.take(6)) Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (f.tidy) Ic.Sort else if (f.focus) Ic.Moon else f.gdy?.let(::whenIcon) ?: Ic.Rule, 22.dp, p.computer)
                    Column(Modifier.weight(1f)) { T(f.text, bold = true, lines = 2); Mut(ago(f.at).up(), 14.sp) }
                }
            }
        })
    }
}

/** Folder może istnieć tylko na drugim urządzeniu, więc brak nazwy jest w porządku. */
private fun folderName(s: NodeState, r: Rule) = s.config.folders.find { it.id == r.folder }?.name

/** Nowa reguła albo zmiana istniejącej. */
@Composable
fun RuleScreen(ui: Ui, s: NodeState, id: String?, wide: Boolean) {
    val old = remember(id) { ui.node.automat.rules.own.find { it.id == id } }
    var r by remember(id) { mutableStateOf(old ?: Rule(randomHex(6), gdy = When.HEADPHONES, then = Then.SOUND)) }
    val folders = s.config.folders.filter { it.shares.isNotEmpty() }
    val ready = r.then != Then.FOLDER || r.folder != null
    val save = {
        ui.node.automat.put(r); ui.back()
        ui.host.missing(ui.node.automat.rules).firstOrNull()?.let { ui.host.ask(it) }; Unit
    }
    @Composable fun <A> grid(l: List<A>, tile: @Composable (A, Modifier) -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (row in l.chunked(2)) Row(Modifier.height(IntrinsicSize.Min), Arrangement.spacedBy(8.dp)) { for (x in row) tile(x, Modifier.weight(1f).fillMaxHeight()); if (row.size == 1) Spacer(Modifier.weight(1f)) }
    }
    Page(ui, wide, if (old == null) "Nowa reguła" else "Reguła", foot = {
        if (old != null) Pill("Usuń", { ui.node.automat.drop(old.id); ui.back() }, icon = Ic.Trash, tone = Tone.Card, big = true)
        Pill("Zapisz", save, if (wide) Modifier.widthIn(min = 200.dp) else Modifier.weight(1f), big = true, enabled = ready)
    }) {
        Box(Modifier.fillMaxWidth().clip(R.l).background(p.computerTint).padding(18.dp).semantics { liveRegion = LiveRegionMode.Polite }) { T(Automat.text(r, folderName(s, r)), 21.sp, true, p.computerInk) }
        Split(wide, 32.dp, {
            H2("Gdy")
            grid(When.entries) { w, m -> Chip(whenIcon(w), whenName(w), r.gdy == w, m) { r = r.copy(gdy = w) } }
            if (r.gdy == When.TIME) Clock(r.at) { r = r.copy(at = it) }
            if (r.gdy == When.AWAY) Mut("Odległość ustawisz w regule „Blokada po odejściu”.", 14.sp)
        }, {
            H2("To")
            grid(Then.entries) { t, m -> Chip(thenIcon(t), thenName(t), r.then == t, m) { r = r.copy(then = t, folder = if (t == Then.FOLDER) r.folder ?: folders.firstOrNull()?.id else null) } }
            if (r.then == Then.FOLDER) {
                H2("Który folder")
                if (folders.isEmpty()) Mut("Nie masz jeszcze wspólnych folderów. Dodaj pierwszy na ekranie „Foldery”.")
                else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { for (f in folders) Chip(Ic.Folder, f.name, r.folder == f.id, Modifier.fillMaxWidth()) { r = r.copy(folder = f.id) } }
            }
        })
    }
}

@Composable
private fun Clock(at: Int, set: (Int) -> Unit) = Row(Modifier.fillMaxWidth().clip(R.l).background(p.card).padding(10.dp), Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
    @Composable fun part(text: String, what: String, step: Int) {
        IconBtn(Ic.Minus, "$what wcześniej", { set((at - step + 1440) % 1440) }, p.bg)
        Text(text, Modifier.widthIn(min = 44.dp).semantics { contentDescription = "$what $text" }, fontSize = 24.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        IconBtn(Ic.Plus, "$what później", { set((at + step) % 1440) }, p.bg)
    }
    part("${at / 60}", "Godzina", 60); T(":", 24.sp, true); part("%02d".format(at % 60), "Minuty", 5)
}

/** Blokowanie laptopa, gdy telefon się oddala. */
@Composable
fun LeavingScreen(ui: Ui, s: NodeState, wide: Boolean) {
    val r = s.config.rules; val a = ui.node.automat; val phone = ui.host.phone
    val others = s.config.peers.filter { it.mine && it.kind != (if (phone) Kind.PHONE else Kind.COMPUTER) }
    val x = others.find { it.id in s.online } ?: others.firstOrNull()
    val need = missing(ui, r)
    var trouble by remember { mutableStateOf<String?>(null) }
    var marked by remember { mutableStateOf(false) }
    val near by produceState(Near.OFF, x?.id, r.near, x?.id in s.online) {
        while (true) {
            if (!ui.host.watched) { delay(1000); continue }
            trouble = ui.host.beaconTrouble()
            value = if (x == null || !r.near) Near.OFF else withContext(Dispatchers.IO) { if (phone) a.near(x.id, !marked) else a.nearHere(x) }
            delay(2000)
        }
    }
    val marking = remember { mutableStateOf(false) }
    val state = when {
        x == null -> if (phone) "Najpierw połącz laptop" else "Najpierw połącz telefon"
        !r.near -> "Teraz wyłączone"
        Need.BLUETOOTH in need -> "Android czeka na zgodę"
        trouble != null -> trouble!!
        near == Near.NEAR -> if (phone) "Teraz jesteś blisko laptopa" else "${x.name} jest blisko"
        near == Near.FAR -> if (phone) "Teraz jesteś daleko od laptopa" else "${x.name} jest daleko"
        near == Near.NO_BLUETOOTH -> "Włącz Bluetooth w laptopie"
        near == Near.SILENT -> if (phone) "Laptop nie słyszy telefonu" else "Nie słychać telefonu"
        else -> "Laptop jest poza siecią"
    }
    Page(ui, wide, "Blokada po odejściu") {
        if (Need.BLUETOOTH in need) Banner(Ic.Lock, Need.BLUETOOTH.text) { ui.host.ask(Need.BLUETOOTH) }
        Split(wide, 32.dp, {
            Row(Modifier.fillMaxWidth().clip(R.l).background(p.card).padding(14.dp, 6.dp), Arrangement.spacedBy(13.dp), Alignment.CenterVertically) { Tile(Ic.Lock, false, r.lock)
                Tick("Blokuj laptop beze mnie", if (phone) x?.name ?: "Najpierw połącz laptop" else "Gdy nie ma przy nim telefonu", r.lock) { v -> a.set { it.copy(lock = v) }; if (v && Need.BLUETOOTH in ui.host.missing(a.rules)) ui.host.ask(Need.BLUETOOTH) } }
            Column(Modifier.fillMaxWidth().clip(R.l).background(p.computerTint).padding(16.dp, 24.dp), Arrangement.spacedBy(12.dp), Alignment.CenterHorizontally) {
                val c = p.computerInk; val far = near == Near.FAR
                Row(Modifier.widthIn(max = 320.dp).fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                    Icon(Ic.Laptop, 78.dp, c)
                    Canvas(Modifier.weight(1f).height(6.dp)) { val n = (size.width / 11.dp.toPx()).toInt(); for (k in 0..n) drawCircle(c, 1.8.dp.toPx(), Offset(size.width * k / n, size.height / 2), if (near == Near.NEAR) 1f else if (far) .5f else .25f) }
                    Icon(Ic.Phone, 58.dp, c)
                }
                Text(state, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = c, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
            }
        }, {
            H2("Jak daleko?")
            T((if (s.config.lockLevel != null) "Miejsce blokady jest ustawione. " else "") + if (phone) "Weź telefon i odejdź tam, gdzie laptop ma się zablokować." else "Weź telefon, odejdź tam, gdzie laptop ma się zablokować, i naciśnij w telefonie „Blokuj od tego miejsca”.", 15.sp)
            if (phone) Pill(if (marking.value) "Mierzę…" else "Blokuj od tego miejsca", { if (x != null) { marking.value = true; ui.run { try { withContext(Dispatchers.IO) { a.mark(x.id) }; marked = true; ui.message = "Gotowe. Laptop blokuje się od tego miejsca." } finally { marking.value = false } } } },
                Modifier.fillMaxWidth(), Ic.Check, Tone.Tint, true, r.near && x != null && !marking.value && (near == Near.NEAR || near == Near.FAR))
            else Mut("Bez tego laptop zablokuje się dopiero, gdy przestanie słyszeć telefon.", 14.sp)
            H2("Ostrzeż wcześniej")
            Segments(listOf("10 sekund" to 10, "30 sekund" to 30, "Minutę" to 60), r.warn) { v -> a.set { it.copy(warn = v) } }
            for ((i, t) in listOf(Ic.Lock to "Powrót nie odblokuje laptopa. Zrobisz to hasłem, jak zwykle.", Ic.Phone to "Odległość mierzy Bluetooth. Ściany skracają zasięg."))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { Icon(i, 22.dp, p.mut); Mut(t, 14.sp, Modifier.weight(1f)) }
        })
    }
}

/** Laptop: dokąd trafiają pliki przysłane z telefonu. */
@Composable
fun TidyScreen(ui: Ui, s: NodeState, wide: Boolean) {
    val a = ui.node.automat; val r = s.config.rules
    fun short(f: File) = ui.host.pretty(f.path).removePrefix("~/")
    Page(ui, wide, "Porządek w plikach", actions = { if (wide) DeviceChips(ui, s, s.config.peers.filter { it.mine && it.kind == Kind.PHONE }) }) {
        if (!r.tidy) Banner(Ic.Sort, "Porządek jest teraz wyłączony. Włącz") { a.set { it.copy(tidy = true) } }
        Split(wide, 32.dp, {
            H2("Pliki przysłane z telefonu")
            Group(*Tidy.entries.map<Tidy, @Composable () -> Unit> { t -> {
                val to = s.config.tidy[t] ?: a.tidyTo(t); val base = a.tidyPlace(t)
                val (i, n, about) = when (t) { Tidy.SHOTS -> Triple(Ic.Phone, "Zrzuty ekranu", "PNG z telefonu"); Tidy.PHOTOS -> Triple(Ic.Image, "Zdjęcia i filmy", "Podzielone na miesiące"); Tidy.DOCS -> Triple(Ic.Doc, "Dokumenty", "PDF, Word, arkusze"); Tidy.MUSIC -> Triple(Ic.Note, "Muzyka i nagrania", "MP3, M4A, WAV") }
                Tick(n, about, to.on, i, 16.dp) { a.setTidy(t, to.copy(on = it)) }
                if (base != null) Row(Modifier.fillMaxWidth().padding(start = 53.dp, end = 16.dp, bottom = 12.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                    Icon(Ic.Right, 18.dp, p.mut); T(short(Tidying.dir(t, base, System.currentTimeMillis())), 15.sp, true, p.computerInk, Modifier.weight(1f), 2)
                    Box(Modifier.clip(R.m).background(p.bg)) { Pill("Zmień", { ui.host.pickFolder { a.setTidy(t, a.tidyTo(t).copy(path = it)) } }, tone = Tone.Clear) }
                }
            } }.toTypedArray())
            Mut("Pozostałe pliki zostają w Pobranych. Wspólne foldery się nie zmieniają.", 14.sp)
        }, {
            H2("Ostatnio przeniesione")
            if (s.config.moved.isEmpty()) Mut("Nic jeszcze nie zostało przeniesione.")
            for (m in s.config.moved.take(10)) Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                val f = File(m.to); Icon(when (Tidying.of(f.name)) { Tidy.SHOTS -> Ic.Phone; Tidy.PHOTOS -> Ic.Image; Tidy.MUSIC -> Ic.Note; else -> Ic.Doc }, 22.dp, p.computer)
                Column(Modifier.weight(1f)) { T(f.name, bold = true, lines = 1); Mut(short(f.parentFile), 14.sp, lines = 1) }
                Pill("Cofnij", { ui.run { a.undo(m) } }, tone = Tone.Card)
            }
        })
    }
}
