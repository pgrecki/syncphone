package pl.syncphone.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import pl.syncphone.core.*
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Zgody Androida, bez których reguły nie zadziałają. */
enum class Need { CALLS, FOCUS, BLUETOOTH, CONTACTS;
    val text get() = when (this) { CALLS -> tr("Android czeka na zgodę na połączenia i SMS-y", "Android needs permission for calls and text messages"); FOCUS -> tr("Android czeka na zgodę na „Nie przeszkadzać”", "Android needs permission for “Do Not Disturb”"); BLUETOOTH -> tr("Android czeka na zgodę na Bluetooth", "Android needs permission for Bluetooth"); CONTACTS -> tr("Rozmowy na laptopie: pozwól odczytać nazwy z kontaktów", "Calls on the laptop: allow reading names from your contacts") }
}

/** Przyciski powiadomień laptopa na telefonie: ten pulpit ich nie obsługuje, są wyłączone, czekają na ponowne zalogowanie albo działają. */
enum class Buttons { NONE, OFF, LOGIN, ON }

/** Ile razy zmniejszyć zdjęcie [w] na [h]: krótszy bok do [short], ale dłuższy nie większy niż [long], żeby panorama zmieściła się w pamięci. */
fun shrink(w: Int, h: Int, short: Int, long: Int = Int.MAX_VALUE) = minOf(1f, short.toFloat() / minOf(w, h), long.toFloat() / maxOf(w, h))

/** Film odtwarzany w programie. Stan można czytać z ekranu, a polecenia wydawać z dowolnego wątku interfejsu. */
interface Movie {
    /** Czy film gra albo zagra, gdy tylko wczyta się obraz. */
    val playing: Boolean
    val ended: Boolean
    val failed: Boolean
    /** Szerokość do wysokości; 0, dopóki nie ma pierwszego obrazu. */
    val shape: Float
    /** Czas trwania i bieżące miejsce w milisekundach. */
    val length: Long
    fun at(): Long
    fun play()
    fun pause()
    /** [rough] pokazuje najbliższą pełną klatkę, więc obraz nadąża za przeciąganym suwakiem. */
    fun seek(ms: Long, rough: Boolean = false)
    /** Głośność od 0 do 1; null, gdy zmieniają ją przyciski telefonu. */
    var volume: Float?
    @Composable fun Picture(modifier: Modifier)
    fun close()
    fun skip(ms: Long) = seek(at() + ms)
}

/** To, co interfejs dostaje od systemu. */
interface Host {
    val phone: Boolean
    /** Wersja tego programu. */
    val version: String
    /** Nowsza wersja, którą można zainstalować na tym komputerze. */
    val fresh: String? get() = null
    /** Instaluje [fresh]; zwraca opis kłopotu albo null, gdy program zaraz uruchomi się od nowa. */
    fun renew(): String? = null
    /** Miniatura z pliku; wywoływana poza wątkiem interfejsu. */
    fun thumbnail(path: String, px: Int): ImageBitmap?
    fun decode(bytes: ByteArray): ImageBitmap?
    /** Zdjęcie do oglądania na całym ekranie; nie zostaje w pamięci podręcznej. Wywoływane poza wątkiem interfejsu. */
    fun picture(path: String): ImageBitmap?
    /** Otwiera film i od razu go odtwarza; kłopoty zgłasza przez [Movie.failed]. */
    fun movie(path: String): Movie
    fun pickFiles(done: (List<Source>) -> Unit)
    fun pickFolder(done: (String) -> Unit)
    fun open(path: String)
    /** Systemowe „udostępnij”; null, gdy system go nie ma. */
    val shareOut: ((String) -> Unit)? get() = null
    fun clipboard(): String
    /** Android ostrzega przy każdym odczycie schowka, więc tam czytamy go dopiero po naciśnięciu „Wyślij”. */
    val previewsClipboard: Boolean get() = true
    fun copy(text: String)
    /** Podgląd z aparatu; null, gdy nie ma aparatu. */
    val scanner: (@Composable (Modifier, (String) -> Unit) -> Unit)? get() = null
    var autostart: Boolean?
    /** Czy ten system pozwala podejrzeć powiadomienia i pokazać je na telefonie. */
    val canMirror: Boolean get() = false
    /** Pytają pulpit, więc wywołuj je poza wątkiem interfejsu. */
    fun buttons(): Buttons = Buttons.NONE
    fun setButtons(on: Boolean) {}
    /** Jasne ikony na pasku stanu, gdy leży na zdjęciu. */
    fun overPhoto(on: Boolean) {}
    /** Obraz z telefonu; null na telefonie. */
    val video: (@Composable (Modifier, Peer, LiveState) -> Unit)? get() = null
    /** Obraz laptopa na telefonie; null na laptopie. */
    val desk: DeskPicture? get() = null
    /** Cały ekran; telefon obraca przy tym obraz do poziomu, gdy film jest szeroki. */
    fun fullscreen(on: Boolean, wide: Boolean = true) {}
    /** Pasek stanu i nawigacji telefonu, chowany w trakcie filmu. */
    fun systemBars(show: Boolean) {}
    fun onMouse(moved: () -> Unit): Modifier = Modifier
    /** Zapisuje bieżący obraz z telefonu. */
    fun shot() {}
    fun volume(f: Feed): Float = 1f
    fun setVolume(f: Feed, v: Float) {}
    /** Użytkownik nacisnął właśnie przycisk na tym urządzeniu. */
    fun touched(peer: String, f: Feed, on: Boolean) {}
    /** Podgląd kamery telefonu. */
    val camera: (@Composable (Modifier, Peer, LiveState) -> Unit)? get() = null
    fun setCam(peer: String, c: Cam) {}
    /** Czy inne programy na tym komputerze zobaczą kamerę „SyncPhone”. */
    fun cameraReady(): Boolean = true
    /** Dodaje do systemu wirtualną kamerę; zwraca opis kłopotu albo null, gdy się udało. */
    fun addCamera(): String? = null
    /** Włącza albo wyłącza sterowanie telefonem z komputera. */
    fun control(peer: String, on: Boolean) {}
    /** Odpowiedź na laptopie na prośbę telefonu o sterowanie. */
    fun answerControl(peer: String, ok: Boolean) {}
    /** Telefon: czy Android pozwala czytać powiadomienia i dokąd wysłać użytkownika po zgodę. */
    /** Czy to wydanie potrafi czytać powiadomienia i oddać sterowanie telefonem. */
    val whole: Boolean get() = true
    fun canNotes(): Boolean = false
    fun askNotes() {}
    /** Nie wygaszaj ekranu, dopóki telefon służy za pilota albo trwa film. */
    fun awake(on: Boolean) {}
    fun missing(r: Rules): List<Need> = emptyList()
    fun ask(n: Need) {}
    /** Rozmowy telefonu prowadzone na tym komputerze; null na telefonie. */
    val talk: Talk? get() = null
    /** Czy ktoś patrzy teraz na aplikację. */
    val watched: Boolean get() = true
    /** Dlaczego laptop nie usłyszy tego telefonu; null, gdy wszystko gra. */
    fun beaconTrouble(): String? = null
    fun pretty(path: String): String
    fun freeSpace(path: File): Long { var f: File? = path; while (f != null && !f.exists()) f = f.parentFile; return f?.usableSpace ?: 0 }
}

fun bytes(n: Long): String = when {
    n < 1000 -> "$n B"
    n < 1_000_000 -> "${(n + 500) / 1000} KB"
    n < 1_000_000_000 -> "${(n + 500_000) / 1_000_000} MB"
    else -> "%.1f GB".format(Lang.locale, n / 1e9)
}

fun plural(n: Int, one: String, few: String, many: String, enOne: String, enMany: String): String =
    "%,d ".format(Lang.locale, n) + Node.form(n, one, few, many, enOne, enMany)
fun files(n: Int) = plural(n, "plik", "pliki", "plików", "file", "files")

fun ago(t: Long): String {
    if (t == 0L) return tr("nigdy", "never")
    val z = Instant.ofEpochMilli(t).atZone(ZoneId.systemDefault()); val d = LocalDate.now().toEpochDay() - z.toLocalDate().toEpochDay()
    val h = z.format(DateTimeFormatter.ofPattern("HH:mm"))
    return when { d <= 0L -> tr("dziś o $h", "today at $h"); d == 1L -> tr("wczoraj o $h", "yesterday at $h"); else -> z.format(DateTimeFormatter.ofPattern("d MMMM", Lang.locale)) }
}
fun left(s: Long) = if (s < 60) tr("Jeszcze chwila", "Almost done") else if (s < 3600) tr("Jeszcze ${(s + 59) / 60} min", "${(s + 59) / 60} min left") else tr("Jeszcze ${s / 3600} godz.", "${s / 3600} h left")
