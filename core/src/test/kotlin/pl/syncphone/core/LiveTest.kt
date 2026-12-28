package pl.syncphone.core

import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread
import kotlin.test.*

class LiveTest {
    private val tmp = Files.createTempDirectory("syncphone").toFile()
    private val nodes = ArrayList<Node>()
    @AfterTest fun clean() { nodes.forEach { it.close() }; tmp.deleteRecursively() }

    inner class Side(name: String, k: Kind, old: Boolean = false) : LiveSide {
        val log = CopyOnWriteArrayList<String>(); val got = CopyOnWriteArrayList<Int>()
        @Volatile var answer: (Live, Feed) -> Unit = { l, f -> l.report(f, Phase.ON) }
        @Volatile var delay = 0L
        val node = Node(File(tmp, name), object : Env {
            override val kind = k; override val defaultName = name
            override fun defaultRoot() = File(tmp, "$name-r"); override fun downloads() = File(tmp, "$name-d"); override fun allowedRoots() = listOf(tmp); override fun suggestions() = emptyList<Suggestion>()
            override val live = if (old) null else this@Side
        }, 0, false, 200, 1000).also { it.start(); nodes += it }
        override fun start(l: Live, f: Feed) { log += "start $f"; answer(l, f) }
        override fun stop(l: Live, f: Feed) { log += "stop $f" }
        override fun changed(l: Live, f: Feed, on: Boolean) { log += "$f $on" }
        override fun frame(l: Live, f: Feed, flags: Int, time: Long, data: ByteArray) { if (delay > 0) Thread.sleep(delay); got += time.toInt() }
        override fun message(l: Live, m: LiveMsg) { log += "${m.t} ${m.s}" }
        override fun needKey(l: Live, f: Feed) { log += "klucz $f" }
        override fun congested(l: Live, f: Feed) { log += "wolno" }
    }
    private fun pair(a: Side, b: Side) { b.node.joinByCode(a.node.invite().replace(Regex("&a=[^&]*"), "&a=127.0.0.1")); until("para") { a.node.config.peers.size == 1 && b.node.config.peers.size == 1 } }
    private fun of(a: Side, b: Side, f: Feed) = a.node.flow.value.live[b.node.id]?.of(f) ?: FeedState()

    @Test fun `ekran na prośbę komputera, klatki, sterowanie i koniec`() {
        val pc = Side("pc", Kind.COMPUTER); val tel = Side("tel", Kind.PHONE); pair(pc, tel)
        pc.node.live.want(tel.node.id, Feed.SCREEN, true)
        until("włączony") { of(pc, tel, Feed.SCREEN).phase == Phase.ON && "SCREEN true" in pc.log }
        val l = tel.node.live.find(pc.node.id)!!
        // Bez pełnej klatki odbiorca nic by nie zobaczył.
        l.send(Feed.SCREEN, 0, 1, ByteArray(10)); l.send(Feed.SCREEN, Live.KEY, 2, ByteArray(300_000)); l.send(Feed.SCREEN, 0, 3, ByteArray(10))
        until("klatki") { pc.got.size == 2 }; assertEquals(listOf(2, 3), pc.got.toList())
        pc.node.live.find(tel.node.id)!!.send(LiveMsg("text", s = "zażółć")); until("sterowanie") { "text zażółć" in tel.log }
        l.reportControl(true, true); until("zgoda na sterowanie") { pc.node.flow.value.live[tel.node.id]!!.control }
        pc.node.live.want(tel.node.id, Feed.SCREEN, false); until("koniec") { "stop SCREEN" in tel.log && of(tel, pc, Feed.SCREEN).phase == Phase.OFF }
        until("połączenie zamknięte", 15_000) { pc.node.live.find(tel.node.id) == null && tel.node.live.find(pc.node.id) == null }
        // I jeszcze raz, od nowa.
        tel.node.live.want(pc.node.id, Feed.SCREEN, true); until("znowu") { of(pc, tel, Feed.SCREEN).phase == Phase.ON }
    }

    @Test fun `sterowanie laptopem z telefonu`() {
        val pc = Side("pc", Kind.COMPUTER); val tel = Side("tel", Kind.PHONE); pair(pc, tel); val p = pc.node.id
        pc.answer = { l, f -> l.report(f, Phase.OFF, Why.DENIED) }
        tel.node.live.want(p, Feed.CONTROL, true); until("odmowa") { of(tel, pc, Feed.CONTROL).why == Why.DENIED }
        pc.answer = { l, f -> l.report(f, Phase.ON); l.reportDesk(Desk("Bryza", playing = true, volume = .5f)); l.reportArt("abc") }
        tel.node.live.want(p, Feed.CONTROL, true)
        until("stan laptopa") { tel.node.flow.value.live[p]!!.let { it.on(Feed.CONTROL) && it.desk?.title == "Bryza" && it.art == "abc" } }
        tel.node.live.find(p)!!.send(LiveMsg("text", s = "zażółć")); until("pisanie") { "text zażółć" in pc.log }
        pc.node.setController(tel.node.id, true); pc.node.setController(tel.node.id, false)
        until("cofnięta zgoda") { "stop CONTROL" in pc.log && of(tel, pc, Feed.CONTROL).phase == Phase.OFF }
        pc.node.setController(tel.node.id, true); pc.node.disconnect(tel.node.id); assertTrue(pc.node.config.controllers.isEmpty())
    }

    @Test fun `ekran laptopa na telefonie i cofnięcie zgody`() {
        val pc = Side("pc", Kind.COMPUTER); val tel = Side("tel", Kind.PHONE); pair(pc, tel); val p = pc.node.id; val t = tel.node.id
        tel.node.live.want(p, Feed.DESKTOP, true); until("obraz") { of(tel, pc, Feed.DESKTOP).phase == Phase.ON && "DESKTOP true" in tel.log }
        val l = pc.node.live.find(t)!!
        // Klatka bez początku przepada, tak samo jak przy ekranie telefonu.
        l.send(Feed.DESKTOP, 0, 1, ByteArray(10)); l.send(Feed.DESKTOP, Live.KEY, 2, ByteArray(200_000)); l.send(Feed.DESKTOP, 0, 3, ByteArray(10))
        until("klatki") { tel.got.size == 2 }; assertEquals(listOf(2, 3), tel.got.toList())
        tel.node.live.find(p)!!.send(LiveMsg("key", Feed.DESKTOP)); until("pełna klatka na prośbę") { pc.log.count { it == "klucz DESKTOP" } > 0 }
        pc.node.setViewer(t); assertTrue(t in pc.node.config.viewers && t in pc.node.config.controllers)
        pc.node.setController(t, false); until("cofnięta zgoda") { "stop DESKTOP" in pc.log && of(tel, pc, Feed.DESKTOP).phase == Phase.OFF }; assertTrue(pc.node.config.viewers.isEmpty())
    }

    @Test fun `laptop bez podglądu ekranu milczy, a telefon mówi o aktualizacji`() {
        val pc = Side("pc", Kind.COMPUTER, old = true); val tel = Side("tel", Kind.PHONE); pair(pc, tel)
        tel.node.live.want(pc.node.id, Feed.DESKTOP, true); until("stary laptop") { of(tel, pc, Feed.DESKTOP).why == Why.UNSUPPORTED }
    }

    @Test fun `odmowa, blokada telefonu i ponowienie`() {
        val pc = Side("pc", Kind.COMPUTER); val tel = Side("tel", Kind.PHONE); pair(pc, tel); val t = tel.node.id
        tel.answer = { l, f -> l.report(f, Phase.OFF, Why.DENIED) }
        pc.node.live.want(t, Feed.SCREEN, true); until("odmowa") { of(pc, tel, Feed.SCREEN).why == Why.DENIED }
        tel.answer = { l, f -> l.report(f, Phase.ON) }
        pc.node.live.want(t, Feed.SCREEN, true); until("zgoda") { of(pc, tel, Feed.SCREEN).phase == Phase.ON }
        tel.node.live.find(pc.node.id)!!.report(Feed.SCREEN, Phase.OFF, Why.LOCKED)
        until("blokada") { of(pc, tel, Feed.SCREEN).let { it.phase == Phase.OFF && it.why == Why.LOCKED } }; assertTrue("SCREEN false" in pc.log)
        pc.node.live.want(t, Feed.SCREEN, true); until("znowu") { of(pc, tel, Feed.SCREEN).phase == Phase.ON }
    }

    @Test fun `aplikacja w telefonie zamknięta przez system kończy obraz na komputerze`() {
        val pc = Side("pc", Kind.COMPUTER); val tel = Side("tel", Kind.PHONE); pair(pc, tel); val t = tel.node.id
        pc.node.live.want(t, Feed.SCREEN, true); until("zgoda") { of(pc, tel, Feed.SCREEN).phase == Phase.ON && "SCREEN true" in pc.log }
        // Nowy proces w telefonie nic nie pamięta.
        tel.node.live.edit(pc.node.id) { LiveState() }; tel.node.live.drop(tel.node.live.find(pc.node.id)!!)
        until("koniec") { of(pc, tel, Feed.SCREEN).let { it.phase == Phase.OFF && it.why == Why.LOST } }; assertTrue("SCREEN false" in pc.log)
    }

    @Test fun `kamera z mikrofonem i jej ustawienia`() {
        val pc = Side("pc", Kind.COMPUTER); val tel = Side("tel", Kind.PHONE); pair(pc, tel); val t = tel.node.id
        pc.node.live.want(t, Feed.CAMERA, true); pc.node.live.want(t, Feed.MIC, true)
        until("obie") { of(pc, tel, Feed.CAMERA).phase == Phase.ON && of(pc, tel, Feed.MIC).phase == Phase.ON && "CAMERA true" in pc.log }
        val l = tel.node.live.find(pc.node.id)!!
        l.reportCam(Cam(lenses = listOf(0, 2))); until("ustawienia") { pc.node.flow.value.live[t]!!.cam?.lenses == listOf(0, 2) }
        pc.node.live.find(t)!!.setCam(Cam(lens = 2)); until("prośba o zmianę") { tel.log.any { it.startsWith("setcam") && "\"lens\":2" in it } }
        l.send(Feed.CAMERA, Live.KEY or (3 shl Live.TURN) or Live.MIRROR, 5, ByteArray(9)); until("klatka") { 5 in pc.got }
        // Po zerwaniu połączenia komputer ma dostać ustawienia jeszcze raz.
        pc.node.live.edit(t) { it.copy(cam = null) }; tel.node.live.drop(l); until("ustawienia po powrocie") { pc.node.flow.value.live[t]!!.cam?.lenses == listOf(0, 2) }
        pc.node.live.want(t, Feed.CAMERA, false); until("koniec") { "stop CAMERA" in tel.log }; assertEquals(Phase.ON, of(tel, pc, Feed.MIC).phase)
    }

    @Test fun `dźwięk gra tylko w jedną stronę`() {
        val pc = Side("pc", Kind.COMPUTER); val tel = Side("tel", Kind.PHONE); pair(pc, tel)
        tel.node.live.want(pc.node.id, Feed.COMPUTER_SOUND, true); until("komputer gra") { of(tel, pc, Feed.COMPUTER_SOUND).phase == Phase.ON }; assertTrue("start COMPUTER_SOUND" in pc.log)
        tel.node.live.want(pc.node.id, Feed.PHONE_SOUND, true)
        until("telefon gra") { of(pc, tel, Feed.PHONE_SOUND).phase == Phase.ON && of(pc, tel, Feed.COMPUTER_SOUND).phase == Phase.OFF && "stop COMPUTER_SOUND" in pc.log }
        pc.node.live.want(tel.node.id, Feed.COMPUTER_SOUND, true)
        until("znowu komputer") { of(tel, pc, Feed.COMPUTER_SOUND).phase == Phase.ON && of(tel, pc, Feed.PHONE_SOUND).phase == Phase.OFF && "stop PHONE_SOUND" in tel.log }
    }

    /** Pośrednik, w którym można zerwać połączenia. */
    private class Wire(val to: Int) { val s = ServerSocket(0); val open = CopyOnWriteArrayList<Socket>(); @Volatile var down = false
        init { thread(isDaemon = true) { while (true) { val a = try { s.accept() } catch (_: Exception) { break }; if (down) { a.close(); continue }; val b = Socket("127.0.0.1", to); open += a; open += b
            for ((i, o) in listOf(a to b, b to a)) thread(isDaemon = true) { try { i.getInputStream().copyTo(o.getOutputStream(), 4096) } catch (_: Exception) {}; a.close(); b.close() } } } }
        fun cut() { open.forEach { it.close() }; open.clear() } }

    @Test fun `krótkie zerwanie sieci nie wymaga nowej zgody, długie kończy`() {
        val pc = Side("pc", Kind.COMPUTER); val tel = Side("tel", Kind.PHONE)
        val w = Wire(tel.node.port)
        pc.node.joinByCode(tel.node.invite().replace(Regex("&a=[^&]*"), "&a=127.0.0.1").replace(Regex("&p=\\d+"), "&p=${w.s.localPort}"))
        until("para") { tel.node.config.peers.size == 1 }
        val c = File(File(tmp, "tel"), "config.json"); assertTrue(c.exists())
        pc.node.live.want(tel.node.id, Feed.SCREEN, true); until("włączony") { of(pc, tel, Feed.SCREEN).phase == Phase.ON }
        w.cut()
        until("wrócił") { tel.log.count { it == "klucz SCREEN" } >= 1 && !pc.node.flow.value.live[tel.node.id]!!.lost && tel.node.live.find(pc.node.id)!!.connected }
        assertEquals(1, tel.log.count { it == "start SCREEN" }); assertFalse("stop SCREEN" in tel.log)
        tel.node.live.find(pc.node.id)!!.send(Feed.SCREEN, Live.KEY, 7, ByteArray(5)); until("klatka po powrocie") { 7 in pc.got }
        // Komputer znika na dobre.
        pc.node.close(); until("telefon przestał nagrywać", 40_000) { "stop SCREEN" in tel.log && of(tel, pc, Feed.SCREEN).why != null }
    }

    @Test fun `zapchana sieć gubi stare klatki zamiast się spóźniać`() {
        val pc = Side("pc", Kind.COMPUTER); val tel = Side("tel", Kind.PHONE); pair(pc, tel)
        pc.node.live.want(tel.node.id, Feed.SCREEN, true); until("włączony") { of(pc, tel, Feed.SCREEN).phase == Phase.ON }
        val l = tel.node.live.find(pc.node.id)!!; pc.delay = 40
        for (i in 1..200) { l.send(Feed.SCREEN, if (i % 20 == 1) Live.KEY else 0, i.toLong(), ByteArray(200_000)); Thread.sleep(10) }
        assertTrue("wolno" in tel.log); pc.delay = 0
        l.send(Feed.SCREEN, Live.KEY, 999, ByteArray(5)); until("najnowsza") { 999 in pc.got }
        assertTrue(pc.got.size < 200); assertEquals(pc.got.sorted(), pc.got.toList())
    }

    @Test fun `obie strony włączają naraz, a starsza wersja mówi, że nie umie`() {
        val pc = Side("pc", Kind.COMPUTER); val tel = Side("tel", Kind.PHONE); pair(pc, tel)
        repeat(4) {
            val a = thread { pc.node.live.want(tel.node.id, Feed.SCREEN, true) }; val b = thread { tel.node.live.want(pc.node.id, Feed.COMPUTER_SOUND, true) }; a.join(); b.join()
            until("oba") { listOf(pc to tel, tel to pc).all { (x, y) -> of(x, y, Feed.SCREEN).phase == Phase.ON && of(x, y, Feed.COMPUTER_SOUND).phase == Phase.ON } }
            pc.node.live.want(tel.node.id, Feed.SCREEN, false); tel.node.live.want(pc.node.id, Feed.COMPUTER_SOUND, false)
            until("oba wyłączone") { listOf(pc to tel, tel to pc).all { (x, y) -> x.node.flow.value.live[y.node.id]!!.busy.not() } }
            if (it % 2 == 0) until("zamknięte") { pc.node.live.find(tel.node.id) == null }
        }
        val old = Side("stary", Kind.PHONE, old = true); old.node.joinByCode(pc.node.invite().replace(Regex("&a=[^&]*"), "&a=127.0.0.1")); until("para") { pc.node.config.peers.size == 2 }
        pc.node.live.want(old.node.id, Feed.SCREEN, true); until("nie umie") { of(pc, old, Feed.SCREEN).why == Why.UNSUPPORTED }
    }
}
