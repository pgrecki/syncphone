package pl.syncphone.ui

import pl.syncphone.core.Node
import pl.syncphone.core.tr
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Zdjęcia i filmy oglądane w programie, w tej samej kolejności co na ekranie, z którego je otwarto. */
class Album(val paths: List<String>, start: Int) {
    var at by mutableStateOf(start); private set
    /** Kiedy podgląd pojawił się na ekranie; liczone dopiero od pierwszej klatki, bo wolny telefon rysuje ją z opóźnieniem. */
    @Volatile var shown = Long.MAX_VALUE
    /** Rośnie przy każdym ruchu i klawiszu, żeby przyciski filmu znowu się pokazały. */
    var touched by mutableStateOf(0); private set
    fun touch() { touched++ }
    /** Podgląd na całym ekranie, bez okna i pasków. */
    var full by mutableStateOf(false)
    fun show(i: Int) { at = i.coerceIn(paths.indices) }
    fun step(n: Int) = show(at + n)
}

/** Drugi klik szybkiego dwukliku trafia już w podgląd i nie powinien niczego w nim nacisnąć. */
private const val SETTLE = 450_000_000L
private const val CLOSEUP = 2.5f
private const val MAX_ZOOM = 8f

private class Zoom {
    var k by mutableStateOf(1f)
    var shift by mutableStateOf(Offset.Zero)
    var box = IntSize.Zero
    /** Szerokość i wysokość obrazu w pikselach pliku. */
    var image = IntSize.Zero

    /** Powiększa tak, żeby punkt [at], liczony od środka, został w miejscu. */
    fun set(to: Float, at: Offset, pan: Offset = Offset.Zero) {
        val next = to.coerceIn(1f, MAX_ZOOM); val moved = at + pan - (at - shift) * (next / k)
        k = next
        val fit = if (image.width == 0 || image.height == 0) 0f else minOf(box.width.toFloat() / image.width, box.height.toFloat() / image.height)
        val x = maxOf(0f, (image.width * fit * k - box.width) / 2); val y = maxOf(0f, (image.height * fit * k - box.height) / 2)
        shift = Offset(moved.x.coerceIn(-x, x), moved.y.coerceIn(-y, y))
    }
    fun fromCenter(o: Offset) = o - Offset(box.width / 2f, box.height / 2f)
}

@Composable
fun Viewer(ui: Ui, a: Album, wide: Boolean) = CompositionLocalProvider(LocalContentColor provides Color.White) {
    val pager = rememberPagerState(a.at) { a.paths.size }
    val focus = remember { FocusRequester() }
    var bars by remember { mutableStateOf(true) }
    var zoomed by remember { mutableStateOf(false) }
    val path = a.paths[a.at]; val name = path.substringAfterLast('/'); val phone = ui.host.phone
    /** Na laptopie górny pasek leży nad obrazem, a nie na nim. */
    val apart = wide && !phone && !a.full
    var movie by remember { mutableStateOf<Movie?>(null) }
    val hides = movie?.playing == true || a.full && !phone

    // Dotknięcie telefonu samo decyduje, czy przyciski mają być widoczne.
    LaunchedEffect(a.touched, hides, a.at) { if (!phone || !hides) bars = true; if (hides) { delay(3000); bars = false } }
    LaunchedEffect(bars) { ui.host.systemBars(bars) }
    val broad = (movie?.shape ?: 1f) >= 1f
    LaunchedEffect(a.full, broad) { ui.host.fullscreen(a.full, broad) }
    DisposableEffect(Unit) { onDispose { ui.host.systemBars(true); ui.host.fullscreen(false) } }

    DisposableEffect(Unit) { ui.host.overPhoto(true); onDispose { ui.host.overPhoto(false) } }
    LaunchedEffect(Unit) { focus.requestFocus(); withFrameNanos { }; a.shown = System.nanoTime() }
    LaunchedEffect(a.at) {
        if (pager.targetPage == a.at) return@LaunchedEffect
        if (!pager.isScrollInProgress && kotlin.math.abs(pager.currentPage - a.at) == 1) pager.animateScrollToPage(a.at, animationSpec = tween(220)) else pager.scrollToPage(a.at)
    }
    // Strona wybrana palcem; przewijanie strzałkami samo zna swój cel.
    LaunchedEffect(Unit) {
        var finger = false
        launch { pager.interactionSource.interactions.collect { if (it is DragInteraction.Start) finger = true } }
        snapshotFlow { pager.isScrollInProgress to pager.currentPage }.collect { (moving, page) -> if (!moving && finger) { finger = false; a.show(page) } }
    }

    Box(Modifier.fillMaxSize().background(Color(0xFF0B0E12)).then(ui.host.onMouse { a.touch() }).focusRequester(focus).focusable().pointerInput(a) {
        awaitPointerEventScope { while (true) { val e = awaitPointerEvent(PointerEventPass.Initial); if (a.shown == Long.MAX_VALUE || System.nanoTime() - a.shown < SETTLE) e.changes.forEach { it.consume() } } }
    }) {
        Column(Modifier.fillMaxSize()) {
            if (apart) Bar(ui, a, name, path, wide, true)
            HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth().clipToBounds(), beyondViewportPageCount = 1, userScrollEnabled = !zoomed, key = { it }) { i ->
                val now = i == a.at
                if (Node.isVideo(a.paths[i])) FilmPage(ui, a.paths[i], now, { bars = true; a.touch() }, { if (phone) { bars = !bars; if (hides) a.touch() } }, { if (now) { a.full = !a.full } }) { m -> movie = m; ui.movie = m; if (m != null) zoomed = false }
                else Photo(ui, a.paths[i], now, { zoomed = it }) { if (phone) bars = !bars }
            }
        }
        if (bars) {
            if (!apart) Bar(ui, a, name, path, wide, false)
            val mixed = remember(a) { a.paths.any { Node.isVideo(it) } }
            val side = Modifier.safeDrawingPadding().padding(if (wide) 18.dp else 8.dp); val back = Color.Black.copy(alpha = .5f); val size = if (wide) 60.dp else 48.dp
            if (a.at > 0) IconBtn(Ic.Back, if (mixed) tr("Poprzedni plik", "Previous file") else tr("Poprzednie zdjęcie", "Previous photo"), { a.step(-1) }, back, Color.White, size, Modifier.align(Alignment.CenterStart).then(side))
            if (a.at < a.paths.lastIndex) IconBtn(Ic.Go, if (mixed) tr("Następny plik", "Next file") else tr("Następne zdjęcie", "Next photo"), { a.step(1) }, back, Color.White, size, Modifier.align(Alignment.CenterEnd).then(side))
            movie?.takeIf { !it.failed }?.let { m -> key(m) { FilmBar(m, a, wide, phone, Modifier.align(Alignment.BottomCenter)) { a.touch() } } }
        }
    }
}

@Composable
private fun Bar(ui: Ui, a: Album, name: String, path: String, wide: Boolean, apart: Boolean) = Row(
    Modifier.fillMaxWidth().then(if (apart) Modifier else Modifier.background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = .75f), Color.Transparent))))
        .then(if (apart) Modifier else Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))).padding(if (wide) 14.dp else 6.dp, if (wide) 10.dp else 6.dp).then(if (apart) Modifier else Modifier.padding(bottom = 22.dp)),
    Arrangement.spacedBy(if (wide) 12.dp else 4.dp), Alignment.CenterVertically) {
    val soft = Color.White.copy(alpha = .13f)
    if (!wide) IconBtn(Ic.Back, tr("Zamknij podgląd", "Close preview"), { ui.back() }, fg = Color.White)
    Column(Modifier.weight(1f).padding(start = if (wide) 6.dp else 0.dp)) {
        T(name, if (wide) 17.sp else 16.sp, true, lines = 1)
        if (a.paths.size > 1) T(tr("${a.at + 1} z ${a.paths.size}", "${a.at + 1} of ${a.paths.size}"), 14.sp, color = Color.White.copy(alpha = .75f))
    }
    IconBtn(Ic.Send, tr("Wyślij", "Send"), { ui.sendPath(path) }, if (wide) soft else Color.Transparent, Color.White)
    IconBtn(Ic.Out, tr("Otwórz w innym programie", "Open in another program"), { ui.open(path) }, if (wide) soft else Color.Transparent, Color.White)
    if (wide) IconBtn(Ic.Close, tr("Zamknij podgląd", "Close preview"), { ui.back() }, soft, Color.White)
}

@Composable
private fun Photo(ui: Ui, path: String, current: Boolean, onZoom: (Boolean) -> Unit, onTap: () -> Unit) {
    val z = remember(path) { Zoom() }; val scope = rememberCoroutineScope()
    var img by remember(path) { mutableStateOf<ImageBitmap?>(null) }
    var failed by remember(path) { mutableStateOf(false) }
    LaunchedEffect(path) {
        withContext(Dispatchers.IO) {
            // Miniatura jest zwykle gotowa, więc ekran nie jest pusty, zanim wczyta się całe zdjęcie.
            if (current) ui.host.thumbnail(path, 320)?.let { img = it }
            val b = ui.host.picture(path); if (b != null) img = b else failed = img == null
        }
    }
    LaunchedEffect(current) { if (!current) z.set(1f, Offset.Zero) }
    if (current) LaunchedEffect(z.k > 1f) { onZoom(z.k > 1f) }
    val b = img
    if (b != null) z.image = IntSize(b.width, b.height)
    val tap by rememberUpdatedState(onTap)
    Box(Modifier.fillMaxSize().clipToBounds().pointerInput(z) {
        z.box = size
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            var gone = Offset.Zero; var moving = false
            do {
                val e = awaitPointerEvent(); val pan = e.calculatePan(); val two = e.changes.count { it.pressed } > 1
                gone += pan
                if (two || z.k > 1f && gone.getDistance() > viewConfiguration.touchSlop) moving = true
                if (moving && (two || z.k > 1f)) {
                    val c = e.calculateCentroid(useCurrent = false)
                    if (c != Offset.Unspecified) z.set(z.k * e.calculateZoom(), z.fromCenter(c), pan)
                    e.changes.forEach { if (it.positionChanged()) it.consume() }
                }
            } while (e.changes.any { it.pressed })
        }
    }.pointerInput(z) {
        detectTapGestures(onDoubleTap = { o ->
            val from = z.k; val to = if (from > 1f) 1f else CLOSEUP; val c = z.fromCenter(o)
            scope.launch { animate(from, to, animationSpec = tween(180)) { v, _ -> z.set(v, c) } }
        }) { tap() }
    }.pointerInput(z) {
        awaitPointerEventScope { while (true) {
            val e = awaitPointerEvent(); if (e.type != PointerEventType.Scroll) continue
            val c = e.changes.first(); z.set(z.k * if (c.scrollDelta.y < 0) 1.2f else if (c.scrollDelta.y > 0) 1 / 1.2f else 1f, z.fromCenter(c.position)); c.consume()
        } }
    }, Alignment.Center) {
        if (b != null) Image(b, path.substringAfterLast('/'), Modifier.fillMaxSize().graphicsLayer { scaleX = z.k; scaleY = z.k; translationX = z.shift.x; translationY = z.shift.y }, contentScale = ContentScale.Fit)
        else if (failed) Column(Modifier.widthIn(max = 420.dp).padding(horizontal = 70.dp), Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally) {
            Icon(Ic.Image, 40.dp, Color.White.copy(alpha = .7f)); T(tr("Tego zdjęcia nie da się tu pokazać.", "This photo can't be shown here."), bold = true)
            Pill(tr("Otwórz inaczej", "Open another way"), { ui.open(path) }, icon = Ic.Out, tone = Tone.Tint)
        }
    }
}
