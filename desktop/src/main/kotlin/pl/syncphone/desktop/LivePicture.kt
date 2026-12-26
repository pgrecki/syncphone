package pl.syncphone.desktop

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.awtEventOrNull
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import org.jetbrains.skia.*
import pl.syncphone.core.*
import pl.syncphone.ui.*
import java.awt.event.KeyEvent
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** Rysuje obraz telefonu i zamienia mysz oraz klawiaturę na dotyk i pisanie. */
class LivePicture(private val live: LiveDesk, private val ui: () -> Ui) {
    private var shown by mutableStateOf<Image?>(null)

    @OptIn(ExperimentalComposeUiApi::class)
    @Composable
    fun View(modifier: Modifier, x: Peer, state: LiveState) {
        LaunchedEffect(Unit) { while (true) withFrameNanos { live.latest.getAndSet(null)?.let { swap(it) } } }
        LaunchedEffect(x.id) { ui().node.live.find(x.id)?.send(LiveMsg("refresh", Feed.SCREEN)) }
        val img = shown; val focus = remember { FocusRequester() }
        val size = img?.let { it.width to it.height } ?: (9 to 20)
        var box by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
        // Obraz mieści się cały, w swoich proporcjach.
        fun place(): Rect { val k = minOf(box.width.toFloat() / size.first, box.height.toFloat() / size.second); val w = size.first * k; val h = size.second * k; return Rect.makeXYWH((box.width - w) / 2, (box.height - h) / 2, w, h) }
        val area by rememberUpdatedState(::place)
        fun send(m: LiveMsg) = ui().node.live.find(x.id)?.send(m)
        val input = if (!state.control) Modifier else Modifier.focusRequester(focus).onPreviewKeyEvent { e -> key(e.awtEventOrNull, ::send) }.focusable().pointerInput(x.id) {
            awaitPointerEventScope {
                var down = false; var last = 0L
                while (true) {
                    val e = awaitPointerEvent(); val c = e.changes.firstOrNull() ?: continue; val r = area()
                    val px = (c.position.x - r.left) / r.width; val py = (c.position.y - r.top) / r.height; val inside = px in 0f..1f && py in 0f..1f
                    fun touch(k: Int) = send(LiveMsg("touch", k = k, x = px.coerceIn(0f, 1f), y = py.coerceIn(0f, 1f)))
                    when (e.type) {
                        PointerEventType.Press -> if (inside) { focus.requestFocus(); if (e.button == PointerButton.Secondary) send(LiveMsg("nav", k = 0)) else if (e.button == PointerButton.Primary) { down = true; touch(0) }; c.consume() }
                        PointerEventType.Move -> if (down) { val now = System.nanoTime(); if (now - last > 8_000_000) { last = now; touch(1) }; c.consume() }
                        PointerEventType.Release -> if (down && e.button != PointerButton.Secondary) { down = false; touch(2); c.consume() }
                        PointerEventType.Scroll -> if (inside) { send(LiveMsg("wheel", x = px, y = py, k = (c.scrollDelta.y * 100).toInt())); c.consume() }
                    }
                }
            }
        }
        Box(modifier.then(input).semantics { contentDescription = tr("Ekran telefonu ${x.name}", "Screen of ${x.name}") }, Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) {
                box = androidx.compose.ui.unit.IntSize(this.size.width.toInt(), this.size.height.toInt())
                if (img != null && !img.isClosed) { val r = place(); val round = if (r.width >= this.size.width - 1 || r.height >= this.size.height - 1 && this.size.height > 900) 0f else 12f
                    drawIntoCanvas { c -> val n = c.nativeCanvas; n.save(); n.clipRRect(RRect.makeXYWH(r.left, r.top, r.width, r.height, round), true)
                        n.drawImageRect(img, Rect.makeWH(img.width.toFloat(), img.height.toFloat()), r, FilterMipmap(FilterMode.LINEAR, MipmapMode.LINEAR), null, true); n.restore() } }
            }
            if (img == null) Mut(tr("Czekam na obraz…", "Waiting for the picture…"))
        }
    }

    private var seen by mutableStateOf<Image?>(null)
    /** Podgląd kamery: dokładnie to, co widzą inne programy. */
    @Composable
    fun Camera(modifier: Modifier, x: Peer) {
        LaunchedEffect(Unit) { while (true) withFrameNanos { live.latestCamera.getAndSet(null)?.let { val old = seen; seen = it; old?.close() } } }
        val img = seen
        Box(modifier.semantics { contentDescription = tr("Obraz z kamery telefonu ${x.name}", "Camera picture from ${x.name}") }, Alignment.Center) {
            Canvas(Modifier.fillMaxSize()) { if (img != null && !img.isClosed) drawIntoCanvas { it.nativeCanvas.drawImageRect(img, Rect.makeWH(img.width.toFloat(), img.height.toFloat()), Rect.makeWH(size.width, size.height), FilterMipmap(FilterMode.LINEAR, MipmapMode.LINEAR), null, true) } }
        }
    }

    /** Zapis zrzutu dzieje się w innym wątku, więc nie może trafić na właśnie zwalnianą klatkę. */
    private fun swap(new: Image) = synchronized(this) { val old = shown; shown = new; old?.close() }

    private fun key(e: Any?, send: (LiveMsg) -> Unit): Boolean {
        val k = e as? KeyEvent ?: return false
        when (k.id) {
            // Znaki po złożeniu z Altem, więc polskie litery działają.
            KeyEvent.KEY_TYPED -> { if (!k.isControlDown || k.isAltDown || k.isAltGraphDown) if (k.keyChar >= ' ' && k.keyChar.code != 127) send(LiveMsg("text", s = k.keyChar.toString())); return true }
            KeyEvent.KEY_PRESSED -> {
                if (k.keyCode == KeyEvent.VK_ESCAPE) return false
                if (k.isControlDown && k.keyCode == KeyEvent.VK_V) { ui().host.clipboard().take(20_000).takeIf { it.isNotEmpty() }?.let { send(LiveMsg("text", s = it)) }; return true }
                KEYS[k.keyCode]?.let { send(LiveMsg("press", k = it)); return true }
                return !k.isControlDown
            }
        }
        return false
    }

    fun save(dir: File): File? {
        val copy = Bitmap()
        synchronized(this) { val img = shown ?: throw SyncException(tr("Nie ma jeszcze obrazu z telefonu", "There is no picture from the phone yet")); copy.allocPixels(ImageInfo.makeN32(img.width, img.height, ColorAlphaType.OPAQUE)); img.readPixels(copy) }
        val data = Image.makeFromBitmap(copy).use { it.encodeToData(EncodedImageFormat.PNG)?.bytes } ?: return null
        dir.mkdirs(); val name = tr("Telefon ${LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH-mm-ss"))}.png", "Phone ${LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH-mm-ss"))}.png")
        return FolderStore.unique(dir, name).also { it.writeBytes(data) }
    }

    companion object {
        /** Klawisze AWT na kody Androida. */
        private val KEYS = mapOf(KeyEvent.VK_BACK_SPACE to 67, KeyEvent.VK_DELETE to 112, KeyEvent.VK_ENTER to 66, KeyEvent.VK_TAB to 61, KeyEvent.VK_LEFT to 21, KeyEvent.VK_RIGHT to 22, KeyEvent.VK_UP to 19, KeyEvent.VK_DOWN to 20,
            KeyEvent.VK_HOME to 122, KeyEvent.VK_END to 123, KeyEvent.VK_PAGE_UP to 92, KeyEvent.VK_PAGE_DOWN to 93)

        fun mouse(moved: () -> Unit) = Modifier.pointerInput(Unit) { awaitPointerEventScope { var at = Offset.Zero; while (true) { val e = awaitPointerEvent(PointerEventPass.Initial); val c = e.changes.firstOrNull()?.position ?: continue; if (c != at) { at = c; moved() } } } }
    }
}
