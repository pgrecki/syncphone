package pl.syncphone.android

import pl.syncphone.core.tr
import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import pl.syncphone.core.Feed
import pl.syncphone.ui.*

/** Karta z pytaniem o ekran i dźwięk oraz z pomocą przy włączaniu sterowania. */
class AskActivity : ComponentActivity() {
    private var ask by mutableStateOf<LivePhone.Ask?>(null)
    private var help by mutableStateOf(false)
    /** Pomoc przy dostępie do powiadomień zamiast sterowania. */
    private var notes by mutableStateOf(false)
    /** Trwa okno Androida, więc nasza karta jest schowana. */
    private var system by mutableStateOf(false)
    private var answered = false

    private val sound = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok || ask?.feeds?.contains(Feed.SCREEN) == true) capture() else no() }
    private val call = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { calls() }
    private val screen = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val d = r.data
        if (r.resultCode == Activity.RESULT_OK && d != null && ask != null && LivePhone.ask === ask) { accept(d) } else no()
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b); enableEdgeToEdge()
        // Po odtworzeniu okna przez system wynik zgody jeszcze przyjdzie, więc nie pytamy drugi raz.
        system = b?.getBoolean("system") == true
        if (system) { ask = LivePhone.ask; LivePhone.askScreen = this; if (ask == null) { finish(); return } } else take(intent)
        setContent { SyncTheme(isSystemInDarkTheme(), figtree, Color.Transparent) { if (help) Help() else ask?.let { if (!system) Question(it) } } }
    }
    override fun onNewIntent(i: Intent) { super.onNewIntent(i); setIntent(i); take(i) }
    override fun onSaveInstanceState(b: Bundle) { super.onSaveInstanceState(b); b.putBoolean("system", system) }

    private fun take(i: Intent) {
        if (i.action == LiveControl.HELP || i.action == NOTES) { help = true; notes = i.action == NOTES; return }
        if (!hasFiles()) { finish(); return }
        help = false; LivePhone.askScreen = this
        if (i.action == LivePhone.AGAIN && LivePhone.ask == null) {
            val ui = Hub.ensure(); if (ui.node.config.background) SyncService.start(this)
            i.getStringExtra("komputer")?.let { ui.live(it, Feed.SCREEN, true) }
            window.decorView.postDelayed({ if (ask == null && !help) finish() }, 3000)
            return
        }
        val a = LivePhone.ask ?: run { finish(); return }
        if (a === ask && system) return
        ask = a
        // Kamera i mikrofon przychodzą jako dwie prośby tuż po sobie.
        if (a.direct) { if (a.call) { system = true; window.decorView.postDelayed({ if (LivePhone.ask === a) next() }, 250) } else next() }
    }

    override fun onResume() { super.onResume(); if (help && notes) { if (NoteService.allowed(this)) finish() } else if (help && LiveControl.ready) { LiveControl.set(true, false); finish() } }
    override fun onStart() { super.onStart(); Hub.onScreen(true) }
    override fun onStop() { super.onStop(); Hub.onScreen(false) }
    override fun onDestroy() {
        if (LivePhone.askScreen === this) LivePhone.askScreen = null
        if (isFinishing && !answered && ask != null && LivePhone.ask === ask) LivePhone.denied()
        if (isFinishing) Hub.rest()
        super.onDestroy()
    }

    private fun no() { answered = true; if (LivePhone.ask === ask) LivePhone.denied(); if (!isFinishing) finish() }
    private fun accept(d: Intent?) { answered = true; LivePhone.askScreen = null; LivePhone.allowed(d); finish() }
    private fun missing() = Calls.needs(ask?.feeds ?: emptySet()).filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
    /** Wystarczy zgoda na jedno z dwojga: kamera może działać bez mikrofonu i odwrotnie. */
    private fun calls() { if (ask != null && LivePhone.ask === ask && missing().size < Calls.needs(ask!!.feeds).size) accept(null) else no() }
    private fun next() { system = true; if (ask?.call == true) { val m = missing(); if (m.isEmpty()) calls() else call.launch(m.toTypedArray()) } else if (LivePhone.canRecord()) capture() else sound.launch(Manifest.permission.RECORD_AUDIO) }

    private fun capture() {
        val m = getSystemService(MediaProjectionManager::class.java)
        // Dla samego dźwięku wybór jednej aplikacji nie ma sensu.
        val i = if (Build.VERSION.SDK_INT >= 34 && ask?.feeds?.contains(Feed.SCREEN) == false) m.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay()) else m.createScreenCaptureIntent()
        try { screen.launch(i) } catch (_: ActivityNotFoundException) { no() }
    }

    @Composable
    private fun Sheet(close: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
        val quiet = remember { MutableInteractionSource() }
        BackHandler { close() }
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .45f)).clickable(quiet, null) { close() }, Alignment.BottomCenter) {
            Column(Modifier.widthIn(max = 560.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp, 16.dp, 0.dp, 0.dp)).background(p.bg).clickable(quiet, null) {}.navigationBarsPadding().verticalScroll(rememberScrollState()).padding(20.dp, 24.dp), Arrangement.spacedBy(18.dp), content = content)
        }
    }
    @Composable private fun Note(i: Ic, t: String) = Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { Icon(i, 22.dp, p.mut); T(t, 16.sp, modifier = Modifier.weight(1f)) }
    @Composable private fun Top(i: Ic, phone: Boolean, t: String) = Row(horizontalArrangement = Arrangement.spacedBy(13.dp), verticalAlignment = Alignment.CenterVertically) { Tile(i, phone); H1(t, 23.sp, lines = 4) }

    @Composable
    private fun Question(a: LivePhone.Ask) = Sheet(::no) {
        if (a.call) { CallQuestion(a); return@Sheet }
        val picture = Feed.SCREEN in a.feeds
        Top(Ic.Laptop, false, if (picture) tr("${a.live.name} chce pokazać ekran tego telefonu", "${a.live.name} wants to show this phone's screen") else tr("${a.live.name} chce zagrać dźwięk tego telefonu", "${a.live.name} wants to play this phone's sound"))
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (picture) { Note(Ic.Live, tr("Na laptopie będzie widać wszystko, co robisz, także powiadomienia.", "The laptop will show everything you do, including notifications.")); Note(Ic.Lock, tr("Obraz idzie tylko przez domową sieć i kończy się po zablokowaniu telefonu.", "The picture stays on your home network and stops when you lock the phone.")) }
            else { Note(Ic.Volume, tr("Muzyka, filmy i gry zagrają na laptopie, a telefon w tym czasie zamilknie.", "Music, videos and games will play on the laptop, and the phone will be silent meanwhile.")); Note(Ic.Live, tr("Android zapyta o ekran, bo tylko razem z tą zgodą oddaje dźwięk. Obraz nigdzie nie idzie.", "Android will ask about the screen, because it only shares sound with that permission. The picture isn't sent anywhere.")) }
            if (!LivePhone.canRecord()) Note(Ic.Head, tr("Android poprosi też o nagrywanie dźwięku. Bez tego laptop nie usłyszy telefonu.", "Android will also ask to record audio. Without it the laptop can't hear the phone."))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { Pill(tr("Odrzuć", "Decline"), ::no, tone = Tone.Card, big = true); Pill(tr("Dalej", "Next"), ::next, Modifier.weight(1f), big = true) }
        Mut(if (Build.VERSION.SDK_INT >= 34 && picture) tr("Potem Android zapyta jeszcze raz własnym oknem. Możesz tam wybrać cały ekran albo jedną aplikację.", "Android will then ask again in its own window. There you can choose the whole screen or a single app.") else tr("Potem Android zapyta jeszcze raz własnym oknem.", "Android will then ask again in its own window."), 14.sp)
    }

    @Composable
    private fun CallQuestion(a: LivePhone.Ask) {
        val cam = Feed.CAMERA in a.feeds
        Top(Ic.Laptop, false, a.live.name + if (!cam) tr(" chce użyć mikrofonu tego telefonu", " wants to use this phone's microphone") else if (Feed.MIC in a.feeds) tr(" chce użyć kamery i mikrofonu tego telefonu", " wants to use this phone's camera and microphone") else tr(" chce użyć kamery tego telefonu", " wants to use this phone's camera"))
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Note(if (cam) Ic.Video else Ic.Mic, if (cam) tr("Programy na laptopie, na przykład Meet i Zoom, zobaczą obraz z kamery.", "Apps on the laptop, such as Meet and Zoom, will see the camera picture.") else tr("Programy na laptopie, na przykład Meet i Zoom, usłyszą mikrofon.", "Apps on the laptop, such as Meet and Zoom, will hear the microphone."))
            Note(Ic.Lock, tr("Wszystko idzie tylko przez domową sieć. Działa też po zgaszeniu ekranu, dopóki tego nie zakończysz.", "Everything stays on your home network. It keeps working with the screen off until you end it."))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { Pill(tr("Odrzuć", "Decline"), ::no, tone = Tone.Card, big = true); Pill(tr("Zezwól", "Allow"), ::next, Modifier.weight(1f), big = true) }
        if (missing().isNotEmpty()) Mut(tr("Za pierwszym razem Android zapyta jeszcze raz własnym oknem.", "The first time, Android will ask again in its own window."), 14.sp)
    }

    @Composable
    private fun Help() = Sheet({ finish() }) {
        if (notes) {
            Top(Ic.Bell, true, tr("Pokaż powiadomienia na laptopie", "Show notifications on the laptop"))
            Mut(tr("Android pozwala czytać powiadomienia dopiero po Twojej zgodzie w ustawieniach. Wystarczy raz.", "Android only allows reading notifications after you agree in settings. You do this once."), 16.sp)
            Step(1, tr("Otwórz ustawienia i włącz dostęp dla „SyncPhone”.", "Open settings and turn on access for “SyncPhone”."))
            Step(2, tr("Potwierdź i wróć tutaj.", "Confirm and come back here."))
            Pill(tr("Otwórz ustawienia", "Open settings"), { for (i in NoteService.settings(this@AskActivity)) if (go(i)) break }, Modifier.fillMaxWidth(), Ic.Gear, big = true)
        } else {
            Top(Ic.Mouse, true, tr("Włącz sterowanie z laptopa", "Turn on control from the laptop"))
            Mut(tr("Android wymaga, żeby zrobić to raz, ręcznie, w ustawieniach ułatwień dostępu.", "Android requires you to do this once, by hand, in the accessibility settings."), 16.sp)
            Step(1, tr("Otwórz ustawienia i znajdź „${getString(R.string.sterowanie_nazwa)}”, czasem w grupie „Pobrane aplikacje”.", "Open settings and find “${getString(R.string.sterowanie_nazwa)}”, sometimes under “Downloaded apps”."))
            Step(2, tr("Włącz przełącznik i potwierdź. Potem wróć tutaj.", "Turn on the switch and confirm. Then come back here."))
            Pill(tr("Otwórz ustawienia", "Open settings"), { go(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }, Modifier.fillMaxWidth(), Ic.Gear, big = true)
        }
        if (Build.VERSION.SDK_INT >= 33) Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(p.card).padding(16.dp), Arrangement.spacedBy(10.dp)) {
            T(tr("Przełącznik jest szary?", "Is the switch greyed out?"), 17.sp, true)
            Mut(tr("Android blokuje go w aplikacjach spoza sklepu. Najpierw spróbuj go włączyć, a potem w informacjach o aplikacji stuknij ⋮ i „Zezwól na ustawienia z ograniczeniami”.", "Android blocks it for apps from outside the store. Try to turn it on first, then in the app info tap ⋮ and “Allow restricted settings”."), 15.sp)
            Pill(tr("Informacje o aplikacji", "App info"), { go(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }, tone = Tone.Tint)
        }
    }
    @Composable private fun Step(n: Int, t: String) = Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { T("$n.", 17.sp, true, p.phone); T(t, 16.sp, modifier = Modifier.weight(1f)) }
    private fun go(i: Intent): Boolean = try { startActivity(i); true } catch (_: ActivityNotFoundException) { false }
    companion object { const val NOTES = "pl.syncphone.POMOC_POWIADOMIENIA" }
}
