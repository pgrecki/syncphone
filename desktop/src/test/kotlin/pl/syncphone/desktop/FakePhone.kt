package pl.syncphone.desktop

import pl.syncphone.core.*
import java.io.File

/** Udawany telefon do ręcznego sprawdzania aplikacji komputerowej: katalog, nazwa, a potem polecenia na wejściu. */
/** Udawane nagrywanie: gotowy film H.264 i ton 440 Hz. */
object FakeLive : LiveSide {
    @Volatile var answer = "ok"
    private val film by lazy { cut(File(System.getenv("FILM") ?: "/tmp/t/film.h264")) }
    private fun cut(f: File) = f.readBytes().let { b -> val at = (0 until b.size - 5).filter { b[it] == 0.toByte() && b[it + 1] == 0.toByte() && b[it + 2] == 0.toByte() && b[it + 3] == 1.toByte() && (b[it + 4].toInt() and 31) == 9 } + b.size; at.zipWithNext { x, y -> b.copyOfRange(x, y) } }
    private val shot by lazy { cut(File(System.getenv("KAMERA") ?: "/tmp/t/kamera.h264")) }
    @Volatile private var cam = Cam(lenses = listOf(0, 1, 2), hasLight = true)
    @Volatile var turn = 0
    private val on = java.util.concurrent.ConcurrentHashMap<Feed, Boolean>()
    private var bytes = 0L; private var peak = 0
    override fun start(l: Live, f: Feed) {
        println("PROŚBA $f"); Thread.sleep(if (answer == "wolno") 6000 else 700)
        if (answer == "nie") { l.report(f, Phase.OFF, Why.DENIED); return }
        on[f] = true; l.report(f, Phase.ON); l.reportControl(true, true)
        if (f == Feed.CAMERA) { l.reportCam(cam); Thread { var i = 0; while (on[f] == true) { l.send(f, (if (i % 30 == 0) Live.KEY else 0) or (turn shl Live.TURN) or (if (cam.mirror) Live.MIRROR else 0), i * 33_333L, shot[i % shot.size]); i++; Thread.sleep(33) } }.start() }
        if (f == Feed.SCREEN) Thread { var i = 0; while (on[f] == true) { val a = film[i % film.size]; l.send(f, if (i % 60 == 0) Live.KEY else 0, i * 33_333L, a); i++; Thread.sleep(33) } }.start()
        if (f == Feed.PHONE_SOUND || f == Feed.MIC) Thread { var n = 0; val t = System.nanoTime(); while (on[f] == true) { val b = ByteArray(1920); for (k in 0 until 480) { val v = (Math.sin(2 * Math.PI * 440 * (n++) / 48000) * 12000).toInt(); for (c in 0..1) { b[k * 4 + c * 2] = v.toByte(); b[k * 4 + c * 2 + 1] = (v shr 8).toByte() } }
            l.send(f, 0, 0, b); val w = t + n * 1_000_000_000L / 48000 - System.nanoTime(); if (w > 0) Thread.sleep(w / 1_000_000) } }.start()
    }
    override fun stop(l: Live, f: Feed) { on[f] = false; println("STOP $f") }
    override fun changed(l: Live, f: Feed, on: Boolean) { println("$f $on"); bytes = 0; peak = 0 }
    override fun frame(l: Live, f: Feed, flags: Int, time: Long, data: ByteArray) {
        if (f == Feed.DESKTOP) { val key = flags and Live.KEY != 0; if (key) keys++; frames++; System.getenv("EKRAN")?.let { File(it).appendBytes(if (key) data.copyOfRange(4, data.size) else data) }; if (key) size = "${(data[0].toInt() and 255 shl 8) or (data[1].toInt() and 255)}x${(data[2].toInt() and 255 shl 8) or (data[3].toInt() and 255)}"; bytes += data.size; return }
        bytes += data.size; for (i in 0 until data.size - 1 step 2) peak = maxOf(peak, kotlin.math.abs((data[i].toInt() and 255) or (data[i + 1].toInt() shl 8))) }
    override fun message(l: Live, m: LiveMsg) { println("WIADOMOŚĆ $m"); Live.cam(m)?.let { if (m.t == "setcam") { cam = it.copy(lenses = cam.lenses, hasLight = it.lens == 0); l.reportCam(cam) } }; if (m.t == "allow") l.reportControl(true, m.on) }
    private var frames = 0; private var keys = 0; private var size = ""
    fun seen() = "WIDAĆ $size, klatek $frames, pełnych $keys, $bytes bajtów"
    fun heard() = "SŁYCHAĆ $bytes bajtów, szczyt $peak"
    fun lock(l: Live) { on.keys.forEach { on[it] = false; l.report(it, Phase.OFF, Why.LOCKED) } }
}

fun main(args: Array<String>) {
    val dir = File(args[0]); val home = File(dir, "home").apply { mkdirs() }
    val node = Node(File(dir, "data"), object : Env {
        override val kind = Kind.PHONE
        override val defaultName = args[1]
        override fun defaultRoot() = File(home, "SyncPhone")
        override fun downloads() = File(home, "Download")
        override fun allowedRoots() = listOf(home)
        override fun suggestions() = File(home, "DCIM").listFiles().orEmpty().sorted().map { d -> Suggestion(d.name, d.path, d.listFiles()!!.count { it.isFile }, true,
            d.listFiles()!!.filter { it.isFile }.minOrNull()?.let { java.util.Base64.getEncoder().encodeToString(it.readBytes()) }) }
        override fun setClipboard(text: String) = println("SCHOWEK $text")
        override fun notify(title: String, text: String) = println("POWIADOMIENIE $title: $text")
        override val live = FakeLive
        override fun battery() = 82
        private var hush = false
        override fun quietNow() = hush
        override fun setQuiet(on: Boolean): Boolean { println("WYCISZENIE $on"); hush = on; return FakeLive.answer != "nie" }
        override fun stopRing() = println("KONIEC DZWONIENIA")
        override fun ring(from: String): Boolean { println("DZWONI $from"); return true }
        override fun answerNote(key: String, text: String): Boolean { println("ODPOWIEDŹ $key: $text"); return key != "stare" }
        override fun setFocus(on: Boolean): Boolean { println("SKUPIENIE $on"); return true }
        override fun callAct(what: String, text: String?): Boolean? { println("POŁĄCZENIE $what $text"); return if (FakeLive.answer == "nie") null else true }
        private val people = listOf(Person("Ania Kowalska", "+48600700800"), Person("Andrzej Nowak", "501 502 503"), Person("Mama", "+48111222333"), Person("Przychodnia Zdrowie", "22 555 01 01"))
        override fun who(number: String) = people.find { it.number.filter(Char::isDigit).takeLast(9) == number.filter(Char::isDigit).takeLast(9) }?.name
        override fun people(text: String) = if (FakeLive.answer == "nie") null else people.filter { p -> p.name.split(' ').any { it.startsWith(text, true) } || text.filter(Char::isDigit).let { it.isNotEmpty() && it in p.number.filter(Char::isDigit) } }
        override fun mirrored(peer: Peer, n: DeskNote) = println("LUSTRO ${n.app} | ${n.title} | ${n.text} | ${n.key} ${n.acts} ${n.open}")
        override fun mirroredGone(peer: Peer, key: String) = println("ZAMKNIĘTE $key")
    }, 0, false, 1000, 500)
    node.start(); println("GOTOWE ${node.id}")
    for (l in generateSequence(::readLine)) try {
        val x = l.split(' ', limit = 3)
        when (x[0]) {
            "join" -> println("POŁĄCZONO " + node.joinByCode(x[1]))
            "clip" -> node.sendClipboard(node.config.peers[0].id, l.substringAfter(' '))
            "link" -> node.sendLink(node.config.peers[0].id, x[1])
            "send" -> node.sendFiles(node.config.peers[0].id, listOf(FileSource(File(x[1]))))
            "folder" -> println(node.addFolder(x[1], File(x[2]), node.config.peers.associate { it.id to Share(Mode.BOTH) }))
            "answer" -> FakeLive.answer = x[1]
            "ctl" -> node.live.find(node.config.peers[0].id)!!.send(json.decodeFromString(LiveMsg.serializer(), l.substringAfter(' ')))
            "move" -> { val c = node.live.find(node.config.peers[0].id)!!; repeat(x[2].toInt()) { c.send(LiveMsg("move", x = x[1].toFloat(), y = x[1].toFloat())) } }
            "desk" -> println(node.flow.value.live.values.map { v -> "${v.of(Feed.CONTROL)} ${v.desk} okładka ${v.art?.length}" })
            "note" -> { node.setNotes(true); val (a, t, b) = l.split(' ', limit = 4)[3].split('|'); node.sendNote(PhoneNote(x[1], a, t, b, l.split(' ')[2] == "tak", NoteKind.MESSAGE)) }
            "call" -> node.automat.call(PhoneCall(CallState.valueOf(x[1]), x.getOrNull(2), x.size > 2, true))
            "focus" -> node.automat.focusSeen(x[1] == "on")
            "rules" -> println(node.config.rules)
            "press" -> { node.pressNote(node.config.peers[0].id, x[1], x[2].substringBefore(' ').toInt(), x[2].substringAfter(' ', "")); println("NACIŚNIĘTE") }
            "gone" -> node.noteGone(x[1])
            "auto" -> node.config.folders.forEach { node.setAutomatic(it.id, x[1] == "on") }
            "lock" -> FakeLive.lock(node.live.find(node.config.peers[0].id)!!)
            "turn" -> FakeLive.turn = x[1].toInt()
            "seen" -> println(FakeLive.seen())
            "heard" -> println(FakeLive.heard())
            "want" -> node.live.want(node.config.peers[0].id, Feed.valueOf(x[1]), x[2] == "on")
            "accept" -> node.config.offers.forEach { node.acceptOffer(it.folderId) }
            "state" -> println(node.flow.value.copy(config = node.config))
            "quit" -> { node.close(); return }
        }
    } catch (e: Exception) { println("BŁĄD $e") }
}
