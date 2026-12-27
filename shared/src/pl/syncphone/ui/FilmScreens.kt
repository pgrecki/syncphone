package pl.syncphone.ui

import pl.syncphone.core.tr
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private var loud = 1f
/** Wycisza film, a przy drugim naciśnięciu przywraca poprzednią głośność. */
fun Movie.mute() { val v = volume ?: return; if (v > 0f) { loud = v; volume = 0f } else volume = loud }

/** Minuty i sekundy, a w długim filmie także godziny. */
fun clock(ms: Long): String { val s = ms / 1000; return if (s < 3600) "%d:%02d".format(s / 60, s % 60) else "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) }

/** Film na całej stronie podglądu. Odtwarzacz istnieje tylko na stronie, na którą się patrzy. */
@Composable
internal fun FilmPage(ui: Ui, path: String, current: Boolean, touched: () -> Unit, onTap: () -> Unit, onFull: () -> Unit, onMovie: (Movie?) -> Unit) {
    var poster by remember(path) { mutableStateOf<ImageBitmap?>(null) }
    var movie by remember(path) { mutableStateOf<Movie?>(null) }
    LaunchedEffect(path) { poster = withContext(Dispatchers.IO) { ui.host.thumbnail(path, 320) } }
    if (current) DisposableEffect(path) {
        val m = ui.host.movie(path); movie = m; onMovie(m)
        onDispose { movie = null; onMovie(null); m.close() }
    }
    val m = movie; val tap by rememberUpdatedState(onTap); val full by rememberUpdatedState(onFull); val moved by rememberUpdatedState(touched)
    val gestures = if (m == null) Modifier else if (ui.host.phone) Modifier.pointerInput(m) {
        detectTapGestures(onDoubleTap = { o -> m.skip(if (o.x < size.width / 2) -10_000 else 10_000); moved() }) { tap() }
    } else Modifier.pointerInput(m) {
        var last = 0L
        // Klik działa od razu, a drugi klik dwukliku sam go cofa.
        detectTapGestures { if (m.playing) m.pause() else m.play(); val now = System.nanoTime(); if (now - last < 350_000_000) { last = 0; full() } else last = now }
    }
    Box(Modifier.fillMaxSize().then(gestures), Alignment.Center) {
        if (m != null && !m.failed) m.Picture(Modifier.fillMaxSize())
        val b = poster
        if (b != null && (m == null || m.shape == 0f && !m.failed)) Image(b, path.substringAfterLast('/'), Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        if (m != null && m.failed) Column(Modifier.widthIn(max = 420.dp).padding(horizontal = 70.dp), Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally) {
            Icon(Ic.Video, 40.dp, Color.White.copy(alpha = .7f)); T(tr("Tego filmu nie da się tu odtworzyć.", "This video can't be played here."), bold = true)
            Pill(tr("Otwórz inaczej", "Open another way"), { ui.open(path) }, icon = Ic.Out, tone = Tone.Tint)
        } else if (m == null || !m.playing) Box(Modifier.size(76.dp).clip(CIRCLE).background(Color.Black.copy(alpha = .5f)), Alignment.Center) { Icon(Ic.Play, 36.dp, Color.White) }
    }
    LaunchedEffect(m, m?.playing) { ui.host.awake(m?.playing == true) }
    DisposableEffect(Unit) { onDispose { ui.host.awake(false) } }
}

private val CIRCLE = androidx.compose.foundation.shape.CircleShape

/** Przyciski filmu: granie, miejsce, głośność i cały ekran. */
@Composable
internal fun FilmBar(m: Movie, a: Album, wide: Boolean, phone: Boolean, modifier: Modifier, touched: () -> Unit) {
    var at by remember { mutableStateOf(m.at()) }
    /** Miejsce pod palcem w trakcie przeciągania. */
    var drag by remember { mutableStateOf<Float?>(null) }
    var resume by remember { mutableStateOf(false) }
    LaunchedEffect(m) { while (true) { at = m.at(); delay(100) } }
    // Podgląd w trakcie przeciągania: najwyżej kilka skoków na sekundę, bo każdy wymaga dekodowania.
    LaunchedEffect(m) { var done: Float? = null; while (true) { val d = drag; if (d != null && d != done) m.seek((d * m.length).toLong(), true); done = d; delay(120) } }
    val soft = Color.White.copy(alpha = .3f); val front = Color(0xff86a3ff)
    CompositionLocalProvider(LocalContentColor provides Color.White) {
        Row(modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .8f)))).pointerInput(Unit) { detectTapGestures { touched() } }
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)).padding(start = if (wide) 18.dp else 8.dp, end = if (wide) 18.dp else 8.dp, top = 34.dp, bottom = if (wide) 12.dp else 8.dp),
            Arrangement.spacedBy(if (wide) 10.dp else 4.dp), Alignment.CenterVertically) {
            if (m.playing || drag != null && resume) IconBtn(Ic.Pause, tr("Zatrzymaj", "Pause"), { m.pause(); touched() }, fg = Color.White)
            else IconBtn(Ic.Play, tr("Odtwórz", "Play"), { m.play(); touched() }, fg = Color.White)
            val length = m.length; val now = drag?.let { (it * length).toLong() } ?: at
            T(clock(now), 14.sp, true, lines = 1)
            if (length > 0) {
                Level(drag ?: (at.toFloat() / length).coerceIn(0f, 1f), front, soft, Modifier.weight(1f), tr("Miejsce w filmie", "Position in the video"), {
                    drag?.let { m.seek((it * length).toLong()); at = (it * length).toLong() }; drag = null; if (resume) m.play(); resume = false; touched()
                }) { if (drag == null) { resume = m.playing; m.pause() }; drag = it; touched() }
                T(clock(length), 14.sp, lines = 1)
            } else Spacer(Modifier.weight(1f))
            m.volume?.let { v ->
                IconBtn(if (v == 0f) Ic.Silent else Ic.Volume, if (v == 0f) tr("Włącz dźwięk", "Unmute") else tr("Wycisz", "Mute"), { m.mute(); touched() }, fg = Color.White)
                if (wide) Level(v, Color.White, soft, Modifier.width(96.dp)) { m.volume = it; touched() }
            }
            if (!phone || m.shape > 1f || a.full) IconBtn(Ic.Full, if (a.full) tr("Zamknij pełny ekran", "Exit full screen") else tr("Pełny ekran", "Full screen"), { a.full = !a.full; touched() }, fg = Color.White)
        }
    }
}
