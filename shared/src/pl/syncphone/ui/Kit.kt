package pl.syncphone.ui

import pl.syncphone.core.Node
import pl.syncphone.core.tr
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Kolory z makiety „Album”: pomarańczowy to telefon, niebieski to komputer. */
class Palette(
    val bg: Color, val ink: Color, val mut: Color, val card: Color, val phone: Color, val computer: Color,
    val btn: Color, val onBtn: Color, val phoneTint: Color, val computerTint: Color, val phoneInk: Color, val computerInk: Color, val dark: Boolean,
)
private fun c(v: Long) = Color(0xff000000 or v)
val Light = Palette(c(0xffffff), c(0x20242b), c(0x5f6672), c(0xf1f3f6), c(0xd9480f), c(0x2f5bea), c(0x20242b), c(0xffffff), c(0xfdebe2), c(0xe6ecff), c(0xa8370a), c(0x2347c4), false)
val Dark = Palette(c(0x0f1216), c(0xeef1f5), c(0xa0a8b4), c(0x1c2128), c(0xff8f5e), c(0x86a3ff), c(0xeef1f5), c(0x0f1216), c(0x3b2116), c(0x1d2a52), c(0xffb796), c(0xb7c8ff), true)

/** Jeden zestaw narożników dla całej aplikacji. */
object R { val xs = RoundedCornerShape(5.dp); val s = RoundedCornerShape(7.dp); val m = RoundedCornerShape(10.dp); val l = RoundedCornerShape(12.dp); val xl = RoundedCornerShape(16.dp) }

val LocalPalette = staticCompositionLocalOf { Light }
val p: Palette @Composable @ReadOnlyComposable get() = LocalPalette.current

@Composable
fun SyncTheme(dark: Boolean, font: FontFamily, back: Color? = null, content: @Composable () -> Unit) {
    val t = if (dark) Dark else Light
    val scheme = (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = t.computer, onPrimary = t.bg, background = t.bg, onBackground = t.ink, surface = t.bg, onSurface = t.ink,
        surfaceContainer = t.card, onSurfaceVariant = t.mut)
    CompositionLocalProvider(LocalPalette provides t) {
        val type = Typography().run { copy(bodyLarge = bodyLarge.copy(fontFamily = font, letterSpacing = 0.sp), labelLarge = labelLarge.copy(fontFamily = font, letterSpacing = 0.sp)) }
        MaterialTheme(colorScheme = scheme, typography = type) {
            ProvideTextStyle(TextStyle(fontFamily = font, fontSize = 16.sp, lineHeight = 22.sp, letterSpacing = 0.sp, color = t.ink)) {
                CompositionLocalProvider(LocalContentColor provides t.ink) { Box(Modifier.fillMaxSize().background(back ?: t.bg)) { content() } }
            }
        }
    }
}

private fun circle(x: Double, y: Double, r: Double) = "M${x - r} ${y}a$r $r 0 1 0 ${2 * r} 0a$r $r 0 1 0 ${-2 * r} 0"
private fun rect(x: Double, y: Double, w: Double, h: Double, r: Double) =
    "M${x + r} ${y}h${w - 2 * r}a$r $r 0 0 1 $r ${r}v${h - 2 * r}a$r $r 0 0 1 ${-r} ${r}h${2 * r - w}a$r $r 0 0 1 ${-r} ${-r}v${2 * r - h}a$r $r 0 0 1 $r ${-r}z"

enum class Ic(d: String) {
    Folder("M3 6.5h6l2 2.5h10v10H3z"), Send("M12 20V5M6 11l6-6 6 6"),
    Clip(rect(5.0, 5.0, 14.0, 16.0, 2.0) + "M9 3h6v4H9z"),
    Devices(rect(2.5, 5.0, 13.0, 10.0, 1.5) + "M1.5 18.5h12" + rect(16.0, 9.0, 6.0, 11.0, 1.5)),
    Share(circle(6.0, 12.0, 2.5) + circle(17.0, 6.0, 2.5) + circle(17.0, 18.0, 2.5) + "M8.3 10.8l6.4-3.5M8.3 13.2l6.4 3.5"),
    Image(rect(3.0, 4.0, 18.0, 16.0, 2.0) + "M4 17l5-5 4 4 3-3 4 4" + circle(15.5, 9.0, 1.5)),
    Doc("M6 3h8l4 4v14H6zM9 12h6M9 16h6"),
    Phone(rect(7.0, 2.5, 10.0, 19.0, 2.0) + "M11 18.5h2"), Laptop(rect(4.0, 5.0, 16.0, 11.0, 1.5) + "M2 19h20"),
    Plus("M12 5v14M5 12h14"), Minus("M5 12h14"), Back("M15 5l-7 7 7 7"), User(circle(12.0, 8.0, 4.0) + "M4 21a8 8 0 0 1 16 0"),
    Gear("M4 7h9M17 7h3M4 17h3M11 17h9" + circle(15.0, 7.0, 2.2) + circle(9.0, 17.0, 2.2)),
    Trash("M4 7h16M9 7V4h6v3M6 7l1 13h10l1-13M10 11v5M14 11v5"),
    Bolt("M13 3L5 13.5h6L10 21l8-10.5h-6z"),     Bell("M6 16v-5a6 6 0 0 1 12 0v5l1.5 2h-15zM10 21h4"), Close("M6 6l12 12M18 6L6 18"),
    Globe(circle(12.0, 12.0, 9.0) + "M3 12h18M12 3c3.5 3.5 3.5 14.500 0 18c-3.5-3.5-3.5-14.500 0-18"),
    Sync("M4 9h13l-3.5-3.5M20 15H7l3.5 3.5"), Right("M4 12h15l-5-5M19 12l-5 5"), Left("M20 12H5l5-5M5 12l5 5"),
    Live(rect(3.0, 5.0, 18.0, 12.0, 2.0) + "M10 8.5v5l4-2.5zM8 20h8"), Volume("M4 9h4l5-4v14l-5-4H4zM16.5 9a4 4 0 0 1 0 6M19 6.5a8 8 0 0 1 0 11"),
    Silent("M4 9h4l5-4v14l-5-4H4zM16.5 9.5l5 5M21.5 9.5l-5 5"), Head("M4 17v-4a8 8 0 0 1 16 0v4" + rect(3.0, 14.0, 4.0, 6.0, 1.5) + rect(17.0, 14.0, 4.0, 6.0, 1.5)), Full("M4 9V4h5M15 4h5v5M20 15v5h-5M9 20H4v-5"),
    Shot("M4 8h4l1.5-2.5h5L16 8h4v11H4z" + circle(12.0, 13.0, 3.2)), Mouse("M5 4l14 7-6 2-2 6z"), Home(circle(12.0, 12.0, 7.0)), Square(rect(5.0, 5.0, 14.0, 14.0, 2.0)),
    Lock(rect(5.0, 11.0, 14.0, 9.0, 2.0) + "M8 11V8a4 4 0 0 1 8 0v3"),
    Mic(rect(9.0, 3.0, 6.0, 11.0, 3.0) + "M5 11a7 7 0 0 0 14 0M12 18v3"), Video(rect(3.0, 7.0, 12.0, 10.0, 2.0) + "M15 11l6-3v8l-6-3z"),
    Pad(rect(4.0, 3.0, 16.0, 18.0, 2.5) + "M4 14h16M12 14v7"), Keys(rect(2.5, 6.0, 19.0, 12.0, 2.0) + "M6 10h.01M10 10h.01M14 10h.01M18 10h.01M7 14h10"),
    Note("M9 18V6l10-2v12" + circle(6.5, 18.0, 2.5) + circle(16.5, 16.0, 2.5)), Show(rect(3.0, 4.0, 18.0, 12.0, 1.5) + "M12 16v4M8 20h8"),
    Play("M8 5l11 7-11 7z"), Pause("M8 5v14M16 5v14"), Prev("M18 6l-8 6 8 6zM6 6v12"), Next("M6 6l8 6-8 6zM18 6v12"), Go("M9 5l7 7-7 7"),
    Msg("M4 5h16v11H10l-5 4v-4H4z"), Mail(rect(3.0, 5.0, 18.0, 14.0, 2.0) + "M3 8l9 6 9-6"), Call("M6 3h4l2 5-3 2a12 12 0 0 0 5 5l2-3 5 2v4a2 2 0 0 1-2 2A17 17 0 0 1 4 5a2 2 0 0 1 2-2z"),
    Rule("M13 3L6 13h5l-1 8 7-10h-5z"), Moon("M20 14.5A8.5 8.5 0 0 1 9.5 4a8.5 8.5 0 1 0 10.5 10.5z"), Sort("M3 6.5h6l2 2.5h10v10H3zM12 11.5v5M9.5 14l2.5 2.5 2.5-2.5"),
    Battery(rect(3.0, 8.0, 16.0, 9.0, 2.0) + "M21.5 11v3M6.5 11.5v2"), House("M3.5 11.5L12 4l8.5 7.5M6 10v10h12V10"), Clock(circle(12.0, 12.0, 8.5) + "M12 7v5l3.5 2"),
    Out("M13.5 4H20v6.500M20 4l-9 9M18 14v6H4V6h6"), Plug("M9 3v5M15 3v5M6 8h12v3a6 6 0 0 1-12 0zM12 17v4"),
    Flip("M12 4v16M9 7l-5 10h5zM15 7l5 10h-5z"), Light("M13 3L6 13h5l-1 8 7-10h-5z"),
    More(circle(12.0, 5.0, .9) + circle(12.0, 12.0, .9) + circle(12.0, 19.0, .9)), Check("M5 12.5l4.5 4.5L19 7.5"), Down("M7 10l5 5 5-5"), CallEnd("M2.5 14.5c5.500-5.500 13.500-5.500 19 0v2.500l-5 1.500-1.500-4a11 11 0 0 0-6 0l-1.500 4-5-1.500z"), Dots("M6 6h.01M12 6h.01M18 6h.01M6 12h.01M12 12h.01M18 12h.01M6 18h.01M12 18h.01M18 18h.01"), MicOff("M9 6a3 3 0 0 1 6 0v4M9 9.500V11a3 3 0 0 0 4.500 2.600M5 11a7 7 0 0 0 11 5.700M19 11a7 7 0 0 1-.7 3M12 18v3M4 4l16 16"), Get("M12 4v11M6.5 10l5.5 5.5 5.5-5.5M5 20h14");
    val path: Path by lazy { PathParser().parsePathString(d).toPath() }
}

@Composable
fun Icon(i: Ic, size: Dp = 22.dp, color: Color = LocalContentColor.current, label: String? = null) {
    Canvas(Modifier.size(size).then(if (label != null) Modifier.semantics { contentDescription = label } else Modifier)) {
        scale(this.size.width / 24f, Offset.Zero) { drawPath(i.path, color, style = Stroke(1.75f, cap = StrokeCap.Round, join = StrokeJoin.Round)) }
    }
}

@Composable
fun T(s: String, size: TextUnit = 16.sp, bold: Boolean = false, color: Color = LocalContentColor.current, modifier: Modifier = Modifier, lines: Int = Int.MAX_VALUE) =
    Text(s, modifier, color = color, fontSize = size, fontWeight = if (bold) FontWeight.Bold else null, lineHeight = size * 1.35, maxLines = lines, overflow = TextOverflow.Ellipsis)

@Composable
fun H1(s: String, size: TextUnit = 30.sp, modifier: Modifier = Modifier, lines: Int = 3) =
    Text(s, modifier.semantics { heading() }, color = LocalContentColor.current, fontSize = size, lineHeight = size * 1.12, fontWeight = FontWeight.Bold, letterSpacing = (-.02).em, maxLines = lines, overflow = TextOverflow.Ellipsis)
@Composable fun H2(s: String) = Text(s, Modifier.semantics { heading() }, fontSize = 17.sp, fontWeight = FontWeight.Bold)
@Composable fun Mut(s: String, size: TextUnit = 15.sp, modifier: Modifier = Modifier, lines: Int = 4) = T(s, size, color = p.mut, modifier = modifier, lines = lines)

enum class Tone { Main, Card, Tint, Clear }

@Composable
fun Pill(s: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: Ic? = null, tone: Tone = Tone.Main, big: Boolean = false, enabled: Boolean = true) {
    val bg = when (tone) { Tone.Main -> p.btn; Tone.Card -> p.card; Tone.Tint -> p.computerTint; Tone.Clear -> Color.Transparent }
    val fg = when (tone) { Tone.Main -> p.onBtn; Tone.Card, Tone.Clear -> p.ink; Tone.Tint -> p.computerInk }
    Row(modifier.heightIn(min = if (big) 54.dp else 44.dp).alpha(if (enabled) 1f else .45f).clip(R.m).background(bg)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 16.dp, vertical = 6.dp),
        Arrangement.spacedBy(9.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
        if (icon != null) Icon(icon, 19.dp, fg)
        Text(s, color = fg, fontSize = if (big) 17.sp else 15.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun IconBtn(i: Ic, label: String, onClick: () -> Unit, bg: Color = Color.Transparent, fg: Color = p.ink, size: Dp = 48.dp, modifier: Modifier = Modifier) =
    Box(modifier.size(size).clip(R.m).background(bg).clickable(role = Role.Button, onClick = onClick), Alignment.Center) { Icon(i, 22.dp, fg, label) }

@Composable
fun Tag(i: Ic?, s: String, phone: Boolean) = Row(
    Modifier.clip(R.s).background(if (phone) p.phoneTint else p.computerTint).padding(horizontal = 9.dp, vertical = 5.dp),
    Arrangement.spacedBy(7.dp), Alignment.CenterVertically) {
    val fg = if (phone) p.phoneInk else p.computerInk
    if (i != null) Icon(i, 16.dp, fg)
    Text(s, color = fg, fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun Dot(on: Boolean) = Box(Modifier.size(22.dp).border(if (on) 6.5.dp else 1.5.dp, if (on) p.computer else p.mut, CircleShape))

@Composable
fun Choice(icon: Ic, tint: Color, name: String, about: String, on: Boolean, onClick: () -> Unit) = Row(
    Modifier.fillMaxWidth().clip(R.l).background(if (on) p.computerTint else p.card).selectable(on, role = Role.RadioButton, onClick = onClick).heightIn(min = 62.dp).padding(horizontal = 16.dp, vertical = 9.dp),
    Arrangement.spacedBy(13.dp), Alignment.CenterVertically) {
    Icon(icon, 23.dp, tint)
    Column(Modifier.weight(1f)) { T(name, bold = true); Mut(about, 14.sp) }
    Dot(on)
}

/** Przełącznik z opisem; ikona pomaga szybko znaleźć ustawienie. */
@Composable
fun Tick(name: String, about: String, on: Boolean, icon: Ic? = null, pad: Dp = 0.dp, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().toggleable(on, role = Role.Switch, onValueChange = onChange).heightIn(min = 60.dp).padding(horizontal = pad, vertical = 8.dp),
    Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
    if (icon != null) Icon(icon, 23.dp, p.mut)
    Column(Modifier.weight(1f)) { T(name, bold = true); if (about.isNotEmpty()) Mut(about, 14.sp) }
    Knob(on)
}

@Composable
private fun Knob(on: Boolean) {
    val x by animateFloatAsState(if (on) 1f else 0f)
    val track = lerp(p.mut.copy(alpha = .45f), p.computer, x); val knob = if (p.dark && on) p.bg else Color.White
    Canvas(Modifier.size(44.dp, 26.dp)) {
        drawRoundRect(track, cornerRadius = CornerRadius(8.dp.toPx()))
        val k = 20.dp.toPx(); val m = 3.dp.toPx()
        drawRoundRect(knob, Offset(m + (size.width - k - 2 * m) * x, m), Size(k, k), CornerRadius(5.5.dp.toPx()))
    }
}

/** Reguła: opis może otwierać jej szczegóły, a przełącznik działa osobno. */
@Composable
fun RuleRow(icon: Ic, name: String, about: String, on: Boolean, open: (() -> Unit)?, onChange: (Boolean) -> Unit) {
    if (open == null) { Tick(name, about, on, icon, 16.dp, onChange); return }
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).clickable(role = Role.Button, onClick = open).heightIn(min = 60.dp).padding(start = 16.dp, top = 8.dp, bottom = 8.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
            Icon(icon, 23.dp, p.mut); Column(Modifier.weight(1f)) { T(name, bold = true); Mut(about, 14.sp) }; Icon(Ic.Go, 18.dp, p.mut) }
        Box(Modifier.fillMaxHeight().toggleable(on, role = Role.Switch, onValueChange = onChange).semantics { contentDescription = name }.padding(start = 14.dp, end = 16.dp), Alignment.Center) { Knob(on) }
    }
}

/** Kafelek do wyboru, z ikoną. */
@Composable
fun Chip(icon: Ic, name: String, on: Boolean, modifier: Modifier = Modifier, pick: () -> Unit) = Row(
    modifier.clip(R.m).background(if (on) p.btn else p.card).selectable(on, role = Role.RadioButton, onClick = pick).heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 6.dp),
    Arrangement.spacedBy(8.dp), Alignment.CenterVertically) { val c = if (on) p.onBtn else p.ink; Icon(icon, 20.dp, c); T(name, 15.sp, true, c, lines = 2) }

/** Ustawienia zebrane w jednej karcie, oddzielone cienkimi liniami. */
@Composable
fun Group(vararg rows: (@Composable () -> Unit)?) = Column(Modifier.fillMaxWidth().clip(R.l).background(p.card)) {
    rows.filterNotNull().forEachIndexed { i, r -> if (i > 0) Box(Modifier.fillMaxWidth().padding(start = 16.dp).height(1.dp).background(p.mut.copy(alpha = .18f))); r() }
}

@Composable
fun <A> Segments(options: List<Pair<String, A>>, now: A, pick: (A) -> Unit) = Row(Modifier.fillMaxWidth().clip(R.m).background(p.card).padding(4.dp), Arrangement.spacedBy(4.dp)) {
    for ((n, v) in options) Box(Modifier.weight(1f).heightIn(min = 40.dp).clip(R.s).background(if (v == now) p.btn else Color.Transparent).selectable(v == now, role = Role.RadioButton) { pick(v) }, Alignment.Center) {
        T(n, 14.sp, true, if (v == now) p.onBtn else p.ink, lines = 1) }
}

/** Ikona urządzenia na tle w jego kolorze. */
@Composable
fun Tile(i: Ic, phone: Boolean, on: Boolean = true) = Box(Modifier.size(46.dp).clip(R.m).background(if (!on) p.mut.copy(alpha = .15f) else if (phone) p.phoneTint else p.computerTint), Alignment.Center) {
    Icon(i, 26.dp, if (!on) p.mut else if (phone) p.phone else p.computer)
}

@Composable
fun Field(label: String?, value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier, hint: String = "", trailing: @Composable (() -> Unit)? = null) =
    Column(modifier, Arrangement.spacedBy(8.dp)) {
        if (label != null) H2(label)
        // Kliknięcie obok samego tekstu też ma zaczynać pisanie.
        val focus = remember { FocusRequester() }
        Row(Modifier.fillMaxWidth().clip(R.m).background(p.card).pointerInput(Unit) { detectTapGestures { focus.requestFocus() } }.heightIn(min = 50.dp).padding(start = 16.dp, end = if (trailing != null) 4.dp else 16.dp), verticalAlignment = Alignment.CenterVertically) {
            BasicTextField(value, onChange, Modifier.weight(1f).focusRequester(focus).semantics { contentDescription = label ?: hint }, singleLine = true, cursorBrush = SolidColor(p.computer),
                textStyle = LocalTextStyle.current.copy(color = p.ink)) { inner -> Box { if (value.isEmpty()) Mut(hint, 16.sp, lines = 1); inner() } }
            trailing?.invoke()
        }
    }

@Composable
fun Menu(current: String, options: List<Pair<String, () -> Unit>>, label: String) {
    var open by remember { mutableStateOf(false) }
    Box {
        Row(Modifier.clip(R.m).background(p.computerTint).clickable(onClickLabel = label, role = Role.DropdownList) { open = true }
            .heightIn(min = 44.dp).padding(start = 14.dp, end = 8.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
            T(current, 14.sp, true, p.computerInk, lines = 1); Icon(Ic.Down, 18.dp, p.computerInk)
        }
        Popup(open, { open = false }, options)
    }
}

@Composable
fun Popup(open: Boolean, close: () -> Unit, options: List<Pair<String, () -> Unit>>) =
    DropdownMenu(open, close, shape = R.l, containerColor = p.card) {
        for ((n, f) in options) DropdownMenuItem({ T(n, 15.sp) }, { close(); f() })
    }

@Composable
fun Avatar(name: String, phone: Boolean) = Box(Modifier.size(44.dp).clip(CircleShape).background(if (phone) p.phoneTint else p.computerTint), Alignment.Center) {
    T(name.trim().take(1).uppercase().ifEmpty { "?" }, 18.sp, true, if (phone) p.phoneInk else p.computerInk)
}

@Composable
fun Bar(part: Float, modifier: Modifier = Modifier) {
    val v by animateFloatAsState(part)
    val back = p.card; val front = p.phone
    Canvas(modifier.fillMaxWidth().height(6.dp).semantics { contentDescription = "${(part * 100).toInt()}%" }) {
        drawRoundRect(back, cornerRadius = CornerRadius(size.height)); drawRoundRect(front, size = Size(size.width * v, size.height), cornerRadius = CornerRadius(size.height))
    }
}

@Composable
fun Logo() = Row(Modifier.semantics { contentDescription = "SyncPhone" }, Arrangement.spacedBy(3.dp)) {
    for (c in listOf(p.phone, p.computer)) Box(Modifier.size(9.dp, 22.dp).clip(RoundedCornerShape(3.dp)).background(c))
}

@Composable
fun Qr(text: String, size: Dp) {
    val m = remember(text) { QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 0, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.L)) }
    Canvas(Modifier.size(size).clip(R.m).background(Color.White).padding(size * .07f).semantics { contentDescription = tr("Kod QR do połączenia", "QR code for connecting") }) {
        val s = this.size.width / m.width
        val path = Path()
        for (y in 0 until m.height) for (x in 0 until m.width) if (m[x, y]) path.addRect(androidx.compose.ui.geometry.Rect(x * s, y * s, (x + 1) * s + .3f, (y + 1) * s + .3f))
        drawPath(path, Color(0xff16181d))
    }
}

/** Ilustracja dla folderów bez zdjęć. */
@Composable
fun Papers(modifier: Modifier = Modifier) = Canvas(modifier.background(Color(0xffb9c8f5))) {
    val h = size.height * .86f; val w = h * .62f; val cx = size.width / 2; val top = size.height * .2f
    fun sheet(dx: Float, deg: Float, col: Color, dy: Float) = drawContext.canvas.run {
        save(); translate(cx + dx, top + dy + h / 2); rotate(deg); drawRoundRect(-w / 2, -h / 2, w / 2, h / 2, w * .1f, w * .1f, Paint().apply { color = col; isAntiAlias = true })
        if (deg == 0f) for ((k, c) in listOf(Color(0xff2f5bea), Color(0xffc3cad6), Color(0xffc3cad6)).withIndex())
            drawRoundRect(-w * .3f, -h * .36f + k * h * .13f, if (k == 0) 0f else w * .16f, -h * .31f + k * h * .13f, 6f, 6f, Paint().apply { color = c })
        restore()
    }
    sheet(-w * .52f, -7f, Color(0xffdce5fb), h * .1f); sheet(w * .52f, 7f, Color(0xffeef2fd), h * .1f); sheet(0f, 0f, Color.White, 0f)
}

@Composable
fun Thumb(host: Host, path: String?, px: Int, modifier: Modifier = Modifier) {
    // Poprzedni obraz zostaje, dopóki nowy się nie wczyta; inaczej okładki by migały.
    var img by remember { mutableStateOf<ImageBitmap?>(null) }
    var failed by remember { mutableStateOf(path == null) }
    if (path != null) LaunchedEffect(path, px) { val b = withContext(Dispatchers.IO) { host.thumbnail(path, px) }; img = b; failed = b == null }
    Box(modifier.background(p.card), Alignment.Center) {
        val b = img
        if (b != null) Image(b, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) else if (failed) Icon(if (path != null && Node.isVideo(path)) Ic.Video else Ic.Image, 26.dp, p.mut)
        if (b != null && path != null && Node.isVideo(path)) Box(Modifier.size(34.dp).clip(CircleShape).background(Color.Black.copy(alpha = .5f)), Alignment.Center) { Icon(Ic.Play, 18.dp, Color.White) }
    }
}

/** Okładka folderu: duże zdjęcie i dwa mniejsze, jak w albumie. */
@Composable
fun Cover(host: Host, covers: List<String>, height: Dp, radius: Dp = 12.dp, wide: Boolean = true) = Box(Modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(radius))) {
    when {
        covers.isEmpty() -> Papers(Modifier.fillMaxSize())
        covers.size < 3 || !wide -> Thumb(host, covers[0], 700, Modifier.fillMaxSize())
        else -> Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            Thumb(host, covers[0], 700, Modifier.weight(2f).fillMaxHeight())
            Column(Modifier.weight(1f), Arrangement.spacedBy(3.dp)) { for (k in 1..2) Thumb(host, covers[k], 350, Modifier.weight(1f).fillMaxWidth()) }
        }
    }
}

@Composable
fun Sheet(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) = Box(
    Modifier.fillMaxSize().background(Color.Black.copy(alpha = .55f)).clickable(remember { MutableInteractionSource() }, null, onClick = onDismiss).padding(20.dp).safeDrawingPadding(), Alignment.Center) {
    Column(Modifier.widthIn(max = 440.dp).fillMaxWidth().clip(R.xl).background(p.bg).clickable(remember { MutableInteractionSource() }, null) {}
        .verticalScroll(rememberScrollState()).padding(24.dp), Arrangement.spacedBy(16.dp), content = content)
}
