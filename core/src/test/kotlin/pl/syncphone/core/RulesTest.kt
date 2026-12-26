package pl.syncphone.core

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.*

class RulesTest {
    private val tmp = Files.createTempDirectory("reguly").toFile()
    private inner class D(val name: String, override val kind: Kind) : Env {
        val home = File(tmp, "$name/home").apply { mkdirs() }; val log = CopyOnWriteArrayList<String>()
        @Volatile var plugged = true; @Volatile var level = 80; @Volatile var focus = false; @Volatile var signal: Int? = -60
        override val defaultName = name
        override fun defaultRoot() = File(home, "SyncPhone"); override fun downloads() = File(home, "Pobrane"); override fun allowedRoots() = listOf(home); override fun suggestions() = emptyList<Suggestion>()
        override fun charging() = plugged; override fun battery() = if (kind == Kind.PHONE) level else null
        override fun notify(title: String, text: String) { log += title }
        override fun quiet() { log += "cisza" }; override fun lock() { log += "blokada" }
        override fun setFocus(on: Boolean): Boolean { focus = on; log += "skupienie $on"; return true }
        override fun call(peer: Peer, c: PhoneCall) { log += "dzwoni ${c.state} ${c.who} ${c.canText}" }
        override fun who(number: String) = if (number == "600700800") "Ania" else null
        override fun people(text: String) = if (text == "an") List(30) { Person("An $it", "$it") } else null
        override fun callAct(what: String, text: String?): Boolean? = if (what == "stare") null else { log += "$what $text"; true }
        override fun newPhotos(since: Long) = File(home, "DCIM").listFiles()?.filter { it.lastModified() > since } ?: emptyList()
        override fun place(t: Tidy) = File(home, "Miejsca/$t"); override fun near(peer: Peer) = (if (signal == null) Near.SILENT else Near.NEAR) to signal
        override fun mirrored(from: String, app: String, title: String, text: String) { log += "$title: $text" }
        override fun beaconSilent(peer: Peer) { log += "bez Bluetooth" }
        val node = Node(File(tmp, "$name/data"), this, 0, false, 200, 100).also { it.start() }
    }
    private val pc = D("pc", Kind.COMPUTER); private val tel = D("tel", Kind.PHONE)
    @BeforeTest fun pair() { tel.node.joinByCode(pc.node.invite().replace(Regex("&a=[^&]*"), "&a=127.0.0.1")); until("para") { pc.node.peer(tel.node.id) != null && tel.node.peer(pc.node.id) != null } }
    @AfterTest fun clean() { pc.node.close(); tel.node.close(); Thread.sleep(50); tmp.deleteRecursively() }
    private fun rules(f: (Rules) -> Rules) { tel.node.automat.set(f); until("reguły po obu stronach") { pc.node.config.rules == tel.node.config.rules } }

    @Test fun `zestaw jest wspólny i wygrywa nowszy`() {
        rules { it.copy(call = true) }; assertTrue(pc.node.config.rules.call); assertNull(pc.node.config.rules.key)
        pc.node.automat.set { it.copy(lock = true) }; until("z powrotem") { tel.node.config.rules.lock }; assertEquals(32, tel.node.config.rules.key!!.length)
        // Zmiana zrobiona poza siecią dochodzi po spotkaniu.
        tel.node.automat.set { it.copy(call = false) }; until("po spotkaniu") { !pc.node.config.rules.call && pc.node.config.rules.lock }
    }

    @Test fun `własne reguły i zdarzenia z telefonu`() {
        rules { it.copy(battery = true, own = listOf(Rule("1", gdy = When.CHARGER, then = Then.QUIET), Rule("2", gdy = When.CHARGER, then = Then.LOCK, on = false), Rule("3", gdy = When.AWAY, then = Then.TELL), Rule("4", gdy = When.FILE, then = Then.FOCUS))) }
        tel.plugged = false; Thread.sleep(600); tel.plugged = true
        until("ładowarka") { "cisza" in pc.log }; assertFalse("blokada" in pc.log)
        tel.plugged = false; tel.level = 19; until("bateria") { "tel: bateria 19%" in pc.log }; Thread.sleep(700); assertEquals(1, pc.log.count { it.startsWith("tel: bateria") })
        pc.node.automat.happened(When.AWAY); until("na telefonie") { "Laptop został bez Ciebie: pc" in tel.log }
        val f = File(tel.home, "a.pdf").apply { writeText("x") }; tel.node.sendFiles(pc.node.id, listOf(FileSource(f)))
        until("skupienie z reguły na obu", 8000) { pc.focus && tel.focus }
        assertTrue(pc.node.config.fired.any { it.gdy == When.CHARGER && "ładowarki" in it.text })
    }

    @Test fun `skupienie chodzi w obie strony bez echa`() {
        pc.node.automat.focusSeen(false); tel.node.automat.focusSeen(false)
        tel.node.automat.focusSeen(true); Thread.sleep(400); assertFalse(pc.focus)
        rules { it.copy(focus = true) }
        tel.node.automat.focusSeen(false); tel.node.automat.focusSeen(true); until("włączone") { pc.focus }; pc.node.automat.focusSeen(true)
        pc.node.automat.focusSeen(false); until("wyłączone") { tel.log.lastOrNull() == "skupienie false" }; tel.node.automat.focusSeen(false)
        Thread.sleep(500); assertEquals(1, tel.log.count { it.startsWith("skupienie") })
    }

    @Test fun `połączenia`() {
        tel.node.automat.call(PhoneCall(CallState.RINGING, "Ania", true, true)); Thread.sleep(400); assertTrue(pc.log.none { it.startsWith("dzwoni") }, pc.log.toString())
        rules { it.copy(call = true) }
        tel.node.automat.call(PhoneCall(CallState.RINGING, "Ania", true, true)); until("dzwoni") { "dzwoni RINGING Ania true" in pc.log }
        pc.node.automat.callAct(tel.node.id, "sms", "Oddzwonię"); assertTrue("sms Oddzwonię" in tel.log)
        assertEquals("Telefon już nie dzwoni", assertFailsWith<SyncException> { pc.node.automat.callAct(tel.node.id, "stare") }.message)
    }

    @Test fun `kontakty z telefonu tylko przy rozmowach na laptopie`() {
        assertNull(pc.node.automat.who("600700800")); assertNull(pc.node.automat.people("an"))
        pc.node.setTalk("AA:BB:CC:DD:EE:01"); until("reguła") { tel.node.config.rules.talk }
        assertEquals("Ania", pc.node.automat.who("600700800")); assertNull(pc.node.automat.who("111"))
        assertEquals(20, pc.node.automat.people("an")!!.size); assertNull(pc.node.automat.people("bez zgody"))
        // Telefon nie może wypytywać laptopa.
        assertFailsWith<Refused> { tel.node.askPeer(pc.node.id, Msg("people", text = "an")) }
        pc.node.setTalk(null); until("koniec") { !tel.node.config.rules.talk }; assertNull(pc.node.automat.who("600700800"))
    }

    @Test fun `porządek w plikach i cofanie`() {
        fun send(n: String, text: String = n) { val f = File(tel.home, n).apply { parentFile.mkdirs(); writeText(text); setLastModified(1_765_000_000_000) }; tel.node.sendFiles(pc.node.id, listOf(FileSource(f))) }
        val down = File(pc.home, "Pobrane/SyncPhone")
        send("przed.pdf"); assertTrue(File(down, "przed.pdf").exists()); rules { it.copy(tidy = true) }
        send("umowa.pdf"); send("Screenshot_1.png"); send("IMG_1.jpg"); send("nuta.mp3"); send("dane.zip")
        val m = File(pc.home, "Miejsca")
        assertEquals(setOf("DOCS/umowa.pdf", "SHOTS/Screenshot_1.png", "PHOTOS/2025-12/IMG_1.jpg"), tree(m).keys)
        assertEquals(setOf("przed.pdf", "nuta.mp3", "dane.zip"), down.list()!!.filter { it != META }.toSet())
        send("umowa.pdf"); assertEquals(1, File(m, "DOCS").list()!!.size)
        pc.node.automat.undo(pc.node.config.moved.first { it.to.endsWith("IMG_1.jpg") }); assertTrue(File(down, "IMG_1.jpg").exists()); assertFalse(File(m, "PHOTOS/2025-12").exists())
        pc.node.addFolder("wspólny", File(m, "SHOTS"), mapOf(tel.node.id to Share(Mode.SEND)))
        send("Screenshot_2.png"); assertTrue(File(down, "Screenshot_2.png").exists())
    }

    @Test fun `zdjęcia po powrocie do domu`() {
        val dcim = File(tel.home, "DCIM").apply { mkdirs() }; File(dcim, "stare.jpg").apply { writeText("s"); setLastModified(1000) }
        tel.node.automat.homeAfter = 500; rules { it.copy(home = true) }; Thread.sleep(50)
        File(dcim, "nowe.jpg").apply { writeText("n"); setLastModified(System.currentTimeMillis() + 1000) }
        Thread.sleep(500); assertFalse(File(pc.home, "Pobrane/SyncPhone/nowe.jpg").exists())
        tel.node.automat.back(tel.node.peer(pc.node.id)!!, 1000)
        until("nowe") { File(pc.home, "Pobrane/SyncPhone/nowe.jpg").exists() }; assertFalse(File(pc.home, "Pobrane/SyncPhone/stare.jpg").exists())
        until("wpis") { pc.node.config.fired.any { it.text == "1 zdjęcie przyszło po powrocie do domu" } }
    }

    @Test fun `odległość`() {
        assertEquals(Near.NEAR, tel.node.automat.near(pc.node.id)); tel.node.automat.mark(pc.node.id); assertEquals(-59, pc.node.config.lockLevel)
        pc.signal = null; assertFailsWith<SyncException> { tel.node.automat.mark(pc.node.id) }
        var t = 0L; val a = Away({ -75 }, { 10 })
        fun run(s: Int, rssi: Int?): Away.Step { var r: Away.Step = Away.Step.None; repeat(s) { t += 1000; if (rssi != null) a.heard(rssi, t); r = a.step(t) }; return r }
        // Nigdy nie był blisko, więc nic się nie dzieje.
        assertEquals(Away.Step.None, run(60, -90)); assertEquals(Away.Step.None, run(10, -60))
        // Pojedynczy zły odczyt niczego nie zmienia.
        run(1, -95); assertEquals(Away.Step.None, run(5, -60))
        val w = run(9, -90); assertTrue(w is Away.Step.Warn, "$w"); assertEquals(Away.Step.None, run(8, -60))
        var locks = 0; repeat(60) { if (run(1, null) == Away.Step.Lock) locks++ }; assertEquals(1, locks)
        // „Zostaw odblokowany” działa aż do powrotu.
        run(10, -60); run(8, -90); a.disarm(); assertEquals(Away.Step.None, run(60, -90)); run(10, -60); assertTrue(run(9, -90) is Away.Step.Warn)
    }

    @Test fun `znak Bluetooth`() {
        val now = 1_800_000_000_000L; val b = Beacon.token("k", "id", Beacon.now(now))
        assertTrue(Beacon.matches("k", "id", b, now)); assertTrue(Beacon.matches("k", "id", b, now + 40 * 60_000)); assertFalse(Beacon.matches("k", "id", b, now + 2 * 3600_000)); assertFalse(Beacon.matches("inny", "id", b, now))
    }
}
