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
private fun whenName(w: When) = when (w) { When.HEADPHONES -> tr("Słuchawki", "Headphones"); When.HOME -> tr("Powrót do domu", "Coming home"); When.CALL -> tr("Ktoś dzwoni", "Someone calls"); When.CHARGER -> tr("Ładowarka", "Charger"); When.BATTERY -> tr("Słaba bateria", "Low battery"); When.TIME -> tr("O godzinie", "At a set time"); When.FILE -> tr("Nowy plik", "New file"); When.AWAY -> tr("Odejście", "Walking away") }
private fun thenIcon(t: Then) = when (t) { Then.SOUND -> Ic.Volume; Then.FOLDER -> Ic.Folder; Then.QUIET -> Ic.Pause; Then.FOCUS -> Ic.Moon; Then.TELL -> Ic.Bell; Then.LOCK -> Ic.Lock }
private fun thenName(t: Then) = when (t) { Then.SOUND -> tr("Przenieś dźwięk", "Move the sound"); Then.FOLDER -> tr("Wyślij folder", "Send a folder"); Then.QUIET -> tr("Wycisz muzykę", "Pause music"); Then.FOCUS -> tr("Włącz skupienie", "Turn on focus"); Then.TELL -> tr("Daj znać", "Let me know"); Then.LOCK -> tr("Zablokuj laptop", "Lock the laptop") }
private fun ruleName(r: Rule) = when (r.gdy) { When.HEADPHONES -> tr("Słuchawki w telefonie", "Headphones on the phone"); When.CHARGER -> tr("Telefon się ładuje", "Phone is charging"); When.BATTERY -> tr("Słaba bateria telefonu", "Phone battery is low"); When.TIME -> tr("O ${Automat.clock(r.at)}", "At ${Automat.clock(r.at)}"); When.FILE -> tr("Nowy plik z telefonu", "New file from the phone"); When.AWAY -> tr("Odejście od laptopa", "Walking away from the laptop"); else -> whenName(r.gdy) }
private fun String.up() = replaceFirstChar { it.uppercase() }

/** Zgody sprawdzamy na nowo, bo daje się je w ustawieniach Androida. */
@Composable
private fun missing(ui: Ui, r: Rules): List<Need> = key(r) { produceState(ui.host.missing(r)) { while (true) { delay(700); value = ui.host.missing(r) } }.value }

@Composable
fun RulesScreen(ui: Ui, s: NodeState, wide: Boolean) {
    val r = s.config.rules; val a = ui.node.automat; val phone = ui.host.phone
    val mine = s.config.peers.filter { it.mine }
    val add = { ui.go(Screen.RuleEdit(null)) }
    Page(ui, wide, tr("Reguły", "Rules"), back = false, actions = { if (wide) { DeviceChips(ui, s, mine.filter { it.kind == Kind.PHONE }); Pill(tr("Nowa reguła", "New rule"), add, icon = Ic.Plus) } }) {
        if (mine.isEmpty()) Mut(tr("Reguły zaczną działać, gdy połączysz telefon z laptopem.", "Rules will start working once you connect your phone to your laptop."))
        for (n in missing(ui, r)) Banner(Ic.Lock, n.text) { ui.host.ask(n) }
        Split(wide, 32.dp, {
            H2(tr("Gotowe", "Ready-made"))
            fun set(need: Need?, on: Boolean, f: (Rules) -> Rules) { a.set(f); if (on && need != null && need in ui.host.missing(a.rules)) ui.host.ask(need) }
            Group({ RuleRow(Ic.Call, tr("Ktoś dzwoni", "Someone calls"), tr("Muzyka na laptopie cichnie", "Music on the laptop gets quieter"), r.call, null) { v -> set(Need.CALLS, v) { it.copy(call = v) } } },
                { RuleRow(Ic.Moon, tr("Wspólne skupienie", "Shared focus"), tr("„Nie przeszkadzać” na obu naraz", "“Do Not Disturb” on both at once"), r.focus, null) { v -> set(Need.FOCUS, v) { it.copy(focus = v) } } },
                { RuleRow(Ic.Sort, tr("Porządek w plikach", "Tidy files"), tr("Zrzuty i dokumenty do folderów", "Screenshots and documents go to folders"), r.tidy, if (phone) null else ({ ui.go(Screen.Tidying) })) { v -> a.set { it.copy(tidy = v) } } },
                { RuleRow(Ic.House, tr("Powrót do domu", "Coming home"), tr("Nowe zdjęcia idą na laptop", "New photos go to the laptop"), r.home, null) { v -> a.set { it.copy(home = v) } } },
                { RuleRow(Ic.Battery, tr("Słaba bateria telefonu", "Phone battery is low"), tr("Przy ${Automat.LOW}% laptop da znać", "The laptop tells you at ${Automat.LOW}%"), r.battery, null) { v -> a.set { it.copy(battery = v) } } },
                { RuleRow(Ic.Lock, tr("Blokada po odejściu", "Lock when you leave"), tr("Laptop blokuje się bez telefonu", "The laptop locks without the phone"), r.lock, { ui.go(Screen.Leaving) }) { v -> set(Need.BLUETOOTH, v) { it.copy(lock = v) }; if (v) ui.go(Screen.Leaving) } })
            Mut(tr("Reguły są wspólne dla Twoich urządzeń. Zmiana na jednym pojawi się na drugim.", "Your devices share these rules. A change on one appears on the other."), 14.sp)
        }, {
            H2(tr("Twoje", "Yours"))
            if (r.own.isEmpty()) Mut(tr("Złóż własną, na przykład: gdy podłączę słuchawki, puść w nich dźwięk laptopa.", "Build your own, for example: when I connect headphones, play the laptop's sound in them."))
            else Group(*r.own.map<Rule, @Composable () -> Unit> { x -> { RuleRow(whenIcon(x.gdy), ruleName(x), Automat.then(x, folderName(s, x)).up(), x.on, { ui.go(Screen.RuleEdit(x.id)) }) { a.put(x.copy(on = it)) } } }.toTypedArray())
            if (!wide) Pill(tr("Nowa reguła", "New rule"), add, Modifier.fillMaxWidth(), Ic.Plus, big = true)
            if (!phone && s.config.fired.isNotEmpty()) {
                Spacer(Modifier.height(8.dp)); H2(tr("Ostatnio zadziałały", "Recently triggered"))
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
    Page(ui, wide, if (old == null) tr("Nowa reguła", "New rule") else tr("Reguła", "Rule"), foot = {
        if (old != null) Pill(tr("Usuń", "Delete"), { ui.node.automat.drop(old.id); ui.back() }, icon = Ic.Trash, tone = Tone.Card, big = true)
        Pill(tr("Zapisz", "Save"), save, if (wide) Modifier.widthIn(min = 200.dp) else Modifier.weight(1f), big = true, enabled = ready)
    }) {
        Box(Modifier.fillMaxWidth().clip(R.l).background(p.computerTint).padding(18.dp).semantics { liveRegion = LiveRegionMode.Polite }) { T(Automat.text(r, folderName(s, r)), 21.sp, true, p.computerInk) }
        Split(wide, 32.dp, {
            H2(tr("Gdy", "When"))
            grid(When.entries) { w, m -> Chip(whenIcon(w), whenName(w), r.gdy == w, m) { r = r.copy(gdy = w) } }
            if (r.gdy == When.TIME) Clock(r.at) { r = r.copy(at = it) }
            if (r.gdy == When.AWAY) Mut(tr("Odległość ustawisz w regule „Blokada po odejściu”.", "Set the distance in the “Lock when you leave” rule."), 14.sp)
        }, {
            H2(tr("To", "Then"))
            grid(Then.entries) { t, m -> Chip(thenIcon(t), thenName(t), r.then == t, m) { r = r.copy(then = t, folder = if (t == Then.FOLDER) r.folder ?: folders.firstOrNull()?.id else null) } }
            if (r.then == Then.FOLDER) {
                H2(tr("Który folder", "Which folder"))
                if (folders.isEmpty()) Mut(tr("Nie masz jeszcze wspólnych folderów. Dodaj pierwszy na ekranie „Foldery”.", "You don't have any shared folders yet. Add the first one on the “Folders” screen."))
                else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { for (f in folders) Chip(Ic.Folder, f.name, r.folder == f.id, Modifier.fillMaxWidth()) { r = r.copy(folder = f.id) } }
            }
        })
    }
}

@Composable
private fun Clock(at: Int, set: (Int) -> Unit) = Row(Modifier.fillMaxWidth().clip(R.l).background(p.card).padding(10.dp), Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
    @Composable fun part(text: String, what: String, step: Int) {
        IconBtn(Ic.Minus, tr("$what wcześniej", "$what earlier"), { set((at - step + 1440) % 1440) }, p.bg)
        Text(text, Modifier.widthIn(min = 44.dp).semantics { contentDescription = "$what $text" }, fontSize = 24.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
        IconBtn(Ic.Plus, tr("$what później", "$what later"), { set((at + step) % 1440) }, p.bg)
    }
    part("${at / 60}", tr("Godzina", "Hour"), 60); T(":", 24.sp, true); part("%02d".format(at % 60), tr("Minuty", "Minutes"), 5)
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
        x == null -> if (phone) tr("Najpierw połącz laptop", "Connect a laptop first") else tr("Najpierw połącz telefon", "Connect a phone first")
        !r.near -> tr("Teraz wyłączone", "Off right now")
        Need.BLUETOOTH in need -> tr("Android czeka na zgodę", "Android needs permission")
        trouble != null -> trouble!!
        near == Near.NEAR -> if (phone) tr("Teraz jesteś blisko laptopa", "You're near the laptop now") else tr("${x.name} jest blisko", "${x.name} is nearby")
        near == Near.FAR -> if (phone) tr("Teraz jesteś daleko od laptopa", "You're far from the laptop now") else tr("${x.name} jest daleko", "${x.name} is far away")
        near == Near.NO_BLUETOOTH -> tr("Włącz Bluetooth w laptopie", "Turn on Bluetooth on the laptop")
        near == Near.SILENT -> if (phone) tr("Laptop nie słyszy telefonu", "The laptop can't hear the phone") else tr("Nie słychać telefonu", "Can't hear the phone")
        else -> tr("Laptop jest poza siecią", "The laptop is offline")
    }
    Page(ui, wide, tr("Blokada po odejściu", "Lock when you leave")) {
        if (Need.BLUETOOTH in need) Banner(Ic.Lock, Need.BLUETOOTH.text) { ui.host.ask(Need.BLUETOOTH) }
        Split(wide, 32.dp, {
            Row(Modifier.fillMaxWidth().clip(R.l).background(p.card).padding(14.dp, 6.dp), Arrangement.spacedBy(13.dp), Alignment.CenterVertically) { Tile(Ic.Lock, false, r.lock)
                Tick(tr("Blokuj laptop beze mnie", "Lock the laptop without me"), if (phone) x?.name ?: tr("Najpierw połącz laptop", "Connect a laptop first") else tr("Gdy nie ma przy nim telefonu", "When the phone isn't near it"), r.lock) { v -> a.set { it.copy(lock = v) }; if (v && Need.BLUETOOTH in ui.host.missing(a.rules)) ui.host.ask(Need.BLUETOOTH) } }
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
            H2(tr("Jak daleko?", "How far?"))
            T((if (s.config.lockLevel != null) tr("Miejsce blokady jest ustawione. ", "The locking spot is set. ") else "") + if (phone) tr("Weź telefon i odejdź tam, gdzie laptop ma się zablokować.", "Take your phone and walk to where the laptop should lock.") else tr("Weź telefon, odejdź tam, gdzie laptop ma się zablokować, i naciśnij w telefonie „Blokuj od tego miejsca”.", "Take your phone, walk to where the laptop should lock and tap “Lock from this spot” on the phone."), 15.sp)
            if (phone) Pill(if (marking.value) tr("Mierzę…", "Measuring…") else tr("Blokuj od tego miejsca", "Lock from this spot"), { if (x != null) { marking.value = true; ui.run { try { withContext(Dispatchers.IO) { a.mark(x.id) }; marked = true; ui.message = tr("Gotowe. Laptop blokuje się od tego miejsca.", "Done. The laptop now locks from this spot.") } finally { marking.value = false } } } },
                Modifier.fillMaxWidth(), Ic.Check, Tone.Tint, true, r.near && x != null && !marking.value && (near == Near.NEAR || near == Near.FAR))
            else Mut(tr("Bez tego laptop zablokuje się dopiero, gdy przestanie słyszeć telefon.", "Without this, the laptop locks only once it can't hear the phone at all."), 14.sp)
            H2(tr("Ostrzeż wcześniej", "Warn me before"))
            Segments(listOf(tr("10 sekund", "10 seconds") to 10, tr("30 sekund", "30 seconds") to 30, tr("Minutę", "1 minute") to 60), r.warn) { v -> a.set { it.copy(warn = v) } }
            for ((i, t) in listOf(Ic.Lock to tr("Powrót nie odblokuje laptopa. Zrobisz to hasłem, jak zwykle.", "Coming back won't unlock the laptop. You do that with your password, as usual."), Ic.Phone to tr("Odległość mierzy Bluetooth. Ściany skracają zasięg.", "Bluetooth measures the distance. Walls shorten the range.")))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { Icon(i, 22.dp, p.mut); Mut(t, 14.sp, Modifier.weight(1f)) }
        })
    }
}

/** Laptop: dokąd trafiają pliki przysłane z telefonu. */
@Composable
fun TidyScreen(ui: Ui, s: NodeState, wide: Boolean) {
    val a = ui.node.automat; val r = s.config.rules
    fun short(f: File) = ui.host.pretty(f.path).removePrefix("~/")
    Page(ui, wide, tr("Porządek w plikach", "Tidy files"), actions = { if (wide) DeviceChips(ui, s, s.config.peers.filter { it.mine && it.kind == Kind.PHONE }) }) {
        if (!r.tidy) Banner(Ic.Sort, tr("Porządek jest teraz wyłączony. Włącz", "Tidying is off right now. Turn on")) { a.set { it.copy(tidy = true) } }
        Split(wide, 32.dp, {
            H2(tr("Pliki przysłane z telefonu", "Files sent from the phone"))
            Group(*Tidy.entries.map<Tidy, @Composable () -> Unit> { t -> {
                val to = s.config.tidy[t] ?: a.tidyTo(t); val base = a.tidyPlace(t)
                val (i, n, about) = when (t) { Tidy.SHOTS -> Triple(Ic.Phone, tr("Zrzuty ekranu", "Screenshots"), tr("PNG z telefonu", "PNG from the phone")); Tidy.PHOTOS -> Triple(Ic.Image, tr("Zdjęcia i filmy", "Photos and videos"), tr("Podzielone na miesiące", "Sorted by month")); Tidy.DOCS -> Triple(Ic.Doc, tr("Dokumenty", "Documents"), tr("PDF, Word, arkusze", "PDF, Word, spreadsheets")); Tidy.MUSIC -> Triple(Ic.Note, tr("Muzyka i nagrania", "Music and recordings"), "MP3, M4A, WAV") }
                Tick(n, about, to.on, i, 16.dp) { a.setTidy(t, to.copy(on = it)) }
                if (base != null) Row(Modifier.fillMaxWidth().padding(start = 53.dp, end = 16.dp, bottom = 12.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                    Icon(Ic.Right, 18.dp, p.mut); T(short(Tidying.dir(t, base, System.currentTimeMillis())), 15.sp, true, p.computerInk, Modifier.weight(1f), 2)
                    Box(Modifier.clip(R.m).background(p.bg)) { Pill(tr("Zmień", "Change"), { ui.host.pickFolder { a.setTidy(t, a.tidyTo(t).copy(path = it)) } }, tone = Tone.Clear) }
                }
            } }.toTypedArray())
            Mut(tr("Pozostałe pliki zostają w Pobranych. Wspólne foldery się nie zmieniają.", "Other files stay in Downloads. Shared folders don't change."), 14.sp)
        }, {
            H2(tr("Ostatnio przeniesione", "Recently moved"))
            if (s.config.moved.isEmpty()) Mut(tr("Nic jeszcze nie zostało przeniesione.", "Nothing has been moved yet."))
            for (m in s.config.moved.take(10)) Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                val f = File(m.to); Icon(when (Tidying.of(f.name)) { Tidy.SHOTS -> Ic.Phone; Tidy.PHOTOS -> Ic.Image; Tidy.MUSIC -> Ic.Note; else -> Ic.Doc }, 22.dp, p.computer)
                Column(Modifier.weight(1f)) { T(f.name, bold = true, lines = 1); Mut(short(f.parentFile), 14.sp, lines = 1) }
                Pill(tr("Cofnij", "Undo"), { ui.run { a.undo(m) } }, tone = Tone.Card)
            }
        })
    }
}
