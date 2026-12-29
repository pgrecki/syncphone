package pl.syncphone.core

import java.io.ByteArrayInputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random
import kotlin.test.*

class Dev(val dir: File, val label: String, kind: Kind = Kind.COMPUTER, discover: Boolean = false, private val tls: java.security.Provider? = null) {
    val home = File(dir, "home").apply { mkdirs() }
    @Volatile var hush = false; @Volatile var locked = false
    val notes = CopyOnWriteArrayList<String>(); val logs = CopyOnWriteArrayList<String>()
    @Volatile var clip = ""
    @Volatile var charging = true
    val env = object : Env {
        override val kind = kind
        override val defaultName = label
        override fun defaultRoot() = File(home, "SyncPhone")
        override fun downloads() = File(home, "Pobrane")
        override fun allowedRoots() = listOf(home)
        override fun suggestions() = listOf(Suggestion("Aparat", File(home, "DCIM").path, 1, true))
        override fun charging() = this@Dev.charging
        override fun setClipboard(text: String) { clip = text }
        override fun battery() = if (kind == Kind.PHONE) 73 else null
        override fun quietNow() = if (kind == Kind.PHONE) hush else null
        override fun setQuiet(on: Boolean): Boolean { if (kind != Kind.PHONE || locked) return false; hush = on; return true }
        override fun stopRing() { notes += "cisza" }
        override fun ring(from: String): Boolean { if (kind != Kind.PHONE) return false; notes += "dzwoni: $from"; return true }
        override fun log(text: String) { logs += text }
        override fun openLink(from: String, url: String) { notes += "link: $url" }
        override fun phoneNote(peer: Peer, n: PhoneNote) { notes += "telefon: ${n.key}/${n.app}/${n.title}/${n.text}/${n.reply}/${n.kind}" }
        override fun phoneNoteGone(peer: Peer, key: String) { notes += "zniknęło: $key" }
        override fun answerNote(key: String, text: String): Boolean { if (key == "stare") return false; notes += "odpowiedź: $key/$text"; return true }
        override fun mirrored(peer: Peer, n: DeskNote) { notes += "lustro: ${n.app}/${n.title}/${n.text}" + if (n.key == null) "" else "/${n.key}/${n.acts}/${n.open}" }
        override fun mirroredGone(peer: Peer, key: String) { notes += "zamknięte: $key" }
        override fun pressNote(key: String, act: Int, label: String): Boolean { if (key == "stare") return false; notes += "naciśnięte: $key/$act/$label"; return true }
        override fun notify(title: String, text: String) { notes += "$title: $text" }
    }
    private val discover = discover
    var node = make()
    private fun make() = Node(File(dir, "data"), env, 0, discover, 200, 100, tls).also { it.start() }
    fun restart() { node.close(); Thread.sleep(100); node = make() }
    fun peer(o: Dev) = node.peer(o.node.id)
}

fun until(what: String, ms: Long = 20_000, f: () -> Boolean) {
    val end = System.currentTimeMillis() + ms
    while (System.currentTimeMillis() < end) { if (try { f() } catch (_: Exception) { false }) return; Thread.sleep(30) }
    fail("Nie doczekano się: $what")
}

fun tree(d: File): Map<String, String> = d.walkTopDown().onEnter { it.name != META }.filter { it.isFile }.associate { it.relativeTo(d).path to it.readText() }

class NodeTest {
    private val tmp = Files.createTempDirectory("syncphone").toFile()
    private val devs = ArrayList<Dev>()
    private fun dev(n: String, kind: Kind = Kind.COMPUTER, discover: Boolean = false) = Dev(File(tmp, n), n, kind, discover).also { devs += it }
    private fun pair(a: Dev, b: Dev) { b.node.joinByCode(local(a.node.invite())); until("para") { a.peer(b) != null && b.peer(a) != null } }
    private fun local(s: String) = s.replace(Regex("&a=[^&]*"), "&a=127.0.0.1")
    @AfterTest fun clean() { devs.forEach { it.node.close() }; Thread.sleep(50); tmp.deleteRecursively() }

    private fun shared(a: Dev, b: Dev, mode: Mode = Mode.BOTH, keep: Boolean = true): Triple<String, File, File> {
        val x = File(a.home, "Wspolny").apply { mkdirs() }; val y = File(b.home, "Tu/Wspolny")
        val id = a.node.addFolder("Wspolny", x, mapOf(b.node.id to Share(mode, keep, remotePath = y.path)))
        until("folder po drugiej stronie") { b.node.folder(id) != null }
        return Triple(id, x, y)
    }

    @Test fun `powiadomienia z komputera, link, dzwonek i bateria`() {
        val pc = dev("pc"); val tel = dev("tel", Kind.PHONE); pair(pc, tel); val t = tel.node.id
        until("bateria") { pc.node.flow.value.battery[t] == 73 }; assertTrue(tel.node.flow.value.battery.isEmpty())
        pc.node.mirror(DeskNote("Poczta", "Ala", "cicho")); pc.node.setMirror(true)
        pc.node.mirror(DeskNote("Poczta", "Ala", "hej")); pc.node.mirror(DeskNote("Poczta", "Ala", "hej"))
        until("powiadomienie") { "lustro: Poczta/Ala/hej" in tel.notes }
        pc.node.setMirrorMuted("Poczta", true); pc.node.mirror(DeskNote("Poczta", "Ala", "wyciszone")); pc.node.mirror(DeskNote("Kalendarz", "Spotkanie", ""))
        until("drugie") { "lustro: Kalendarz/Spotkanie/" in tel.notes }
        assertEquals(2, tel.notes.count { it.startsWith("lustro") }); assertEquals(listOf("Kalendarz", "Poczta"), pc.node.config.mirrorApps)
        // Telefon poza siecią: powiadomienie poczeka i dojdzie po powrocie.
        tel.node.close(); until("poza siecią") { t !in pc.node.flow.value.online }
        pc.node.mirror(DeskNote("Kalendarz", "Później", "")); tel.restart()
        until("zaległe") { "lustro: Kalendarz/Później/" in tel.notes }
        tel.node.setShowMirrored(false); pc.node.mirror(DeskNote("Kalendarz", "Ukryte", "")); pc.node.ring(t)
        until("dzwonek") { "dzwoni: pc" in tel.notes }; assertTrue(tel.notes.none { "Ukryte" in it })
        assertFailsWith<SyncException> { tel.node.ring(pc.node.id) }
        pc.node.stopRing(t); assertTrue("cisza" in tel.notes)
        // Wyciszenie z laptopa widać od razu, a zmianę na samym telefonie po najbliższym odezwaniu.
        until("głośny") { pc.node.flow.value.quiet[t] == false }; assertTrue(tel.node.flow.value.quiet.isEmpty())
        pc.node.mute(t, true); assertTrue(tel.hush); assertEquals(true, pc.node.flow.value.quiet[t])
        tel.hush = false; until("głośny na telefonie") { pc.node.flow.value.quiet[t] == false }
        tel.locked = true; assertFailsWith<SyncException> { pc.node.mute(t, true) }; assertEquals(false, pc.node.flow.value.quiet[t])
        assertFailsWith<SyncException> { tel.node.mute(pc.node.id, true) }
        tel.node.sendLink(pc.node.id, "https://example.org/a?b=1"); until("link") { "link: https://example.org/a?b=1" in pc.notes }
        for (bad in listOf("file:///etc/passwd", "javascript:alert(1)", "https://a b")) assertFailsWith<SyncException> { tel.node.sendLink(pc.node.id, bad) }
    }

    @Test fun `przyciski powiadomienia z komputera`() {
        val pc = dev("pc"); val tel = dev("tel", Kind.PHONE); pair(pc, tel); val l = pc.node.id; pc.node.setMirror(true)
        val n = DeskNote("Poczta", "Ala", "hej", "n1", listOf("Odpowiedz", "Usuń"), true)
        pc.node.mirror(n); pc.node.mirror(n.copy(title = "Ola", key = "stare")); pc.node.mirror(n.copy(title = "Ela", key = "n2", acts = emptyList(), open = false))
        until("przyciski") { "lustro: Poczta/Ala/hej/n1/[Odpowiedz, Usuń]/true" in tel.notes && "lustro: Poczta/Ela/hej" in tel.notes }
        tel.node.pressNote(l, "n1", 1, "Usuń"); assertTrue("naciśnięte: n1/1/Usuń" in pc.notes)
        // Telefon może nacisnąć tylko to, co dostał i co laptop jeszcze pokazuje.
        for (bad in listOf("stare", "n2", "obce")) assertFailsWith<Gone> { tel.node.pressNote(l, bad, 0, "Odpowiedz") }
        assertFailsWith<SyncException> { pc.node.pressNote(tel.node.id, "n1", 0, "Odpowiedz") }
        pc.node.mirrorGone("n1"); pc.node.mirrorGone("n2"); until("zamknięte") { "zamknięte: n1" in tel.notes }
        assertFailsWith<Gone> { tel.node.pressNote(l, "n1", 0, "Odpowiedz") }; assertTrue("zamknięte: n2" !in tel.notes)
        pc.node.setMirror(false); assertFailsWith<SyncException> { tel.node.pressNote(l, "stare", 0, "Odpowiedz") }
        assertEquals(1, pc.notes.count { it.startsWith("naciśnięte") })
    }

    /** Zapisuje każdy postęp folderu, jaki zobaczyłby ekran. */
    private fun watch(d: Dev, id: String, seen: MutableList<Progress?>): Thread { val n = d.node; return kotlin.concurrent.thread(isDaemon = true) { var last: Progress? = null
        try { while (true) { val x = n.flow.value.status[id]?.progress; if (x != last) { seen += x; last = x }; Thread.sleep(2) } } catch (_: InterruptedException) {} } }

    @Test fun `postęp obejmuje cały folder na obu ekranach i nie cofa się po zerwaniu sieci`() {
        val pc = dev("pc"); val tel = dev("tel", Kind.PHONE); pair(pc, tel); val (id, x, y) = shared(tel, pc)
        until("pusty") { tel.node.flow.value.status[id]?.lastSync?.isNotEmpty() == true }
        val n = 180; val r = java.util.Random(7); tel.node.setPaused(true)
        for (i in 0 until n) File(x, "%03d.jpg".format(i)).writeBytes(ByteArray(if (i % 3 == 0) 9_000_000 else 1_500_000).also(r::nextBytes))
        val a = CopyOnWriteArrayList<Progress?>(); val b = CopyOnWriteArrayList<Progress?>(); val t = listOf(watch(tel, id, a), watch(pc, id, b))
        tel.node.setPaused(false)
        until("połowa", 60_000) { (tel.node.flow.value.status[id]?.progress?.filesDone ?: 0) > n / 3 }
        tel.node.dropConnections(); pc.node.dropConnections()
        until("wszystko", 90_000) { y.listFiles()!!.count { it.name.endsWith(".jpg") } == n && a.last() == null && b.last() == null }
        t.forEach { it.interrupt() }
        assertTrue((tel.logs + pc.logs).any { it.startsWith("synchronizacja przerwana") }, "nie było przerwy")
        for ((who, l) in listOf("telefon" to a, "laptop" to b)) {
            val p = l.filterNotNull(); assertTrue(p.size > 4, "$who: ${p.size}")
            assertEquals(1, l.dropLastWhile { it == null }.dropWhile { it == null }.let { m -> m.count { it == null } + 1 }, "$who: pasek znikał")
            assertTrue(p.all { it.filesTotal == n }, "$who: ${p.map { it.filesTotal }.distinct()}")
            p.zipWithNext { u, v -> assertTrue(v.fraction >= u.fraction && v.filesDone >= u.filesDone, "$who: $u -> $v") }
        }
    }

    @Test fun `powiadomienia z telefonu, odpowiedz i zniknięcie`() {
        val pc = dev("pc"); val tel = dev("tel", Kind.PHONE); pair(pc, tel); val t = tel.node.id
        val n = PhoneNote("k1", "WhatsApp", "Ania", "Będziesz?", true, NoteKind.MESSAGE)
        tel.node.sendNote(n); assertFailsWith<SyncException> { pc.node.answerNote(t, "k1", "nie wolno, wyłączone") }
        tel.node.setNotes(true); tel.node.sendNote(n)
        until("doszło") { "telefon: k1/WhatsApp/Ania/Będziesz?/true/MESSAGE" in pc.notes }
        pc.node.answerNote(t, "k1", "Tak"); assertTrue("odpowiedź: k1/Tak" in tel.notes)
        assertTrue(assertFailsWith<SyncException> { pc.node.answerNote(t, "stare", "x") }.message!!.contains("nie ma już"))
        for (i in 1..5) tel.node.sendNote(n.copy(text = "wersja $i")); tel.node.noteGone("k1")
        until("zniknęło") { "zniknęło: k1" in pc.notes }; assertEquals("zniknęło: k1", pc.notes.last { "k1" in it && !it.startsWith("odp") })
        pc.node.setShowMirrored(false); tel.node.sendNote(n.copy(key = "k2")); Thread.sleep(500); assertTrue(pc.notes.none { "telefon: k2" in it })
        assertEquals(1, pc.notes.count { "Będziesz" in it })
    }

    @Test fun `automatyczny folder jest taki sam po obu stronach`() {
        val pc = dev("pc"); val tel = dev("tel", Kind.PHONE); pair(pc, tel); val p = pc.node.id; val t = tel.node.id
        val at = File(tel.home, "DCIM").apply { mkdirs() }; File(at, "a.txt").writeText("a")
        val id = tel.node.addFolder("Aparat", at, mapOf(p to Share(Mode.SEND)))
        until("kopia") { pc.node.folder(id)?.let { File(it.path, "a.txt").exists() } == true }; val there = File(pc.node.folder(id)!!.path)
        // W jedną stronę plik z laptopa nie wraca do telefonu; automat to zmienia.
        File(there, "b.txt").writeText("b"); Thread.sleep(1500); assertFalse(File(at, "b.txt").exists())
        pc.node.setAutomatic(id, true)
        until("w drugą stronę") { File(at, "b.txt").exists() }; until("tryb") { tel.node.folder(id)!!.shares[p]!!.mode == Mode.BOTH }
        File(at, "a.txt").delete(); until("usunięcie") { !File(there, "a.txt").exists() }; assertEquals(1, pc.node.trash(id).size)
        until("miejsca") { tel.node.folder(id)!!.shares[p]!!.place == there.path && pc.node.folder(id)!!.shares[t]!!.place == at.path }
        val sent = tel.node.flow.value.recent; assertTrue(sent.any { it.path.endsWith("a.txt") && it.sent } || sent.any { it.path.endsWith("b.txt") && !it.sent })
        assertTrue(pc.node.flow.value.recent.any { it.path.endsWith("b.txt") && it.sent && it.kind == Kind.PHONE })
        // Usunięcie w galerii to dla Androida zmiana nazwy na ukrytą; śladów systemu nie przenosimy.
        assertTrue(File(at, "b.txt").renameTo(File(at, ".trashed-1799999999-b.txt"))); File(at, ".thumbnails").mkdirs(); File(at, ".thumbnails/x").writeText("x")
        until("kosz galerii") { !File(there, "b.txt").exists() }; Thread.sleep(1000); assertTrue(there.list()!!.none { it.startsWith(".t") }); assertEquals(2, pc.node.trash(id).size)
        File(at, ".trashed-1799999999-b.txt").renameTo(File(at, "b.txt")); until("przywrócenie") { File(there, "b.txt").exists() }
        // Bez automatu nic nie idzie samo, z żadnej strony, dopóki ktoś nie poprosi.
        tel.node.setAutomatic(id, false); until("ręcznie") { pc.node.folder(id)!!.manual }
        File(there, "c.txt").writeText("c"); File(at, "d.txt").writeText("d"); Thread.sleep(2500); assertFalse(File(at, "c.txt").exists() || File(there, "d.txt").exists())
        pc.node.syncFolder(id); until("na życzenie") { File(at, "c.txt").exists() && File(there, "d.txt").exists() }
        File(there, "e.txt").writeText("e"); Thread.sleep(2500); assertFalse(File(at, "e.txt").exists())
        tel.node.setAutomatic(id, true); until("znowu samo") { File(at, "e.txt").exists() && !pc.node.folder(id)!!.manual }
    }

    @Test fun `obca osoba nie zadzwoni, nie otworzy linku i nie dostanie powiadomien`() {
        val a = dev("a"); val b = dev("b", Kind.PHONE); val d = File(a.home, "F").apply { mkdirs() }; val id = a.node.addFolder("F", d, emptyMap())
        b.node.joinByCode(local(a.node.invite(id))); until("osoba") { a.peer(b)?.mine == false }
        assertFailsWith<SyncException> { a.node.ring(b.node.id) }; assertFailsWith<SyncException> { b.node.sendLink(a.node.id, "https://example.org") }
        a.node.setMirror(true); a.node.mirror(DeskNote("X", "tajne", "")); Thread.sleep(500); assertTrue(b.notes.none { "tajne" in it })
    }

    @Test fun `druga strona, która jeszcze nas nie zapisała, nie zrywa połączenia`() {
        val a = dev("a"); val dir = File(tmp, "obcy").apply { mkdirs() }; val me = Identity.loadOrCreate(dir)
        java.net.ServerSocket(0).use { srv ->
            val asked = java.util.concurrent.atomic.AtomicInteger()
            Thread { try { while (true) { val s = srv.accept(); val t = me.ssl.socketFactory.createSocket(s, null, s.port, true) as javax.net.ssl.SSLSocket; t.useClientMode = false; t.needClientAuth = true
                Conn(t).use { c -> try { c.receive(); c.send(Msg("err", err = "unpaired")); asked.incrementAndGet() } catch (_: java.io.IOException) {} } } } catch (_: java.io.IOException) {} }.apply { isDaemon = true; start() }
            val i = Invite.parse(local(a.node.invite()))!!
            Conn.open(me, "127.0.0.1", i.port).use { it.ask(Msg("pair", token = i.token, name = "obcy", kind = Kind.PHONE, port = srv.localPort)) }
            until("pytanie") { asked.get() > 0 }; Thread.sleep(300); assertNotNull(a.node.peer(me.id))
        }
    }

    @Test fun `parowanie przetrwa restart i dziala w obie strony`() {
        val a = dev("a"); val b = dev("b", Kind.PHONE); pair(a, b)
        assertTrue(a.peer(b)!!.mine); assertEquals(Kind.PHONE, a.peer(b)!!.kind)
        val (_, x, y) = shared(a, b)
        a.restart()
        assertEquals("b", a.peer(b)!!.name)
        // Po restarcie a ma inny port, więc b dowiaduje się o nim od a.
        until("znowu w sieci") { b.node.id in a.node.flow.value.online && a.node.id in b.node.flow.value.online }
        File(x, "po.txt").writeText("x"); until("plik") { File(y, "po.txt").exists() }
    }

    @Test fun `telefon z biblioteka TLS Androida rozmawia z komputerem`() {
        val a = dev("a"); val b = Dev(File(tmp, "b"), "b", Kind.PHONE, tls = org.conscrypt.Conscrypt.newProvider()).also { devs += it }
        pair(a, b); val (_, x, y) = shared(a, b)
        File(x, "z komputera").writeText("1"); File(y, "z telefonu").writeText("2"); until("obie strony") { tree(x).size == 2 && tree(x) == tree(y) }
        // Drugi kierunek: telefon pokazuje kod, komputer się łączy.
        a.node.disconnect(b.node.id); until("rozłączone") { b.peer(a) == null }
        pair(b, a); assertTrue(b.peer(a)!!.mine)
    }

    @Test fun `wystarczy polaczenie w jedna strone`() {
        val a = dev("a"); val b = dev("b"); pair(a, b); val (_, x, y) = shared(a, b)
        until("gotowe") { a.node.flow.value.status.values.any { it.lastSync.isNotEmpty() } }
        // Zapora: a nie może połączyć się z b, bo zna zły port. b dzwoni do a i podaje port 1.
        val blocked = Identity.loadOrCreate(File(b.dir, "data"))
        fun block() = Conn.open(blocked, "127.0.0.1", a.node.port).use { it.ask(Msg("ping", name = "b", port = 1)) }
        val t = kotlin.concurrent.thread(isDaemon = true) { while (true) try { block(); Thread.sleep(5) } catch (_: Exception) { break } }
        Thread.sleep(300); File(x, "nowy").writeText("1"); until("plik mimo zapory") { File(y, "nowy").exists() }
        val z = File(a.home, "Drugi").apply { mkdirs() }; val id = a.node.addFolder("Drugi", z, mapOf(b.node.id to Share(Mode.BOTH))); until("folder mimo zapory") { b.node.folder(id) != null }; t.interrupt()
    }

    @Test fun `kod QR dziala raz i nie dziala cudzy`() {
        val a = dev("a"); val b = dev("b"); val c = dev("c")
        val code = local(a.node.invite()); b.node.joinByCode(code)
        assertFailsWith<SyncException> { c.node.joinByCode(code) }
        assertFailsWith<SyncException> { c.node.joinByCode(local(a.node.invite()).replace(Regex("i=[0-9a-f]+"), "i=" + "0".repeat(64))) }
        assertFailsWith<SyncException> { c.node.joinByCode("https://example.com") }
        assertNull(a.peer(c)); assertNull(c.peer(a))
    }

    @Test fun `rozlaczenie dociera do drugiej strony i zostawia pliki`() {
        val a = dev("a"); val b = dev("b"); pair(a, b)
        val (_, x, y) = shared(a, b); File(x, "f").writeText("1"); until("plik") { File(y, "f").exists() }
        a.node.disconnect(b.node.id)
        until("rozłączone") { b.peer(a) == null }
        assertEquals("1", File(y, "f").readText()); assertEquals("1", File(x, "f").readText())
        File(x, "g").writeText("2"); Thread.sleep(800); assertFalse(File(y, "g").exists())
    }

    @Test fun `laczenie z listy wymaga tego samego kodu i zgody obu`() {
        val a = dev("a"); val b = dev("b")
        val n = Nearby(a.node.id, "a", Kind.COMPUTER, "127.0.0.1", a.node.port)
        assertFailsWith<SyncException> { b.node.joinNearby(n) }
        a.node.setVisible(true)
        for (agree in listOf(false, true)) {
            val t = java.util.concurrent.CompletableFuture.supplyAsync { b.node.joinNearby(n) }
            until("kody") { a.node.flow.value.pairing != null && b.node.flow.value.pairing != null }
            assertEquals(a.node.flow.value.pairing!!.code, b.node.flow.value.pairing!!.code)
            b.node.answerPairing(true); a.node.answerPairing(agree)
            assertEquals(agree, t.get() != null)
            until("koniec") { a.node.flow.value.pairing == null && b.node.flow.value.pairing == null }
            assertEquals(agree, a.peer(b) != null)
        }
    }

    @Test fun `zmiany nazwy podfoldery usuwanie i kosz`() {
        val a = dev("a"); val b = dev("b"); pair(a, b)
        val (id, x, y) = shared(a, b)
        File(x, "zdjęcia/lato ☀").mkdirs(); File(x, "zdjęcia/lato ☀/ź\n%.txt").writeText("żółć"); File(x, "pusty").writeText("")
        until("kopie") { tree(x) == tree(y) && tree(y).size == 2 }
        File(y, "zdjęcia/lato ☀/ź\n%.txt").writeText("nowa treść"); until("zmiana wraca") { tree(x) == tree(y) && "nowa treść" in tree(x).values }
        File(x, "pusty").renameTo(File(x, "inny")); until("nazwa") { File(y, "inny").exists() && !File(y, "pusty").exists() }
        File(x, "zdjęcia").deleteRecursively(); until("usunięcie") { !File(y, "zdjęcia").exists() }
        val t = b.node.trash(id).single { it.path.startsWith("zdj") }; assertEquals("nowa treść", t.file.readText())
        b.node.restore(id, t); until("przywrócone u obu") { "nowa treść" in tree(x).values && tree(x) == tree(y) }
    }

    @Test fun `dwie wersje zostaja u obu`() {
        val a = dev("a"); val b = dev("b"); pair(a, b)
        val (id, x, y) = shared(a, b); File(x, "f.txt").writeText("0"); until("start") { tree(x) == tree(y) && tree(y).isNotEmpty() }
        a.node.setPaused(true); b.node.setPaused(true); Thread.sleep(400)
        File(x, "f.txt").writeText("od a"); File(y, "f.txt").writeText("od b!"); File(y, "f.txt").setLastModified(System.currentTimeMillis() + 5000)
        a.node.setPaused(false); b.node.setPaused(false)
        until("obie wersje") { tree(x) == tree(y) && tree(x).values.toSet() == setOf("od a", "od b!") }
        assertEquals("od b!", File(x, "f.txt").readText())
        until("obie strony wiedzą") { a.node.config.conflicts.size == 1 && b.node.config.conflicts.size == 1 }
        a.node.resolveConflict(a.node.config.conflicts.single(), false)
        until("wybrana wersja") { tree(x) == mapOf("f.txt" to "od a") && tree(x) == tree(y) }
        assertTrue(a.node.trash(id).any { it.file.readText() == "od b!" })
    }

    @Test fun `folder jednokierunkowy`() {
        val a = dev("a"); val b = dev("b"); pair(a, b)
        val (_, x, y) = shared(a, b, Mode.SEND)
        File(x, "1").writeText("1"); File(x, "2").writeText("2"); until("kopie") { tree(y).size == 2 }
        File(x, "1").delete(); File(y, "u odbiorcy").writeText("moje"); File(y, "2").writeText("popsute"); Thread.sleep(1000)
        assertEquals("1", File(y, "1").readText()); assertEquals(setOf("2"), tree(x).keys); assertEquals("2", File(x, "2").readText())
        File(x, "2").writeText("nowsze"); until("nowa wersja") { File(y, "2").readText() == "nowsze" }
        until("wersja odbiorcy obok") { "popsute" in tree(y).values }; assertEquals(setOf("2"), tree(x).keys)
    }

    @Test fun `osoba ogladajaca nie moze zapisac ani podniesc uprawnien`() {
        val a = dev("a"); val b = dev("Ania")
        val x = File(a.home, "W").apply { mkdirs() }; File(x, "f").writeText("1")
        val id = a.node.addFolder("W", x, emptyMap())
        b.node.joinByCode(local(a.node.invite(id)))
        until("prośba") { b.node.config.offers.size == 1 }
        assertFalse(a.peer(b)!!.mine); assertFalse(b.peer(a)!!.mine); assertNull(b.node.folder(id))
        b.node.acceptOffer(id); val y = File(b.node.folder(id)!!.path)
        until("plik") { File(y, "f").exists() }
        File(y, "od Ani").writeText("hej"); until("dodane") { File(x, "od Ani").exists() }
        a.node.share(id, b.node.id, Mode.SEND)
        until("tylko ogląda") { b.node.folder(id)!!.shares[a.node.id]!!.mode == Mode.RECEIVE }
        File(y, "nie").writeText("x"); File(y, "f").delete(); Thread.sleep(900)
        assertFalse(File(x, "nie").exists()); assertTrue(File(x, "f").exists())
        b.node.share(id, a.node.id, Mode.BOTH); b.node.syncNow(); Thread.sleep(1200)
        assertFalse(File(x, "nie").exists(), "Ania podniosła sobie uprawnienia"); assertTrue(File(x, "f").exists())
        assertEquals(Mode.SEND, a.node.folder(id)!!.shares[b.node.id]!!.mode)
        a.node.unshare(id, b.node.id); until("koniec") { b.node.folder(id)!!.shares[a.node.id]!!.ended }
        File(x, "tajne").writeText("t"); b.node.syncNow(); Thread.sleep(800); assertFalse(File(y, "tajne").exists())
        a.node.share(id, b.node.id, Mode.BOTH); until("ponowna prośba") { b.node.config.offers.size == 1 }
        b.node.acceptOffer(id); until("znowu razem") { tree(x) == tree(y) && File(y, "tajne").exists() }
    }

    @Test fun `odlaczony dysk nie usuwa plikow`() {
        val a = dev("a"); val b = dev("b"); pair(a, b)
        val (_, x, y) = shared(a, b); File(x, "f").writeText("1"); until("plik") { File(y, "f").exists() }
        x.renameTo(File(x.path + "-odłączony")); x.mkdirs(); a.node.syncNow(); b.node.syncNow(); Thread.sleep(1200)
        assertTrue(File(y, "f").exists()); assertTrue(tree(x).isEmpty())
        x.delete(); File(x.path + "-odłączony").renameTo(x); File(y, "g").writeText("2"); a.node.syncNow()
        until("wraca") { File(x, "g").exists() }; assertTrue(File(y, "f").exists())
    }

    @Test fun `duzy plik wznawia sie po zerwaniu`() {
        val a = dev("a"); val b = dev("b"); pair(a, b)
        val (_, x, y) = shared(a, b)
        val chunk = Random(1).nextBytes(1_000_000); val film = File(tmp, "film")
        film.outputStream().use { o -> repeat(300) { chunk[it] = it.toByte(); o.write(chunk) } }
        val sum = hashFile(film).digest().hex(); film.renameTo(File(x, "film.mp4"))
        val tmpDir = File(y, "$META/tmp")
        until("część") { (tmpDir.listFiles()?.maxOfOrNull { it.length() } ?: 0) > 10_000_000 }
        b.restart()
        val had = tmpDir.listFiles()!!.maxOf { it.length() }; assertTrue(had in 10_000_000L until 300_000_000L, "część $had")
        // b ma nowy port; odzywa się do a, a dopiero wtedy a zna nowy adres.
        until("cały plik", 60_000) { File(y, "film.mp4").length() == 300_000_000L }
        assertEquals(sum, hashFile(File(y, "film.mp4")).digest().hex())
    }

    @Test fun `wysylanie plikow i schowka`() {
        val a = dev("a"); val b = dev("b"); val c = dev("Ania"); pair(a, b)
        fun src(n: String, t: String) = object : Source { override val name = n; override val size = t.length.toLong(); override val mtime = 1_700_000_000_000; override fun open() = ByteArrayInputStream(t.toByteArray()) }
        a.node.sendFiles(b.node.id, listOf(src("x.txt", "abc"), src("../../zle", "zly"), src("folder/y.txt", "def")))
        val d = File(b.home, "Pobrane/SyncPhone")
        assertEquals(setOf("abc", "zly", "def"), tree(d).values.toSet()); assertEquals("def", File(d, "folder/y.txt").readText())
        a.node.sendFiles(b.node.id, listOf(src("x.txt", "abc"))); assertEquals(3, tree(d).size)
        a.node.sendFiles(b.node.id, listOf(src("x.txt", "inne"))); assertEquals(4, tree(d).size)
        a.node.sendClipboard(b.node.id, "ul. Lipowa 12"); assertEquals("ul. Lipowa 12", b.clip)
        val x = File(a.home, "W").apply { mkdirs() }; val id = a.node.addFolder("W", x, emptyMap()); c.node.joinByCode(local(a.node.invite(id)))
        assertFailsWith<Exception> { a.node.sendClipboard(c.node.id, "x") }
        for (ok in listOf(false, true)) {
            val t = java.util.concurrent.CompletableFuture.supplyAsync { runCatching { a.node.sendFiles(c.node.id, listOf(src("x.txt", "abc"))) }.isSuccess }
            until("pytanie") { c.node.flow.value.incoming.size == 1 }; c.node.answerIncoming(c.node.flow.value.incoming[0].key, ok)
            assertEquals(ok, t.get()); assertEquals(ok, File(c.home, "Pobrane/SyncPhone/x.txt").exists())
        }
    }

    @Test fun `obcy i sciezki poza folderem sa odrzucane`() {
        val a = dev("a"); val b = dev("b"); val c = dev("c"); pair(a, b)
        val (id, x, _) = shared(a, b); File(a.home, "sekret").writeText("s"); File(x, "f").writeText("1")
        Files.createSymbolicLink(File(x, "link").toPath(), a.home.toPath())
        val stranger = Identity.loadOrCreate(File(c.dir, "data"))
        Conn.open(stranger, "127.0.0.1", a.node.port).use { assertEquals("unpaired", assertFailsWith<Refused> { it.ask(Msg("begin", folder = id)) }.code) }
        b.node.close(); Thread.sleep(500); val friend = Identity.loadOrCreate(File(b.dir, "data"))
        Conn.open(friend, "127.0.0.1", a.node.port).use { k ->
            k.limit = 1 shl 20
            val l = k.ask(Msg("begin", folder = id)); assertEquals(setOf("f"), l.entries!!.map { it.p }.toSet())
            val h = "a".repeat(64)
            for (p in listOf("../sekret", "/etc/passwd", "link/sekret", "a/../../sekret", ".syncphone/folder", "x/.syncphone/y", "", "a//b", ".")) {
                assertFailsWith<Refused>(p) { k.ask(Msg("get", path = p, hash = sha256().digest("s".toByteArray()).hex())) }
                assertFailsWith<Refused>(p) { k.ask(Msg("put", path = p, hash = h, size = 1)) }
                assertFailsWith<Refused>(p) { k.ask(Msg("del", path = p, expect = h)) }
            }
            assertFailsWith<Refused> { k.ask(Msg("put", path = "ok", hash = "../../x", size = 1)) }
            assertFailsWith<Refused> { k.ask(Msg("offer", offer = Offer("0".repeat(8) + "-0000-0000-0000-" + "0".repeat(12), "zły", "", Mode.BOTH, true, 0, 0), path = "/etc")) }
            assertFailsWith<Refused> { k.ask(Msg("offer", offer = Offer("0".repeat(8) + "-0000-0000-0000-" + "0".repeat(12), "zły", "", Mode.BOTH, true, 0, 0), path = a.home.path + "/.ssh")) }
        }
        assertEquals("s", File(a.home, "sekret").readText())
    }

    @Test fun `nakladajace sie foldery i ladowanie`() {
        val a = dev("a"); val b = dev("b"); pair(a, b)
        val (_, x, y) = shared(a, b)
        assertFailsWith<SyncException> { a.node.addFolder("w", File(x, "sub"), emptyMap()) }
        assertFailsWith<SyncException> { a.node.addFolder("w", a.home, emptyMap()) }
        b.node.setOnlyCharging(true); b.charging = false; Thread.sleep(300); until("wcześniejsze kopiowanie skończone") { !a.node.isWorking() && !b.node.isWorking() }
        File(x, "f").writeText("1"); Thread.sleep(900); assertFalse(File(y, "f").exists())
        b.charging = true; b.node.syncNow(); until("po podłączeniu") { File(y, "f").exists() }
    }

    @Test fun `znajduje sie samo po zmianie adresu`() {
        val a = dev("a", discover = true); val b = dev("b", discover = true)
        org.junit.jupiter.api.Assumptions.assumeTrue(Discovery.addresses().isNotEmpty(), "Brak sieci prywatnej"); pair(a, b)
        a.node.setVisible(true); b.node.setVisible(true)
        a.node.close(); b.node.close(); Thread.sleep(200)
        // Oba dostają nowe porty, więc zapamiętane adresy są nieaktualne u obu.
        a.restart(); b.restart()
        until("znowu razem", 15_000) { b.node.id in a.node.flow.value.online && a.node.id in b.node.flow.value.online }
    }

    /** Więcej losowań: SEEDS=1-20 gradle :core:test --tests '*losowe*' */
    @Test fun `losowe zmiany na trzech urzadzeniach zbiegaja sie i nic nie ginie`() {
        val (from, to) = (System.getenv("SEEDS") ?: "7-7").split('-').map { it.toInt() }
        for (seed in from..to) { randomChanges(seed); devs.forEach { it.node.close() }; devs.clear() }
    }

    private fun randomChanges(seed: Int) {
        val rnd = Random(seed)
        val a = dev("a$seed"); val b = dev("b$seed"); val c = dev("c$seed"); pair(a, b); pair(a, c); pair(b, c)
        val x = File(a.home, "W").apply { mkdirs() }
        val id = a.node.addFolder("W", x, mapOf(b.node.id to Share(Mode.BOTH, remotePath = b.home.path + "/W"), c.node.id to Share(Mode.BOTH, remotePath = c.home.path + "/W")))
        until("foldery") { b.node.folder(id) != null && c.node.folder(id) != null }
        b.node.share(id, c.node.id, Mode.BOTH)
        val dirs = listOf(x, File(b.home, "W"), File(c.home, "W")); val nodes = listOf(a, b, c)
        val names = List(8) { "p${it % 3}/f$it" }; var n = 0
        val live = HashSet<String>()
        for (round in 1..12) {
            repeat(6) {
                val i = rnd.nextInt(3); val f = File(dirs[i], names.random(rnd))
                when (rnd.nextInt(10)) {
                    in 0..6 -> { val old = if (f.exists()) f.readText() else null; val t = "treść ${n++}"; f.parentFile.mkdirs(); f.writeText(t); live += t; if (old != null) live -= old }
                    7, 8 -> if (f.exists()) { live -= f.readText(); f.delete() }
                    else -> nodes[i].restart()
                }
                if (rnd.nextBoolean()) Thread.sleep(rnd.nextLong(150))
            }
            if (round % 3 == 0) {
                until("zbieżność w rundzie $round (seed $seed): ${dirs.map(::tree)}", 60_000) {
                    val t = dirs.map(::tree); val same = t[0] == t[1] && t[1] == t[2]
                    if (same) { Thread.sleep(900); dirs.map(::tree).let { it[0] == t[0] && it[1] == t[0] && it[2] == t[0] } } else false
                }
                val all = dirs.flatMap { d -> d.walkTopDown().filter { it.isFile && !it.path.contains("$META/tmp/") }.map { it.readText() } }.toSet()
                assertTrue(all.containsAll(live), "Zginęło: ${live - all} (seed $seed)")
            }
        }
    }
}
