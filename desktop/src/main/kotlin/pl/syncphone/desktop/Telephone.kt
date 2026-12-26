package pl.syncphone.desktop

import kotlinx.coroutines.flow.MutableStateFlow
import org.freedesktop.dbus.annotations.DBusInterfaceName
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.exceptions.DBusExecutionException
import org.freedesktop.dbus.interfaces.DBus
import org.freedesktop.dbus.interfaces.DBusInterface
import org.freedesktop.dbus.interfaces.ObjectManager
import org.freedesktop.dbus.interfaces.Properties
import org.freedesktop.dbus.types.Variant
import pl.syncphone.core.*
import pl.syncphone.ui.*
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

// PipeWire od wersji 1.4 udostępnia rozmowy telefonu połączonego przez Bluetooth jako „zestaw głośnomówiący”.

@DBusInterfaceName("org.pipewire.Telephony.AudioGateway1")
interface TelephonyPhone : DBusInterface { fun Dial(number: String); fun HangupAll(); fun SendTones(tones: String); fun HoldAndAnswer(); fun SwapCalls() }

@DBusInterfaceName("org.pipewire.Telephony.AudioGatewayTransport1")
interface TelephonyAudio : DBusInterface { fun Activate() }

@DBusInterfaceName("org.pipewire.Telephony.Call1")
interface TelephonyCall : DBusInterface { fun Answer(); fun Hangup() }

@DBusInterfaceName("org.bluez.Device1")
interface BluezDevice : DBusInterface { fun ConnectProfile(uuid: String); fun DisconnectProfile(uuid: String) }

class Telephone(private val node: () -> Node, private val desktop: () -> Desktop, private val log: (String) -> Unit) : Talk {
    override val flow = MutableStateFlow(TalkState())
    private val wake = LinkedBlockingQueue<Unit>()
    private fun poke() { wake.offer(Unit) }
    @Volatile private var watched = false
    private val chosen get() = node().config.talk

    // ---- szyny ----
    private var session: DBusConnection? = null
    private var system: DBusConnection? = null
    private fun listen(c: DBusConnection, mine: (String) -> Boolean) {
        c.addSigHandler(ObjectManager.InterfacesAdded::class.java) { s -> if (mine(s.signalSource.path)) poke() }
        c.addSigHandler(ObjectManager.InterfacesRemoved::class.java) { s -> if (mine(s.signalSource.path)) poke() }
        c.addSigHandler(Properties.PropertiesChanged::class.java) { s -> if (mine(s.path) && s.propertiesChanged.keys.any { it in WORTH }) poke() }
    }
    private fun session() = session?.takeIf { it.isConnected } ?: DBusConnectionBuilder.forSessionBus().withShared(false).build().also { c -> listen(c) { it.startsWith(ROOT) }; session = c }
    private fun system() = system?.takeIf { it.isConnected } ?: DBusConnectionBuilder.forSystemBus().withShared(false).build().also { c -> listen(c) { it.startsWith("/org/bluez") }; system = c }

    private fun plain(v: Any?): Any? = if (v is Variant<*>) plain(v.value) else v
    private fun texts(v: Any?): List<String> = when (val x = plain(v)) { is List<*> -> x.map { it.toString() }; is Array<*> -> x.map { it.toString() }; else -> emptyList() }
    private fun objects(c: DBusConnection, name: String, path: String): Map<String, Map<String, Map<String, Variant<*>>>> =
        c.getRemoteObject(name, path, ObjectManager::class.java).GetManagedObjects().entries.associate { it.key.path to it.value }
    private fun sh(vararg c: String): String? = try {
        val p = ProcessBuilder(*c).apply { environment()["LC_ALL"] = "C.UTF-8" }.redirectError(ProcessBuilder.Redirect.DISCARD).start(); val o = p.inputStream.readBytes().decodeToString(); if (p.waitFor() == 0) o else null
    } catch (_: java.io.IOException) { null }

    // ---- pętla ----
    /** Obiekt telefonu w PipeWire, na przykład …/ag1; null, gdy telefon nie jest połączony. */
    @Volatile private var gate: String? = null
    private val since = ConcurrentHashMap<String, Long>()
    private val names = ConcurrentHashMap<String, String>()
    private val asked = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var muted = false
    /** Rozmowa oddana telefonowi; do jej końca karta dźwiękowa Bluetooth jest wyłączona. */
    @Volatile private var parked = false
    private var checked = false

    fun start() = Thread({ try { while (true) {
        wake.poll(if (flow.value.calls.isNotEmpty()) 2 else 5, TimeUnit.SECONDS); wake.clear()
        if (chosen == null && !watched) { if (flow.value.phase != TalkPhase.CHECKING) flow.value = TalkState(); continue }
        try { look() } catch (e: InterruptedException) { throw e } catch (e: Exception) { log("rozmowy: $e"); Thread.sleep(500) }
    } } catch (_: InterruptedException) {} }, "syncphone-rozmowy").apply { isDaemon = true; start() }

    private fun look() {
        val now = System.currentTimeMillis()
        // Najpierw to, czego brakuje w samym systemie.
        val s = try { session() } catch (e: Exception) { log("rozmowy: $e"); flow.value = TalkState(TalkPhase.NO_SOUND); return }
        if (!s.getRemoteObject("org.freedesktop.DBus", "/org/freedesktop/DBus", DBus::class.java).NameHasOwner(NAME)) { gate = null; flow.value = lacking(sh("pactl", "info")); return }
        val radio = try { objects(system(), "org.bluez", "/") } catch (e: Exception) { log("rozmowy: $e"); emptyMap() }
        if (radio.values.none { i -> i["org.bluez.Adapter1"]?.let { plain(it["Powered"]) == true } == true }) { gate = null; drop(); flow.value = TalkState(TalkPhase.NO_BLUETOOTH); return }
        val devices = radio.entries.mapNotNull { (path, i) -> i["org.bluez.Device1"]?.takeIf { d -> plain(d["Paired"]) == true && texts(d["UUIDs"]).any { it.equals(PHONE, true) } }
            ?.let { d -> path to TalkPhone(plain(d["Address"]).toString(), (plain(d["Alias"]) ?: plain(d["Name"]) ?: tr("Telefon", "Phone")).toString()) } }
        val phones = devices.map { it.second }.sortedBy { it.name }
        val mine = chosen?.let { a -> devices.find { it.second.address == a } }
        if (mine == null) { gate = null; drop(); flow.value = TalkState(if (phones.isEmpty()) TalkPhase.NO_PHONE else TalkPhase.OFF, phones = phones); return }
        val phone = mine.second

        val ag = objects(s, NAME, ROOT).entries.find { plain(it.value[AG]?.get("Address")) == phone.address }
        if (ag == null) { gate = null; drop(); checked = false; connect(mine.first, now); flow.value = TalkState(if (joining) TalkPhase.CONNECTING else TalkPhase.AWAY, phones = phones, phone = phone); return }
        gate = ag.key; tries = 0; next = now + 3000
        val calls = try { objects(s, NAME, ag.key) } catch (_: DBusExecutionException) { emptyMap() }.entries.sortedBy { it.key }.mapNotNull { (path, i) ->
            val c = i[CALL] ?: return@mapNotNull null
            val step = when (plain(c["State"])) { "incoming" -> TalkStep.INCOMING; "waiting" -> TalkStep.WAITING; "dialing", "alerting" -> TalkStep.DIALING; "active" -> TalkStep.ACTIVE; "held" -> TalkStep.HELD; else -> return@mapNotNull null }
            if (step == TalkStep.ACTIVE) since.putIfAbsent(path, now)
            val number = plain(c["LineIdentification"])?.toString().orEmpty()
            TalkCall(path, number, name(number), step, since[path] ?: 0)
        }
        since.keys.retainAll(calls.map { it.id }.toSet())
        if (calls.isEmpty()) { asked.clear(); muted = false; if (parked) { parked = false; checked = false } }
        // System pamięta wyłączoną kartę także po ponownym połączeniu, a bez niej rozmowa byłaby niema.
        if (!checked && !parked) checked = card(phone, true)
        val here = plain(ag.value[AUDIO]?.get("State")).let { it == "active" || it == "pending" } && calls.any { !it.step.rings }
        if (here) quiet(phone, muted)
        flow.value = TalkState(TalkPhase.ON, phones = phones, phone = phone, calls = calls, here = here, muted = muted)
    }
    private fun drop() { since.clear(); asked.clear(); muted = false; parked = false }

    // ---- łączenie ----
    @Volatile private var joining = false
    private var tries = 0
    private var next = 0L
    /** Łączy tylko rozmowy, bez dźwięku multimediów. Telefon poza domem sprawdzamy coraz rzadziej, żeby nie zajmować radia. */
    private fun connect(path: String, now: Long) {
        if (joining || now < next) return
        joining = true
        val near = node().config.peers.any { it.mine && it.kind == Kind.PHONE && it.id in node().flow.value.online }
        next = now + minOf(15_000L shl minOf(tries, 5), if (near) 60_000L else 300_000L); tries++
        Thread({
            try { system().getRemoteObject("org.bluez", path, BluezDevice::class.java).ConnectProfile(PHONE) } catch (e: Exception) { log("rozmowy: łączenie: $e") }
            finally { Thread.sleep(700); joining = false; poke() }
        }, "syncphone-laczenie").apply { isDaemon = true; start() }
    }

    /** Nazwę zna telefon, więc pytamy go o nią przez SyncPhone. */
    private fun name(n: String): String? {
        if (n.isEmpty()) return null
        if (!names.containsKey(n) && asked.add(n)) Thread({ node().automat.who(n)?.let { names[n] = it; poke() } }, "syncphone-kto").apply { isDaemon = true; start() }
        return names[n]
    }

    // ---- dźwięk ----
    private fun tail(p: TalkPhone) = p.address.replace(':', '_')
    /** Włącza albo wyłącza kartę Bluetooth telefonu; false, gdy jeszcze jej nie ma. */
    private fun card(phone: TalkPhone, on: Boolean): Boolean {
        val id = "bluez_card.${tail(phone)}"
        val text = sh("pactl", "list", "cards")?.split(Regex("(?m)^Card #"))?.find { "Name: $id\n" in it } ?: return false
        val now = Regex("Active Profile: (\\S+)").find(text)?.groupValues?.get(1)
        if (on == (now != "off")) return true
        val to = if (!on) "off" else Regex("(?m)^\\s+([\\w-]*audio-gateway[\\w-]*): ").find(text)?.groupValues?.get(1) ?: return false
        return sh("pactl", "set-card-profile", id, to) != null
    }
    /** Mikrofon rozmowy. System zapamiętuje wyciszenie, więc przy każdej rozmowie ustawiamy je sami. */
    private fun quiet(phone: TalkPhone, on: Boolean) {
        val text = sh("pactl", "list", "source-outputs")?.split(Regex("(?m)^Source Output #"))?.find { "\"bluez_output.${tail(phone)}" in it } ?: return
        if (("Mute: yes" in text) != on) sh("pactl", "set-source-output-mute", text.substringBefore('\n').trim(), if (on) "1" else "0")
    }

    // ---- polecenia ----
    private fun <A> tell(what: String, f: () -> A): A = try { f() } catch (e: SyncException) { throw e } catch (e: Exception) { log("rozmowy: $what: $e"); throw SyncException(tr("Telefon tego nie zrobił. Spróbuj jeszcze raz.", "The phone didn't do it. Try again.")) } finally { poke() }
    private fun phone() = session().getRemoteObject(NAME, gate ?: throw SyncException(tr("Telefon nie jest połączony przez Bluetooth.", "The phone isn't connected over Bluetooth.")), TelephonyPhone::class.java)
    private fun call(c: TalkCall) = session().getRemoteObject(NAME, c.id, TelephonyCall::class.java)

    override fun watch(on: Boolean) { watched = on; if (on) { next = 0; tries = 0 }; poke() }
    override fun use(phone: TalkPhone?) {
        val was = flow.value.phone; next = 0; tries = 0; node().setTalk(phone?.address)
        if (was != null && was.address != phone?.address) try {
            objects(system(), "org.bluez", "/").entries.find { plain(it.value["org.bluez.Device1"]?.get("Address")) == was.address }?.let { system().getRemoteObject("org.bluez", it.key, BluezDevice::class.java).DisconnectProfile(PHONE) }
        } catch (e: Exception) { log("rozmowy: rozłączanie: $e") }
        poke()
    }
    override fun answer(c: TalkCall) = tell("odbieranie") { if (c.step == TalkStep.WAITING) phone().HoldAndAnswer() else call(c).Answer() }
    override fun end(c: TalkCall) = tell("kończenie") { call(c).Hangup() }
    override fun swap() = tell("zamiana") { phone().SwapCalls() }
    override fun dial(number: String) = tell("dzwonienie") { phone().Dial(dialable(number) ?: throw SyncException(tr("To nie wygląda na numer telefonu.", "This doesn't look like a phone number."))) }
    override fun tone(key: Char) = tell("klawiatura") { phone().SendTones(key.toString()) }
    override fun mute(on: Boolean) { muted = on; flow.value.phone?.let { quiet(it, on) }; flow.value = flow.value.copy(muted = on); poke() }
    override fun move(here: Boolean) = tell("przenoszenie") {
        val p = flow.value.phone ?: return@tell
        if (!here) { parked = true; if (!card(p, false)) { parked = false; throw SyncException(tr("Nie udało się oddać rozmowy telefonowi.", "Couldn't hand the call back to the phone.")) } }
        else {
            parked = false; card(p, true)
            // Karta potrzebuje chwili, a potem dźwięk trzeba otworzyć od strony laptopa.
            Thread.sleep(600)
            try { session().getRemoteObject(NAME, gate ?: return@tell, TelephonyAudio::class.java).Activate() } catch (e: DBusExecutionException) { if (e.type?.endsWith("InvalidState") != true) throw e }
        }
    }
    override fun settings() {
        val kde = "KDE" in (System.getenv("XDG_CURRENT_DESKTOP")?.uppercase() ?: "")
        for (c in if (kde) listOf(listOf("systemsettings", "kcm_bluetooth"), listOf("systemsettings5", "kcm_bluetooth")) else listOf(listOf("gnome-control-center", "bluetooth"), listOf("blueman-manager")))
            try { ProcessBuilder(c).redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start(); return } catch (_: java.io.IOException) {}
        throw SyncException(tr("Otwórz ustawienia Bluetooth tego laptopa.", "Open this laptop's Bluetooth settings."))
    }

    // ---- muzyka ----
    private var stopped = emptyList<String>()
    /** Zatrzymuje muzykę na czas rozmowy i puszcza tylko to, co sama zatrzymała. */
    @Synchronized fun hush(on: Boolean) = desktop().run {
        if (on) { val l = players().filter { it.playing }.map { it.id }; for (x in l) try { player(x)?.Pause() } catch (_: Exception) {}; stopped = (stopped + l).distinct() }
        else { val still = players().filter { !it.playing }.map { it.id }; for (x in stopped) if (x in still) try { player(x)?.PlayPause() } catch (_: Exception) {}; stopped = emptyList() }
    }

    fun close() { flow.value.phone?.let { if (parked) card(it, true) }; try { session?.disconnect(); system?.disconnect() } catch (_: Exception) {} }

    companion object {
        private const val NAME = "org.pipewire.Telephony"
        private const val ROOT = "/org/pipewire/Telephony"
        private const val AG = "$NAME.AudioGateway1"
        private const val AUDIO = "$NAME.AudioGatewayTransport1"
        private const val CALL = "$NAME.Call1"
        /** Bluetooth: „telefon, którego rozmowy można prowadzić z zestawu głośnomówiącego”. */
        private const val PHONE = "0000111f-0000-1000-8000-00805f9b34fb"
        private val WORTH = setOf("State", "LineIdentification", "Name", "Powered", "Paired", "Connected", "UUIDs", "Alias")
        /** Dlaczego system nie udostępnia rozmów. */
        internal fun lacking(info: String?): TalkState {
            val v = info?.let { Regex("PipeWire (\\d+)\\.(\\d+)(\\.\\d+)*").find(it) }
            return when { info == null -> TalkState(TalkPhase.NO_SOUND); v == null -> TalkState(TalkPhase.OLD)
                v.groupValues[1].toInt() * 1000 + v.groupValues[2].toInt() < 1004 -> TalkState(TalkPhase.OLD, version = v.value.substringAfter(' ')); else -> TalkState(TalkPhase.NO_SOUND) }
        }
        /** Numer w postaci, którą rozumie telefon; null, gdy to nie numer. */
        fun dialable(s: String): String? {
            if (s.any { it.isLetter() }) return null
            val n = s.trim().filter { it.isDigit() && it in '0'..'9' || it in "+*#" }
            return n.takeIf { x -> x.any { it.isDigit() } }?.takeIf { it.length <= 40 && it.lastIndexOf('+') <= 0 }
        }
    }
}
