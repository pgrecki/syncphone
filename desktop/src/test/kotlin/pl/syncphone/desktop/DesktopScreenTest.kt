@file:OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
package pl.syncphone.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.scene.ComposeScenePointer
import androidx.compose.ui.unit.Density
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image as SkiaImage
import pl.syncphone.core.*
import pl.syncphone.ui.*
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import kotlin.test.*

/** Ekran laptopa na telefonie: prawdziwy interfejs i prawdziwe połączenie, udawany tylko obraz. */
class DesktopScreenTest {
    private val tmp = Files.createTempDirectory("syncphone").toFile()
    private val got = CopyOnWriteArrayList<LiveMsg>(); private val wants = CopyOnWriteArrayList<String>()
    @Volatile private var desk = Desk(); @Volatile private var quiet = false

    private inner class Side(name: String, k: Kind) : LiveSide {
        val node = Node(File(tmp, name), object : Env {
            override val kind = k; override val defaultName = name
            override fun defaultRoot() = File(tmp, "$name-r"); override fun downloads() = File(tmp, "$name-d"); override fun allowedRoots() = listOf(tmp); override fun suggestions() = emptyList<Suggestion>()
            override val live = this@Side
        }, 0, false, 200, 1000).also { it.start() }
        override fun start(l: Live, f: Feed) { if (quiet) return; wants += "$f"; l.reportDesk(desk); l.report(f, Phase.ON) }
        override fun stop(l: Live, f: Feed) { wants += "koniec $f" }
        override fun changed(l: Live, f: Feed, on: Boolean) {}
        override fun frame(l: Live, f: Feed, flags: Int, time: Long, data: ByteArray) {}
        override fun message(l: Live, m: LiveMsg) { got += m }
    }
    private val pc = Side("ThinkPad", Kind.COMPUTER); private val tel = Side("Pixel 8", Kind.PHONE)
    private inner class Screenless(override val phone: Boolean) : Host {
        override val version = "3.1.0"
        override fun thumbnail(path: String, px: Int): ImageBitmap? = null
        override fun decode(bytes: ByteArray): ImageBitmap? = null
        override fun picture(path: String): ImageBitmap? = null
        override fun movie(path: String): Movie = throw UnsupportedOperationException()
        override fun pickFiles(done: (List<Source>) -> Unit) {}
        override fun pickFolder(done: (String) -> Unit) {}
        override fun open(path: String) {}
        override fun clipboard() = ""
        override fun copy(text: String) {}
        override var autostart: Boolean? = null
        override fun pretty(path: String) = path
        override val desk = if (!phone) null else object : DeskPicture {
            override val shape = 16f / 9
            private val photo = System.getenv("PULPIT")?.let { SkiaImage.makeFromEncoded(File(it).readBytes()).toComposeImageBitmap() }
            @Composable override fun Picture(modifier: Modifier) { if (photo != null) Image(photo, null, modifier, contentScale = ContentScale.FillBounds) else Canvas(modifier) { drawRect(Color.Blue) } }
        }
    }
    private val ui = Ui(tel.node, Screenless(true))
    private var scene: ImageComposeScene? = null; private var now = 0L; private var clock = 1000L

    @BeforeTest fun pair() {
        tel.node.joinByCode(pc.node.invite().replace(Regex("&a=[^&]*"), "&a=127.0.0.1")); until("para") { tel.node.config.peers.size == 1 && pc.node.config.peers.size == 1 }
        ui.livePeer = pc.node.id
    }
    @AfterTest fun clean() { scene?.close(); tel.node.close(); pc.node.close(); tmp.deleteRecursively() }

    private fun until(what: String, ok: () -> Boolean) { val end = System.nanoTime() + 8_000_000_000; while (!ok()) { if (System.nanoTime() > end) fail("$what; $got; $wants"); scene?.let { draw() }; Thread.sleep(15) } }
    private fun draw() { now += 16_000_000; scene!!.render(now) }
    /** Okno w dp i z gęstością 1, więc współrzędne testów to dp. */
    private fun show(w: Int, h: Int, k: Float = 1f, dark: Boolean = true, ui: Ui = this.ui) { scene?.close(); scene = ImageComposeScene((w * k).toInt(), (h * k).toInt(), Density(k)) { SyncTheme(dark, figtree) { App(ui) } }; repeat(5) { draw() } }
    private fun open(w: Int, h: Int) { ui.go(Screen.Desktop); show(w, h); until("obraz") { tel.node.flow.value.live[pc.node.id]?.let { it.on(Feed.DESKTOP) && it.desk != null } == true }; repeat(5) { draw() } }
    private fun shot(name: String) { val dir = System.getenv("EKRANY") ?: return; repeat(20) { draw(); Thread.sleep(5) }; now += 16_000_000; File(dir, "$name.png").writeBytes(scene!!.render(now).encodeToData(EncodedImageFormat.PNG)!!.bytes) }

    /** Położenia palców; puste oznacza, że wszystkie się uniosły. */
    private var before = emptyList<Offset>()
    private fun fingers(a: Offset? = null, b: Offset? = null) {
        val o = listOfNotNull(a, b)
        clock += 20
        val all = o.ifEmpty { before }.mapIndexed { i, p -> ComposeScenePointer(PointerId(i + 1L), p, o.isNotEmpty(), PointerType.Touch) }
        scene!!.sendPointerEvent(if (o.isEmpty()) PointerEventType.Release else if (before.size < o.size) PointerEventType.Press else PointerEventType.Move, all, timeMillis = clock)
        before = o; draw()
    }
    private fun tap(p: Offset) { fingers(p); fingers() }
    private fun slide(a: Offset, b: Offset, n: Int = 10) { for (i in 0..n) fingers(a + (b - a) * (i / n.toFloat())) }
    private fun near(m: LiveMsg, x: Float, y: Float) { assertEquals(x, m.x, .01f); assertEquals(y, m.y, .01f) }

    // Okno telefonu 390 na 844: nagłówek 72, pasek 76, obraz szerokości 390 pośrodku reszty.
    private val top = 72f; private val room = 844f - 72 - 76; private val high = 390f * 9 / 16
    private fun spot(x: Float, y: Float) = Offset(390 * x, top + (room - high) / 2 + high * y)

    @Test fun `stuknięcia, przewijanie, przeciąganie i powiększenie`() {
        open(390, 844)
        tap(spot(.25f, .5f)); until("kliknięcie") { got.size == 1 }; assertEquals("tap" to 1, got[0].t to got[0].k); near(got[0], .25f, .5f)
        // Drugie stuknięcie obok trafia w to samo miejsce, a trzecie, poza obrazem, nigdzie.
        tap(spot(.27f, .5f)); tap(Offset(100f, 90f)); until("dwuklik") { got.size == 2 }; near(got[1], .25f, .5f); got.clear()

        clock += 1000; fingers(spot(.6f, .6f)); Thread.sleep(600); fingers(); until("prawy przycisk") { got.isNotEmpty() }; assertEquals("tap" to 3, got[0].t to got[0].k); near(got[0], .6f, .6f); got.clear()

        clock += 1000; fingers(spot(.2f, .2f)); Thread.sleep(600); slide(spot(.2f, .2f), spot(.7f, .8f)); fingers(); until("przeciąganie") { got.any { it.t == "btn" && !it.on } }
        near(got[0], .2f, .2f); assertTrue(got[1].t == "btn" && got[1].on); near(got.last { it.t == "at" }, .7f, .8f); assertEquals(0, got.count { it.t == "tap" || it.t == "scroll" }); got.clear()

        clock += 1000; slide(spot(.5f, .8f), spot(.5f, .2f)); fingers(); until("przewijanie") { got.count { it.t == "scroll" } > 3 }; Thread.sleep(200)
        near(got[0], .5f, .8f); assertEquals("at", got[0].t); assertTrue(got.filter { it.t == "scroll" }.sumOf { it.y.toDouble() } > 200, "$got"); got.clear()

        // Dwa palce rozsunięte wokół środka: ten punkt zostaje na miejscu, reszta się oddala.
        clock += 1000; val c = spot(.5f, .5f); for (i in 0..10) fingers(c + Offset(-40f - i * 4, 0f), c + Offset(40f + i * 4, 0f)); fingers(c + Offset(-80f, 0f)); fingers(); assertEquals(0, got.size)
        clock += 1000; tap(c); tap(c + Offset(100f, 0f)); until("po powiększeniu") { got.size == 2 }; near(got[0], .5f, .5f); assertTrue(got[1].x - .5f in .1f..0.2f, "${got[1]}"); got.clear()
        shot("powiekszenie")
        // Na powiększonym obrazie palec go przesuwa, a dwa palce przewijają stronę.
        clock += 1000; slide(c, c + Offset(60f, 0f)); fingers(); clock += 1000; tap(c); until("po przesunięciu") { got.isNotEmpty() }; assertTrue(got.size == 1 && got[0].x < .47f, "$got"); got.clear()
        clock += 1000; for (i in 0..10) fingers(c + Offset(-30f, -i * 8f), c + Offset(30f, -i * 8f)); fingers(); until("dwa palce") { got.count { it.t == "scroll" } > 3 }; assertEquals("at", got[0].t)
    }

    @Test fun `głośniczek gaśnie razem z ekranem`() {
        open(390, 844); assertEquals(listOf("DESKTOP"), wants.toList())
        tap(Offset(390 - 16 - 52 - 8 - 26f, 844 - 38f)); until("dźwięk") { "COMPUTER_SOUND" in wants }; shot("pionowo")
        ui.back(); until("koniec") { "koniec DESKTOP" in wants && "koniec COMPUTER_SOUND" in wants }
    }

    @Test fun `sam podgląd nie klika`() {
        desk = Desk(hands = false, screens = 2); open(390, 844); shot("tylko-podglad")
        tap(Offset(195f, 500f)); slide(Offset(195f, 500f), Offset(195f, 420f)); fingers(); Thread.sleep(300); draw(); assertEquals(0, got.size, "$got")
    }

    @Test fun `skróty i klawiatura`() {
        assertEquals(listOf(LiveMsg("combo", s = "c", k = 'c'.code)), combos("c", "C")); assertEquals(emptyList(), combos("a", "ą"))
        open(390, 844); tap(spot(.3f, .4f)); tap(Offset(100f, 844 - 38f)); repeat(5) { draw() }; shot("pisanie")
        until("pisanie") { got.size == 1 }; got.clear()
        // Rząd klawiszy leży 12 nad dołem: Ctrl, Alt, Super, Esc.
        fun key(n: Int) = Offset(16 + 59f * n + 26, 844 - 12 - 23f)
        clock += 1000; tap(key(3)); until("Esc") { got.isNotEmpty() }; assertEquals("press" to 0xff1b, got[0].t to got[0].k); got.clear()
        clock += 1000; tap(key(1)); clock += 1000; tap(key(4)); until("Alt+Tab") { got.isNotEmpty() }; assertEquals(LiveMsg("combo", s = "a", k = 0xff09), got[0]); got.clear()
        clock += 1000; tap(key(2)); clock += 1000; tap(key(2)); until("Super") { got.isNotEmpty() }; assertEquals(LiveMsg("combo", s = "w"), got[0])
    }

    @Test fun `zrzuty pozostałych ekranów`() {
        if (System.getenv("EKRANY") == null) return
        ui.tab(Screen.Live); show(390, 844, 2f, false); until("w sieci") { pc.node.id in tel.node.flow.value.online }; shot("na-zywo")
        open(844, 390); show(844, 390, 2f); shot("poziomo")
        desk = Desk(locked = true); pc.node.live.find(tel.node.id)!!.reportDesk(desk); Thread.sleep(300); show(390, 844, 2f); shot("zablokowany")
        pc.node.live.find(tel.node.id)!!.report(Feed.DESKTOP, Phase.OFF, Why.DENIED); Thread.sleep(300); repeat(5) { draw() }; shot("odmowa")
        val far = Ui(pc.node, Screenless(false)); far.tab(Screen.Live); quiet = true; show(1100, 700, 1f, false, far); Thread.sleep(300)
        tel.node.live.want(pc.node.id, Feed.DESKTOP, true); until("pytanie") { pc.node.flow.value.live[tel.node.id]!!.of(Feed.DESKTOP).phase == Phase.ASKING }; shot("zgoda"); pc.node.setViewer(tel.node.id); Thread.sleep(300); shot("zgoda-system")
        pc.node.live.find(tel.node.id)!!.report(Feed.DESKTOP, Phase.ON); Thread.sleep(300); shot("widzi")
    }

    @Test fun `obiektyw nie odsłania tła i trzyma punkt pod palcami`() {
        val l = Lens(); l.fitTo(Size(400f, 800f), 16f / 9); assertEquals(Size(400f, 225f), l.fit); assertNull(l.at(Offset(200f, 100f))); assertEquals(Offset(.5f, .5f), l.at(Offset(200f, 400f)))
        val p = Offset(120f, 380f); val was = l.at(p)!!; l.zoom(4f, p); val now = l.at(p)!!; assertEquals(was.x, now.x, .001f)
        // W pionie obraz sięga ponad okno dopiero przy większym powiększeniu, a wtedy też nie odjeżdża za krawędź.
        l.move(Offset(9999f, 9999f)); assertTrue(abs(l.corner.x) < .01f && l.corner.y >= -.01f); l.move(Offset(-9999f, -9999f)); assertEquals(400f, l.corner.x + l.size.width, .01f)
        l.zoom(100f, p); assertEquals(Lens.MOST, l.zoom); l.whole(); assertEquals(l.fit, l.size); assertEquals(Offset(.5f, .5f), Offset(l.x, l.y))
        l.fitTo(Size(800f, 400f), 16f / 10); assertEquals(640f, l.fit.width, .01f)
    }
}
