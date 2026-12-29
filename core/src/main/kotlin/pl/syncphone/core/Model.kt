package pl.syncphone.core

import kotlinx.serialization.Serializable

/** Kierunek z punktu widzenia tego urządzenia. */
@Serializable
enum class Mode {
    BOTH, SEND, RECEIVE;
    fun mirrored() = when (this) { BOTH -> BOTH; SEND -> RECEIVE; RECEIVE -> SEND }
}

@Serializable
enum class Kind { PHONE, COMPUTER }

@Serializable
data class Peer(
    val id: String,
    val name: String,
    val kind: Kind,
    /** true: moje własne urządzenie, false: inna osoba. */
    val mine: Boolean,
    val host: String? = null,
    val port: Int = 0,
    val lastSeen: Long = 0,
)

@Serializable
data class Share(
    val mode: Mode,
    /** Tylko dla folderów jednokierunkowych: czy kopia u odbiorcy przeżywa usunięcie u nadawcy. */
    val keepDeleted: Boolean = true,
    /** Czy druga strona już wie o folderze. */
    val delivered: Boolean = false,
    /** Druga strona zakończyła udostępnianie albo odmówiła. */
    val ended: Boolean = false,
    /** Druga strona ma już ten folder u siebie. */
    val accepted: Boolean = false,
    /** To druga strona udostępniła mi ten folder i to ona decyduje o roli. */
    val fromPeer: Boolean = false,
    /** Ścieżka proponowana na moim drugim urządzeniu. */
    val remotePath: String? = null,
    /** Gdzie ten folder naprawdę leży na moim drugim urządzeniu. */
    val place: String? = null,
)

@Serializable
data class Folder(
    val id: String,
    val name: String,
    val path: String,
    val shares: Map<String, Share> = emptyMap(),
    val onlyCharging: Boolean = false,
    /** Bez automatu: pliki przechodzą dopiero na życzenie. */
    val manual: Boolean = false,
)

/** Folder, którego przyjęcie musi potwierdzić użytkownik. */
@Serializable
data class Offer(
    val folderId: String,
    val name: String,
    val from: String,
    /** Już z mojej perspektywy. */
    val mode: Mode,
    val keepDeleted: Boolean,
    val files: Int,
    val bytes: Long,
)

@Serializable
data class Config(
    val name: String,
    val peers: List<Peer> = emptyList(),
    val folders: List<Folder> = emptyList(),
    val offers: List<Offer> = emptyList(),
    val background: Boolean = true,
    val notifications: Boolean = true,
    val onlyCharging: Boolean = false,
    val newFolderRoot: String? = null,
    val paused: Boolean = false,
    /** Wiadomości, które czekają, aż druga strona będzie w sieci. */
    val outbox: List<Notice> = emptyList(),
    val conflicts: List<ConflictNote> = emptyList(),
    /** Komputer: przekazuj powiadomienia na mój telefon. */
    val mirror: Boolean = false,
    /** Komputer: przekazuj tylko wtedy, gdy nikt przy nim nie pracuje. */
    val mirrorAway: Boolean = false,
    /** Programy, które już coś pokazały, i te, których nie przekazujemy. */
    val mirrorApps: List<String> = emptyList(),
    val mirrorMuted: Set<String> = emptySet(),
    /** Telefon: pokazuj powiadomienia z komputera. */
    val showMirrored: Boolean = true,
    /** Wielkość tekstu i ikon na komputerze. */
    val uiScale: Float = 1f,
    /** Komputer: telefony, które mogą nim sterować. */
    val controllers: Set<String> = emptySet(),
    /** Komputer: dzięki temu pulpit nie pyta o sterowanie za każdym razem. */
    val controlToken: String? = null,
    /** Komputer: telefony, które mogą też oglądać jego ekran, i osobna zgoda pulpitu na obraz. */
    val viewers: Set<String> = emptySet(),
    val viewToken: String? = null,
    /** Telefon: pokazuj powiadomienia na moim komputerze. */
    val notes: Boolean = false,
    /** Telefon: aplikacje do rozmów, każda z własnym przełącznikiem. */
    val noteApps: Map<String, NoteApp> = emptyMap(),
    val noteOthers: Boolean = false,
    val hideCodes: Boolean = true,
    /** Reguły wspólne dla moich urządzeń. */
    val rules: Rules = Rules(),
    /** Komputer: adres Bluetooth telefonu, którego rozmowy tu prowadzę; null, gdy wyłączone. */
    val talk: String? = null,
    /** Co ostatnio zadziałało. */
    val fired: List<Fired> = emptyList(),
    /** Komputer: dokąd trafiają pliki z telefonu i co ostatnio przeniesiono. */
    val tidy: Map<Tidy, TidyTo> = emptyMap(),
    val moved: List<Moved> = emptyList(),
    /** Komputer: słabszy sygnał Bluetooth oznacza, że telefon odszedł. */
    val lockLevel: Int? = null,
    /** Telefon: zdjęcia nowsze od tej chwili czekają na powrót do domu. */
    val photosSince: Long = 0,
)

@Serializable
enum class NoteKind { MESSAGE, MAIL, CALL }

@Serializable
data class NoteApp(val name: String, val kind: NoteKind = NoteKind.MESSAGE, val on: Boolean = true)

/** Powiadomienie z telefonu; [key] pozwala na nie odpowiedzieć albo je schować. */
data class PhoneNote(val key: String, val app: String, val title: String, val text: String, val reply: Boolean, val kind: NoteKind? = null)

/** Powiadomienie z komputera. Gdy ma [key], telefon może nacisnąć któryś z przycisków [acts] albo, przy [open], samo powiadomienie. */
data class DeskNote(val app: String, val title: String, val text: String, val key: String? = null, val acts: List<String> = emptyList(), val open: Boolean = false)

@Serializable
data class Notice(val peer: Peer, val type: String, val folder: String? = null, val mode: Mode? = null, val keep: Boolean = true, val at: Long = 0, val manual: Boolean = false)

@Serializable
data class Received(val path: String, val from: String, val at: Long, /** Plik wyszedł stąd. */ val sent: Boolean = false, val kind: Kind? = null)

@Serializable
data class ConflictNote(val folderId: String, val original: String, val copy: String, val otherName: String)

data class Progress(
    val label: String,
    val fraction: Float,
    val filesDone: Int,
    val filesTotal: Int,
    val secondsLeft: Long?,
    val sending: Boolean,
)

data class FolderStatus(
    val files: Int = 0,
    val bytes: Long = 0,
    val covers: List<String> = emptyList(),
    val progress: Progress? = null,
    val scanning: Boolean = false,
    val error: String? = null,
    val lastSync: Map<String, Long> = emptyMap(),
    val failed: List<String> = emptyList(),
)

data class Nearby(val id: String, val name: String, val kind: Kind, val host: String, val port: Int)

/** Trwające łączenie bez aparatu: ten sam kod musi widnieć na obu ekranach. */
data class PairPrompt(val name: String, val code: String, val waiting: Boolean)

data class IncomingFiles(val key: String, val from: String, val names: List<String>, val bytes: Long)

/** Wydanie aplikacji na telefon; [code] rośnie z każdą wersją. */
@Serializable
data class AppVersion(val code: Int, val name: String, /** Pełna wersja, z powiadomieniami i sterowaniem. */ val full: Boolean = false)

data class NodeState(
    val config: Config,
    val online: Set<String> = emptySet(),
    val status: Map<String, FolderStatus> = emptyMap(),
    val nearby: List<Nearby> = emptyList(),
    val pairing: PairPrompt? = null,
    val incoming: List<IncomingFiles> = emptyList(),
    val sending: Progress? = null,
    val recent: List<Received> = emptyList(),
    /** Poziom baterii urządzeń, które ją mają. */
    val battery: Map<String, Int> = emptyMap(),
    /** Telefony, które powiedziały, czy ich dzwonek jest wyciszony. */
    val quiet: Map<String, Boolean> = emptyMap(),
    /** Obraz i dźwięk na żywo, według urządzeń. */
    val live: Map<String, LiveState> = emptyMap(),
    val running: Boolean = false,
    /** Moje drugie urządzenia, dla których jest nowsza wersja aplikacji. Na telefonie: komputery, które ją mają. */
    val updates: Map<String, AppVersion> = emptyMap(),
    /** Telefon pobiera nową wersję: od 0 do 1. */
    val updating: Float? = null,
)

data class TrashItem(val key: String, val path: String, val size: Long, val deletedAt: Long, val file: java.io.File)

/** Folder, który można wskazać na tym albo na moim drugim urządzeniu. */
@Serializable
data class Suggestion(val name: String, val path: String, val files: Int, val images: Boolean, val preview: String? = null)

/** To, czego rdzeń potrzebuje od systemu. */
interface Env {
    val kind: Kind
    val defaultName: String
    /** Miejsce na nowe foldery. */
    fun defaultRoot(): java.io.File
    fun downloads(): java.io.File
    /** Korzenie, w których moje drugie urządzenie może wskazać folder. */
    fun allowedRoots(): List<java.io.File>
    fun suggestions(): List<Suggestion>
    fun charging(): Boolean = true
    fun setClipboard(text: String) {}
    fun notify(title: String, text: String) {}
    fun battery(): Int? = null
    /** Głośny sygnał, żeby znaleźć zgubiony telefon. Zwraca false, gdy to urządzenie nie umie dzwonić. */
    fun ring(from: String): Boolean = false
    /** Kończy sygnał rozpoczęty przez [ring]. */
    fun stopRing() {}
    /** Telefon: czy dzwonek jest wyciszony; null, gdy to urządzenie nie ma dzwonka. */
    fun quietNow(): Boolean? = null
    /** Telefon: wycisza dzwonek do samych wibracji albo go włącza; false, gdy system na to nie pozwala. */
    fun setQuiet(on: Boolean): Boolean = false
    /** Adres wysłany z mojego drugiego urządzenia. */
    fun openLink(from: String, url: String) {}
    /** Powiadomienie, które pojawiło się na moim komputerze. */
    fun mirrored(peer: Peer, n: DeskNote) {}
    /** Ktoś zamknął je na komputerze. */
    fun mirroredGone(peer: Peer, key: String) {}
    /** Komputer: telefon nacisnął przycisk o tym numerze i napisie, a [Node.OPEN] oznacza samo powiadomienie; false, gdy już go nie ma. */
    fun pressNote(key: String, act: Int, label: String): Boolean = false
    /** Powiadomienie, które pojawiło się na moim telefonie. */
    fun phoneNote(peer: Peer, n: PhoneNote) {}
    /** Na telefonie już go nie ma. */
    fun phoneNoteGone(peer: Peer, key: String) {}
    /** Odpowiedź napisana na komputerze; false, gdy powiadomienie zniknęło. */
    fun answerNote(key: String, text: String): Boolean = false
    /** Zatrzymuje muzykę na komputerze. */
    fun quiet() {}
    fun lock() {}
    /** „Nie przeszkadzać”; false, gdy system na to nie pozwala. */
    fun setFocus(on: Boolean): Boolean = false
    /** Komputer: ktoś dzwoni na mój telefon. */
    fun call(peer: Peer, c: PhoneCall) {}
    /** Telefon: „wycisz”, „odrzuć” albo „sms” z komputera; null oznacza, że już nie dzwoni. */
    fun callAct(what: String, text: String?): Boolean? = false
    /** Telefon: nazwa z kontaktów; null, gdy jej nie ma albo nie ma zgody. */
    fun who(number: String): String? = null
    /** Telefon: kontakty pasujące do wpisanego tekstu; null, gdy Android na to nie pozwala. */
    fun people(text: String): List<Person>? = null
    /** Telefon: zdjęcia i filmy z aparatu zrobione po tej chwili. */
    fun newPhotos(since: Long): List<java.io.File> = emptyList()
    /** Komputer: proponowane miejsce na pliki danego rodzaju. */
    fun place(t: Tidy): java.io.File? = null
    /** Komputer: czy słychać telefon i jak mocno. */
    fun near(peer: Peer): Pair<Near, Int?> = Near.OFF to null
    /** Komputer: właśnie wybieramy miejsce blokady, więc nie blokuj; false, gdy zostało wybrane. */
    fun measuring(peer: Peer, on: Boolean) {}
    /** Komputer: telefon wyłączył Bluetooth, więc cisza nic nie znaczy. */
    fun beaconSilent(peer: Peer) {}
    /** Telefon: wersja, która teraz działa. */
    val app: AppVersion? get() = null
    /** Komputer: aplikacja na telefon dołączona do programu. */
    fun phoneApp(full: Boolean): Pair<AppVersion, java.io.File>? = null
    /** Telefon: czy Android pozwala SyncPhone instalować; jeśli nie, prosi o zgodę i zwraca false. */
    fun mayInstall(): Boolean = false
    /** Telefon: instaluje pobraną wersję. */
    fun install(apk: java.io.File, version: AppVersion) {}
    /** Telefon: na komputerze czeka nowsza wersja. */
    fun updateReady(peer: Peer, version: AppVersion) {}
    /** Nagrywanie i odtwarzanie na żywo; null, gdy to urządzenie tego nie umie. */
    val live: LiveSide? get() = null
    /** Zapis do diagnozy, bez nazw plików i kluczy. */
    fun log(text: String) {}
    /** Plik zapisany przez synchronizację, np. żeby pojawił się w galerii. */
    fun fileChanged(file: java.io.File) {}
}

open class SyncException(message: String) : Exception(message)
/** Powiadomienia, na które odpowiada telefon, już nie ma. */
class Gone(message: String) : SyncException(message)
/** Folder leży w innym wspólnym folderze albo go zawiera. */
class Overlap(message: String) : SyncException(message)
