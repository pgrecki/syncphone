package pl.syncphone.desktop

import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.interfaces.ObjectManager
import org.freedesktop.dbus.interfaces.Properties
import org.freedesktop.dbus.types.Variant
import pl.syncphone.core.*
import java.util.concurrent.ConcurrentHashMap

/** Słucha przez Bluetooth znaku nadawanego przez telefon. Bez parowania i bez łączenia się z nim. */
class Radio(private val log: (String) -> Unit, /** Kto nadał ten znak. */ private val whose: (ByteArray) -> String?, private val heard: (String, Int) -> Unit) {
    private var bus: DBusConnection? = null
    private var adapter: String? = null
    private var scanning = false
    private var retry = 0L
    /** Adres telefonu zmienia się co kwadrans, więc pamiętamy go tylko z ostatniego znaku. */
    private val known = ConcurrentHashMap<String, String>()
    private val last = ConcurrentHashMap<String, Int>()

    private fun plain(v: Any?): Any? = if (v is Variant<*>) plain(v.value) else v
    private fun bytes(v: Any?): ByteArray? = when (val x = plain(v)) { is ByteArray -> x; is List<*> -> ByteArray(x.size) { (x[it] as Number).toByte() }; is Array<*> -> ByteArray(x.size) { (x[it] as Number).toByte() }; else -> null }

    private fun seen(path: String, props: Map<String, Variant<*>>) {
        (plain(props["ServiceData"]) as? Map<*, *>)?.let { d ->
            val token = d.entries.find { it.key.toString().equals(Beacon.UUID, true) }?.let { bytes(it.value) }
            if (token != null) whose(token).let { if (it == null) known.remove(path) else known[path] = it }
        }
        (plain(props["RSSI"]) as? Number)?.let { last[path] = it.toInt() }
        val who = known[path] ?: return; heard(who, last[path] ?: return)
    }

    /** Czy w laptopie działa Bluetooth. */
    fun ready(): Boolean {
        if (adapter != null) return true
        val now = System.currentTimeMillis(); if (now - retry < 5000) return false; retry = now
        val b = bus?.takeIf { it.isConnected } ?: try {
            DBusConnectionBuilder.forSystemBus().withShared(false).build().also { c ->
                c.addSigHandler(ObjectManager.InterfacesAdded::class.java) { s -> s.interfaces["org.bluez.Device1"]?.let { seen(s.signalSource.path, it) } }
                c.addSigHandler(ObjectManager.InterfacesRemoved::class.java) { s -> known.remove(s.signalSource.path); last.remove(s.signalSource.path) }
                c.addSigHandler(Properties.PropertiesChanged::class.java) { s ->
                    if (s.interfaceName == "org.bluez.Device1") seen(s.path, s.propertiesChanged)
                    else if (s.interfaceName == "org.bluez.Adapter1" && s.path == adapter && plain(s.propertiesChanged["Powered"]) == false) { adapter = null; scanning = false }
                }
                bus = c
            }
        } catch (e: Exception) { log("bluetooth: $e"); return false }
        adapter = try {
            b.getRemoteObject("org.bluez", "/", ObjectManager::class.java).GetManagedObjects().entries
                .find { (_, i) -> i["org.bluez.Adapter1"]?.let { plain(it["Powered"]) == true } == true }?.key?.path
        } catch (_: Exception) { null }
        return adapter != null
    }

    fun scan(on: Boolean) {
        if (on == scanning) return
        val a = adapter ?: return
        try {
            val x = bus!!.getRemoteObject("org.bluez", a, Adapter::class.java)
            if (on) { x.SetDiscoveryFilter(mapOf("Transport" to Variant("le"), "DuplicateData" to Variant(true))); x.StartDiscovery() } else x.StopDiscovery()
            scanning = on
        } catch (e: Exception) { log("bluetooth: $e"); scanning = false; if (on) adapter = null }
    }

    fun close() { scan(false); try { bus?.disconnect() } catch (_: Exception) {}; bus = null; adapter = null; known.clear(); last.clear() }
}

/** Pilnuje, czy telefon jest blisko, i blokuje laptop, gdy odejdzie. */
class Guard(private val node: () -> Node, private val desktop: () -> Desktop, private val log: (String) -> Unit) {
    data class Warning(val left: Int, val all: Int, val who: String)
    /** Zmienia się co sekundę podczas odliczania; null, gdy nic nie grozi. */
    @Volatile var show: (Warning?) -> Unit = {}
    private val phones = ConcurrentHashMap<String, Away>()
    @Volatile private var works = false
    @Volatile private var on = false
    @Volatile private var locked = false
    private val radio = Radio(log, { t -> node().config.let { c -> c.rules.key?.let { k -> c.peers.find { it.mine && it.kind == Kind.PHONE && Beacon.matches(k, it.id, t) }?.id } } }) { id, rssi -> away(id).heard(rssi, now()); fresh = now() }
    private fun away(id: String) = phones.getOrPut(id) { Away({ node().config.lockLevel }, { node().config.rules.warn }) }
    @Volatile private var fresh = 0L
    private fun now() = System.nanoTime() / 1_000_000

    fun near(id: String): Pair<Near, Int?> = if (!on) Near.OFF to null else if (!works) Near.NO_BLUETOOTH to null else away(id).let { it.near(now()) to it.strength(now()) }
    @Volatile private var choosing = 0L
    /** Ktoś chodzi z telefonem i szuka miejsca blokady. */
    fun measuring(id: String, on: Boolean) { if (on) choosing = now() + 8000 else { choosing = 0; away(id).arm() } }
    fun silent(id: String) { away(id).disarm() }
    /** „Zostaw odblokowany”: spokój, dopóki telefon nie wróci. */
    fun leave() { phones.values.forEach { it.disarm() }; show(null) }
    fun lockNow() { leave(); lock() }
    fun lock() { if (!desktop().lock()) desktop().notify(tr("Nie udało się zablokować laptopa", "Couldn't lock the laptop"), tr("Ten pulpit na to nie pozwala.", "This desktop doesn't allow it.")) }

    fun start() = Thread({ try { run() } catch (_: InterruptedException) {} }, "syncphone-odleglosc").apply { isDaemon = true; start() }

    private fun run() {
        var shown = false; var before = System.currentTimeMillis(); var tick = 0; var rest = 0L; var from = 0L
        fun hide() { if (shown) { shown = false; show(null) } }
        while (true) {
            Thread.sleep(1000)
            val wall = System.currentTimeMillis(); val slept = wall - before > 15_000; before = wall
            val c = node().config
            val peers = c.peers.filter { it.mine && it.kind == Kind.PHONE }
            if (!c.rules.near || peers.isEmpty()) { if (on) { on = false; radio.close(); phones.clear(); hide() }; continue }
            on = true
            // Po uśpieniu laptopa stare pomiary nic nie znaczą.
            if (slept) phones.clear()
            if (tick++ % 5 == 0) locked = desktop().locked() == true
            if (locked) { radio.scan(false); phones.values.forEach { it.disarm() }; hide(); continue }
            works = radio.ready()
            if (!works) { phones.values.forEach { it.disarm() }; hide(); continue }
            val t = now()
            // Blisko laptopa wystarczy krótki pomiar co kilka sekund: oszczędza baterię i nie zakłóca słuchawek.
            val picks = t < choosing
            val calm = !picks && peers.any { away(it.id).near(t) == Near.NEAR }
            if (!calm) { rest = 0; from = t; radio.scan(true) }
            else if (rest > 0) { if (t > rest) { rest = 0; from = t; radio.scan(true) } }
            else if (fresh > from && t - from > 3000) { rest = t + 5000; radio.scan(false) }
            else radio.scan(true)

            if (picks) { phones.values.forEach { it.disarm() }; hide(); continue }
            val steps = peers.associateWith { away(it.id).step(t) }
            val threat = steps.entries.find { it.value != Away.Step.None }
            if (threat == null || calm) { hide(); continue }
            val locks = c.rules.lock || c.rules.own.any { it.on && it.gdy == When.AWAY && it.then == Then.LOCK }
            when (val s = threat.value) {
                is Away.Step.Warn -> if (locks) { shown = true; show(Warning(s.left, s.all, threat.key.name)) }
                Away.Step.Lock -> {
                    hide(); log("telefon ${threat.key.id} odszedł")
                    if (c.rules.lock) { lock(); node().automat.log(Fired(When.AWAY, text = tr("Laptop zablokowany, telefon był daleko", "Laptop locked, the phone was far away"), at = wall)) }
                    node().automat.happened(When.AWAY)
                }
                Away.Step.None -> {}
            }
        }
    }
}
