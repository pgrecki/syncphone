package pl.syncphone.core

import kotlinx.serialization.Serializable
import java.io.File
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

// Reguły „gdy… to…”. Zdarzenia zgłasza urządzenie, na którym zaszły, a wykonuje je komputer.

@Serializable
enum class When { HEADPHONES, HOME, CALL, CHARGER, BATTERY, TIME, FILE, AWAY }

@Serializable
enum class Then { SOUND, FOLDER, QUIET, FOCUS, TELL, LOCK }

@Serializable
data class Rule(val id: String, val on: Boolean = true, val gdy: When, val then: Then, /** Minuta doby dla [When.TIME]. */ val at: Int = 8 * 60, /** Folder dla [Then.FOLDER]. */ val folder: String? = null)

/** Wspólny zestaw moich urządzeń; wygrywa ten z większym [rev]. */
@Serializable
data class Rules(
    val rev: Long = 0,
    val call: Boolean = false,
    val focus: Boolean = false,
    val tidy: Boolean = false,
    val home: Boolean = false,
    val battery: Boolean = false,
    val lock: Boolean = false,
    /** Rozmowy telefonu na laptopie: telefon podpowiada nazwy z kontaktów. */
    val talk: Boolean = false,
    /** Ile sekund przed blokadą ostrzec. */
    val warn: Int = 10,
    /** Tajemnica, po której laptop poznaje mój telefon przez Bluetooth. */
    val key: String? = null,
    val own: List<Rule> = emptyList(),
) {
    fun needs(w: When) = own.any { it.on && it.gdy == w }
    /** Czy laptop ma pilnować odległości telefonu. */
    val near get() = lock || needs(When.AWAY)
}

@Serializable
enum class Tidy { SHOTS, PHOTOS, DOCS, MUSIC }

/** [path] puste oznacza miejsce proponowane przez system. */
@Serializable
data class TidyTo(val on: Boolean = true, val path: String? = null)

@Serializable
data class Moved(val from: String, val to: String, val at: Long)

@Serializable
data class Fired(val gdy: When? = null, val tidy: Boolean = false, val focus: Boolean = false, val text: String, val at: Long)

enum class CallState { RINGING, ACTIVE, IDLE }
/** Połączenie na telefonie, widziane z komputera. */
data class PhoneCall(val state: CallState, val who: String?, val canText: Boolean, val canEnd: Boolean)

@Serializable
data class Person(val name: String, val number: String)
/** Tyle kontaktów naraz podaje telefon. */
internal const val PEOPLE = 20

/** Co laptop wie o odległości telefonu. */
enum class Near { NEAR, FAR, SILENT, NO_BLUETOOTH, OFF }

object Tidying {
    private val shot = Regex("(screenshot|screen[ _-]?shot|zrzut|scrnshot|screencap).*", RegexOption.IGNORE_CASE)
    private val photos = setOf("jpg", "jpeg", "png", "webp", "gif", "heic", "heif", "avif", "dng", "mp4", "mov", "mkv", "webm", "3gp")
    private val docs = setOf("pdf", "doc", "docx", "odt", "rtf", "xls", "xlsx", "ods", "csv", "ppt", "pptx", "odp", "txt", "epub")
    private val music = setOf("mp3", "m4a", "wav", "flac", "ogg", "opus", "aac", "amr")
    fun of(name: String): Tidy? {
        val e = name.substringAfterLast('.', "").lowercase()
        return when { e in photos -> if (shot.matches(name)) Tidy.SHOTS else Tidy.PHOTOS; e in docs -> Tidy.DOCS; e in music -> Tidy.MUSIC; else -> null }
    }
    /** Zdjęcia dzielimy na miesiące według daty zrobienia. */
    fun dir(t: Tidy, base: File, mtime: Long) = if (t == Tidy.PHOTOS) File(base, YearMonth.from(java.time.Instant.ofEpochMilli(mtime).atZone(ZoneId.systemDefault())).toString()) else base
}

/** Znak nadawany przez telefon: zmienia się co dziesięć minut, więc obcy nie nauczy się go na pamięć. */
object Beacon {
    const val UUID = "5a9d0f6e-3c41-4c8b-9a57-7e1d2b60c3f4"
    const val STEP = 10 * 60_000L
    fun token(key: String, id: String, step: Long): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key.toByteArray(), "HmacSHA256")) }.doFinal("$id|$step".toByteArray()).copyOf(8)
    fun now(now: Long = System.currentTimeMillis()) = now / STEP
    /** Śpiący telefon nadaje jeszcze przez chwilę stary znak. */
    fun matches(key: String, id: String, b: ByteArray, now: Long = System.currentTimeMillis()) = (-1..6).any { java.security.MessageDigest.isEqual(token(key, id, now(now) - it), b) }
}

/** Z siły sygnału wnioskuje, czy telefon odszedł. Blokuje tylko wtedy, gdy wcześniej był blisko. */
class Away(private val level: () -> Int?, private val warn: () -> Int) {
    sealed interface Step { data object None : Step; data class Warn(val left: Int, val all: Int) : Step; data object Lock : Step }
    private val heard = ArrayDeque<Pair<Long, Int>>()
    private var armed = false
    private var farSince = 0L

    @Synchronized fun heard(rssi: Int, now: Long) { heard.addLast(now to rssi); while (heard.size > 200) heard.removeFirst() }
    /** Mediana z ostatnich sekund: pojedynczy odczyt potrafi skoczyć o kilkanaście jednostek. */
    @Synchronized fun strength(now: Long): Int? {
        while (heard.isNotEmpty() && now - heard.first().first > SILENCE) heard.removeFirst()
        val l = heard.filter { now - it.first <= SPAN }.ifEmpty { heard }.map { it.second }.sorted()
        return if (l.isEmpty()) null else l[l.size / 2]
    }
    @Synchronized fun near(now: Long): Near { val s = strength(now) ?: return Near.SILENT; return if (s >= (level() ?: Int.MIN_VALUE)) Near.NEAR else Near.FAR }
    /** Zostaw ten laptop w spokoju, dopóki telefon nie wróci. */
    @Synchronized fun disarm() { armed = false; farSince = 0 }

    /** Telefon stoi właśnie na granicy, więc odliczanie może ruszyć od razu. */
    @Synchronized fun arm() { armed = true; farSince = 0 }

    @Synchronized fun step(now: Long): Step {
        val s = strength(now); val edge = level()
        if (s != null && (edge == null || s >= edge + (if (armed && farSince == 0L) 0 else BACK))) { armed = true; farSince = 0; return Step.None }
        // Sygnał na granicy: jeszcze blisko, ale za słabo, by uznać powrót.
        if (!armed) return Step.None
        if (farSince == 0L) farSince = now
        val left = warn() - ((now - farSince - SURE) / 1000).toInt()
        if (now - farSince < SURE) return Step.None
        if (left <= 0) { disarm(); return Step.Lock }
        return Step.Warn(minOf(left, warn()), warn())
    }
    companion object { const val SILENCE = 12_000L; const val SPAN = 5_000L; const val SURE = 4_000L; const val BACK = 4 }
}

/** Wykonuje reguły na tym urządzeniu. */
class Automat internal constructor(private val node: Node, private val env: Env) {
    private val c get() = node.config
    val rules get() = c.rules
    private val computer = env.kind == Kind.COMPUTER
    /** Ile trzeba być poza siecią, żeby powrót liczył się jako powrót do domu. */
    @Volatile var homeAfter = 10 * 60_000L

    // ---- wspólny zestaw ----
    fun set(f: (Rules) -> Rules) {
        node.edit { x -> val r = f(x.rules).let { if (it.near && it.key == null) it.copy(key = randomHex(16)) else it }
            if (r == x.rules) x else x.copy(rules = r.copy(rev = maxOf(System.currentTimeMillis(), x.rules.rev + 1)), photosSince = since(x, r)) }
        spread(null)
    }
    private fun since(x: Config, r: Rules) = if (r.home && !x.rules.home) System.currentTimeMillis() else x.photosSince
    fun put(r: Rule) = set { it.copy(own = if (it.own.any { o -> o.id == r.id }) it.own.map { o -> if (o.id == r.id) r else o } else it.own + r) }
    fun drop(id: String) = set { it.copy(own = it.own.filter { o -> o.id != id }) }

    internal fun adopt(r: Rules, from: String) {
        if (r.rev <= rules.rev || r.own.size > 200) return
        node.edit { x -> if (r.rev <= x.rules.rev) x else x.copy(rules = r, photosSince = since(x, r)) }
        spread(from)
    }
    private fun spread(except: String?) { for (p in c.peers) if (p.mine && p.id != except) node.post(p.id, Msg("rules", rules = rules), "rules") }

    // ---- zdarzenia ----
    /** Zaszło tutaj. */
    fun happened(w: When, on: Boolean = true) {
        if (!rules.needs(w) && !(w == When.BATTERY && rules.battery)) return
        val m = Msg("ev", name = w.name, mine = on, battery = env.battery())
        if (computer) { if (on) run(w, null) } else for (p in computers()) node.post(p.id, m, "ev:$w", if (w == When.BATTERY) 60 * 60_000L else 60_000L)
    }
    private fun computers() = c.peers.filter { it.mine && it.kind == Kind.COMPUTER }
    private fun phones() = c.peers.filter { it.mine && it.kind == Kind.PHONE }

    internal fun heard(p: Peer, m: Msg) {
        val w = When.entries.find { it.name == m.name } ?: return
        if (!computer) return
        if (w == When.HEADPHONES && !m.mine) { if (sounding.remove(p.id)) node.live.want(p.id, Feed.COMPUTER_SOUND, false); return }
        if (w == When.BATTERY && rules.battery) {
            env.notify(tr("${p.name}: bateria ${m.battery?.let { "$it%" } ?: "prawie pusta"}", "${p.name}: battery ${m.battery?.let { "at $it%" } ?: "almost empty"}"), tr("Podłącz telefon do ładowarki.", "Plug the phone into a charger."))
            log(Fired(w, text = tr("Bateria w ${p.name} spadła do ${m.battery ?: LOW}%", "${p.name}'s battery dropped to ${m.battery ?: LOW}%"), at = now()))
        }
        run(w, p)
    }
    /** Telefony, którym dźwięk włączyła reguła, więc reguła też go wyłączy. */
    private val sounding = ConcurrentHashMap.newKeySet<String>()

    private fun run(w: When, p: Peer?, only: Rule? = null) {
        for (r in rules.own) if (r.on && r.gdy == w && (only == null || r.id == only.id)) try { act(r, p) } catch (e: Exception) { env.log("reguła ${r.gdy}/${r.then}: $e") }
    }
    private fun act(r: Rule, p: Peer?) {
        val phone = p ?: phones().let { l -> l.find { it.id in node.flow.value.online } ?: l.firstOrNull() }
        when (r.then) {
            Then.SOUND -> { val x = phone ?: return; if (r.gdy == When.HEADPHONES) sounding += x.id; node.live.want(x.id, Feed.COMPUTER_SOUND, true) }
            Then.FOLDER -> node.syncFolder(r.folder ?: return)
            Then.QUIET -> env.quiet()
            Then.FOCUS -> focus(true)
            // Przy odejściu nikt nie patrzy już na laptop.
            Then.TELL -> if (r.gdy == When.AWAY) { for (x in phones()) node.post(x.id, Msg("note", name = "SyncPhone", title = tr("Laptop został bez Ciebie", "You left your laptop behind"), text = c.name), "away", 5 * 60_000L) }
                else env.notify(news(r, phone), tr("Reguła SyncPhone", "SyncPhone rule"))
            Then.LOCK -> env.lock()
        }
        log(Fired(r.gdy, text = text(r), at = now()))
    }
    private fun news(r: Rule, p: Peer?) = when (r.gdy) {
        When.HEADPHONES -> tr("Słuchawki są podłączone do telefonu", "Headphones are connected to the phone"); When.HOME -> tr("${p?.name ?: "Telefon"} jest znów w domu", "${p?.name ?: "The phone"} is home again"); When.CALL -> tr("Ktoś dzwoni na telefon", "Someone is calling your phone")
        When.CHARGER -> tr("${p?.name ?: "Telefon"} się ładuje", "${p?.name ?: "The phone"} is charging"); When.BATTERY -> tr("Bateria telefonu słabnie", "The phone's battery is getting low"); When.TIME -> tr("Jest ${clock(r.at)}", "It's ${clock(r.at)}"); When.FILE -> tr("Przyszły pliki z telefonu", "Files arrived from the phone"); When.AWAY -> tr("Laptop został sam", "The laptop was left alone")
    }

    // ---- telefon: bateria, ładowarka i powrót do domu ----
    private var plugged: Boolean? = null
    private var warned = false
    private var minute = -1L
    private var lastFile = 0L
    @Volatile private var out = true
    /** Telefon stracił domową sieć. */
    fun left() { out = true }
    private val owed = ConcurrentHashMap.newKeySet<String>()

    internal fun tick() {
        if (computer) {
            val t = LocalDateTime.now().atZone(ZoneId.systemDefault()).toLocalDateTime(); val m = t.toLocalDate().toEpochDay() * 1440 + t.hour * 60 + t.minute
            // Uśpiony laptop nie nadrabia wieczorem poranka.
            if (minute >= 0 && m > minute) for (r in rules.own) if (r.on && r.gdy == When.TIME && (maxOf(minute + 1, m - 5)..m).any { it % 1440 == r.at.toLong() }) run(When.TIME, null, r)
            minute = m
            if (lastFile > 0 && now() - lastFile > 3000) { lastFile = 0; happened(When.FILE) }
        } else {
            val p = env.charging()
            if (plugged == false && p) happened(When.CHARGER); plugged = p
            val b = env.battery()
            if (p || b != null && b > LOW + 3) warned = false
            else if (b != null && b <= LOW && !warned) { warned = true; happened(When.BATTERY) }
        }
    }
    internal fun gotFile(from: Peer) { if (computer && from.mine && from.kind == Kind.PHONE) lastFile = now() }

    /** Komputer znów jest w sieci; [away] mówi, jak długo go nie było. */
    internal fun back(p: Peer, away: Long) {
        if (computer || !p.mine || p.kind != Kind.COMPUTER) return
        if (out && away >= homeAfter) { out = false; happened(When.HOME); if (rules.home) owed += p.id }
        if (p.id in owed && rules.home) node.go { bring(p) }
    }
    private fun bring(p: Peer) {
        for (f in c.folders) if (p.id in f.shares) node.syncFolder(f.id)
        val start = now()
        // To, co i tak jest we wspólnym folderze, nie idzie drugi raz.
        val shared = c.folders.filter { p.id in it.shares }.map { File(it.path) }
        val new = env.newPhotos(c.photosSince).filter { f -> shared.none { f.startsWith(it) } }
        try {
            if (new.isNotEmpty()) { node.sendFiles(p.id, new.map { FileSource(it) }); node.post(p.id, Msg("did", name = When.HOME.name, count = new.size), "did") }
            node.edit { it.copy(photosSince = start) }; owed -= p.id
        } catch (e: SyncException) { env.log("zdjęcia po powrocie: ${e.message}") }
    }
    internal fun did(m: Msg) { if (m.name == When.HOME.name && m.count > 0) log(Fired(When.HOME, text = Node.plural(m.count, "zdjęcie przyszło", "zdjęcia przyszły", "zdjęć przyszło", "photo", "photos") + tr(" po powrocie do domu", " arrived when you got home"), at = now())) }

    // ---- skupienie ----
    @Volatile private var focused: Boolean? = null
    val focusOn get() = focused == true
    /** System zgłosił zmianę „Nie przeszkadzać”. */
    fun focusSeen(on: Boolean) {
        val was = focused; focused = on
        if (was == null || was == on || !rules.focus) return
        tellFocus(on, false)
    }
    /** Włącza albo wyłącza skupienie na wszystkich moich urządzeniach. */
    fun focus(on: Boolean) { focused = on; env.setFocus(on); tellFocus(on, true) }
    private fun tellFocus(on: Boolean, asked: Boolean) {
        for (p in c.peers) if (p.mine) node.post(p.id, Msg("focus", mine = on, keep = asked), "focus", 60_000L)
        log(Fired(focus = true, text = if (on) tr("Skupienie włączone", "Focus turned on") else tr("Skupienie wyłączone", "Focus turned off"), at = now()))
    }
    internal fun focusFrom(on: Boolean, asked: Boolean) {
        if (!rules.focus && !asked || focused == on) return
        // Najpierw zapis, bo system zgłosi tę zmianę jeszcze przed powrotem.
        val was = focused; focused = on
        if (!env.setFocus(on)) { focused = was; return }
        log(Fired(focus = true, text = if (on) tr("Skupienie włączone razem z drugim urządzeniem", "Focus turned on together with the other device") else tr("Skupienie wyłączone razem z drugim urządzeniem", "Focus turned off together with the other device"), at = now()))
    }

    // ---- połączenia ----
    /** Telefon dzwoni, rozmawia albo skończył. */
    fun call(x: PhoneCall) {
        if (x.state == CallState.RINGING) happened(When.CALL)
        if (rules.call) for (p in computers()) node.post(p.id, Msg("call", name = x.state.name, title = x.who?.take(100), mine = x.canText, keep = x.canEnd), "call", 20_000L)
    }
    /** Z komputera: „wycisz”, „odrzuć” albo „sms”. */
    fun callAct(pid: String, what: String, text: String? = null) {
        try { node.askPeer(pid, Msg("callact", name = what, text = text)) }
        catch (e: Refused) { throw SyncException(if (e.code == "gone") tr("Telefon już nie dzwoni", "The phone is no longer ringing") else tr("Telefon na to nie pozwala. Sprawdź zgody w regule „Ktoś dzwoni”.", "The phone doesn't allow this. Check the permissions for the “Someone calls” rule.")) }
        catch (e: java.io.IOException) { throw SyncException(tr("Połączenie z telefonem zostało przerwane.", "The connection to the phone was lost.")) }
    }

    // ---- rozmowy na laptopie ----
    /** Komputer: pyta moje telefony w sieci, aż któryś odpowie. */
    private fun <A> askPhones(m: Msg, take: (Msg) -> A?): A? {
        for (p in phones()) if (p.id in node.flow.value.online) try { take(node.askPeer(p.id, m))?.let { return it } } catch (_: Refused) {} catch (_: SyncException) {} catch (_: java.io.IOException) {}
        return null
    }
    /** Nazwa z kontaktów telefonu. */
    fun who(number: String): String? = askPhones(Msg("who", text = number.take(40))) { it.title?.take(100)?.ifBlank { null } }
    /** Kontakty telefonu; null, gdy żaden telefon nie może odpowiedzieć. */
    fun people(text: String): List<Person>? = askPhones(Msg("people", text = text.take(60))) { it.people?.take(PEOPLE)?.map { x -> Person(x.name.take(100), x.number.take(40)) } }

    // ---- odległość ----
    /** Telefon: co widzi laptop. Podczas wybierania miejsca laptop się nie blokuje. */
    fun near(pid: String, choosing: Boolean = false): Near = try { Near.valueOf(node.askPeer(pid, Msg("near", mine = choosing)).text ?: "OFF") } catch (_: Exception) { Near.OFF }
    /** Komputer: to samo, na miejscu. */
    fun nearHere(p: Peer) = env.near(p).first
    /** Telefon: od tego miejsca laptop ma się blokować. */
    fun mark(pid: String) { try { node.askPeer(pid, Msg("mark")) } catch (e: Refused) { throw SyncException(tr("Laptop nie słyszy tu telefonu, więc zablokuje się wcześniej. Podejdź trochę bliżej.", "The laptop can't hear the phone from here, so it will lock sooner. Move a little closer.")) } catch (e: java.io.IOException) { throw SyncException(tr("Połączenie zostało przerwane. Spróbuj jeszcze raz.", "The connection was lost. Try again.")) } }
    /** Telefon: Bluetooth właśnie się wyłączył, to nie jest odejście. */
    fun silent() { for (p in computers()) node.post(p.id, Msg("silent"), "silent", 30_000L) }

    // ---- porządek w plikach ----
    fun tidyTo(t: Tidy) = c.tidy[t] ?: TidyTo(t != Tidy.MUSIC)
    fun tidyPlace(t: Tidy): File? = tidyTo(t).path?.let(::File) ?: env.place(t)
    fun setTidy(t: Tidy, to: TidyTo) = node.edit { it.copy(tidy = it.tidy + (t to to)) }

    /** Gdzie plik o tej nazwie powinien leżeć; null, gdy zostaje w Pobranych. */
    internal fun tidyDir(p: Peer, name: String, mtime: Long): File? {
        if (!computer || !rules.tidy || !p.mine || '/' in name) return null
        val t = Tidying.of(name) ?: return null
        if (!tidyTo(t).on) return null
        val d = Tidying.dir(t, tidyPlace(t) ?: return null, if (mtime > 0) mtime else now())
        // Przeniesienie do wspólnego folderu wysłałoby plik z powrotem na telefon.
        return d.takeIf { c.folders.none { f -> d.startsWith(File(f.path)) } }
    }
    internal fun tidied(from: File, to: File) {
        node.edit { it.copy(moved = (listOf(Moved(from.path, to.path, now())) + it.moved).take(20)) }
        log(Fired(tidy = true, text = tr("${to.name} jest teraz w „${to.parentFile.name}”", "${to.name} is now in “${to.parentFile.name}”"), at = now()))
    }
    fun undo(m: Moved) {
        val to = File(m.to)
        if (!to.isFile) { node.edit { it.copy(moved = it.moved - m) }; throw SyncException(tr("Tego pliku już tam nie ma", "That file is no longer there")) }
        val back = File(m.from).let { it.parentFile.mkdirs(); FolderStore.unique(it.parentFile, it.name) }
        try { java.nio.file.Files.move(to.toPath(), back.toPath()) } catch (_: java.io.IOException) { throw SyncException(tr("Nie udało się przenieść pliku", "Couldn't move the file")) }
        env.fileChanged(to); env.fileChanged(back); node.edit { it.copy(moved = it.moved - m) }
        to.parentFile.let { if (Regex("\\d{4}-\\d{2}").matches(it.name) && it.list()?.isEmpty() == true) it.delete() }
    }

    private fun now() = System.currentTimeMillis()
    fun log(f: Fired) = node.edit { it.copy(fired = (listOf(f) + it.fired).take(30)) }

    companion object {
        const val LOW = 20
        fun clock(m: Int) = "%d:%02d".format(m / 60, m % 60)
        fun then(r: Rule, folder: String? = null) = when (r.then) {
            Then.SOUND -> if (r.gdy == When.HEADPHONES) tr("puść w nich dźwięk laptopa", "play the laptop's sound in them") else tr("puść dźwięk laptopa w telefonie", "play the laptop's sound on the phone"); Then.FOLDER -> tr("zsynchronizuj ${folder?.let { "folder $it" } ?: "folder"}", "sync ${folder?.let { "the folder $it" } ?: "a folder"}"); Then.QUIET -> tr("zatrzymaj muzykę na laptopie", "pause music on the laptop")
            Then.FOCUS -> tr("włącz skupienie", "turn on focus"); Then.TELL -> if (r.gdy == When.AWAY) tr("daj mi znać na telefonie", "let me know on the phone") else tr("daj znać na laptopie", "let me know on the laptop"); Then.LOCK -> tr("zablokuj laptop", "lock the laptop")
        }
        /** Zdanie, którym reguła przedstawia się na ekranie. */
        fun text(r: Rule, folder: String? = null): String {
            val g = when (r.gdy) {
                When.HEADPHONES -> tr("Gdy podłączę słuchawki do telefonu", "When I connect headphones to my phone"); When.HOME -> tr("Gdy wrócę do domu", "When I get home"); When.CALL -> tr("Gdy ktoś dzwoni", "When someone calls"); When.CHARGER -> tr("Gdy podłączę telefon do ładowarki", "When I plug my phone in to charge")
                When.BATTERY -> tr("Gdy bateria telefonu spadnie do $LOW%", "When my phone's battery drops to $LOW%"); When.TIME -> tr("O ${clock(r.at)}", "At ${clock(r.at)}"); When.FILE -> tr("Gdy przyjdzie plik z telefonu", "When a file arrives from my phone"); When.AWAY -> tr("Gdy odejdę od laptopa", "When I walk away from my laptop")
            }
            val t = then(r, folder)
            return if (r.gdy == When.TIME && Lang.polish) "$g $t." else "$g, $t."
        }
    }
}
