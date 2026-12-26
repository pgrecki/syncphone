package pl.syncphone.android

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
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
import androidx.core.content.IntentCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import pl.syncphone.core.*
import pl.syncphone.ui.*
import pl.syncphone.ui.R as Round

/** Karta z systemowego „Udostępnij”: wysyła pliki, adres albo tekst na komputer bez otwierania całej aplikacji. */
class ShareActivity : ComponentActivity() {
    private sealed interface Step {
        data object Ask : Step
        class Busy(val to: Peer, val searching: Boolean) : Step
        class Done(val text: String) : Step
        class Failed(val text: String, val again: (() -> Unit)?) : Step
    }
    private var step by mutableStateOf<Step>(Step.Ask)
    private var items by mutableStateOf<List<Source>>(emptyList())
    private var text: String? = null
    private var job: Job? = null

    override fun onCreate(b: Bundle?) {
        super.onCreate(b); enableEdgeToEdge()
        text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.trim()?.ifEmpty { null }
        // Kod łączenia i pierwsze uruchomienie obsługuje główny ekran.
        if (!hasFiles() || text?.let { Invite.parse(it) } != null) { startActivity(Intent(intent).setClass(this, MainActivity::class.java).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); finish(); return }
        val ui = Hub.ensure()
        if (ui.node.config.background) SyncService.start(this)
        val uris = (if (intent.action == Intent.ACTION_SEND_MULTIPLE) IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java) else listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))) ?: emptyList()
        // Tylko pliki, które inna aplikacja naprawdę nam udostępniła: własny dostęp do całej pamięci nie może posłużyć obcym.
        items = uris.filter { it.scheme == "content" && it.authority != "$packageName.pliki" && it.authority?.contains('@') != true }.mapNotNull { try { uriSource(this, it) } catch (_: Exception) { null } }
        if (items.isNotEmpty()) text = null
        val peers = ui.node.config.peers
        val direct = intent.getStringExtra(Intent.EXTRA_SHORTCUT_ID)?.let { id -> peers.find { it.id == id && it.mine } }
        if (items.isEmpty() && text == null) step = Step.Failed("Tej rzeczy nie da się wysłać.", null)
        else (direct ?: peers.singleOrNull()?.takeIf { it.mine })?.let { if (items.isNotEmpty() || !Node.isLink(text!!)) send(ui, it, false) }
        setContent { SyncTheme(isSystemInDarkTheme(), figtree, Color.Transparent) { Card(ui) } }
    }

    override fun onStart() { super.onStart(); Hub.onScreen(true) }
    override fun onStop() {
        super.onStop(); Hub.onScreen(false)
        if (isFinishing) Hub.rest()
    }

    private fun send(ui: Ui, to: Peer, link: Boolean) {
        step = Step.Busy(to, true)
        job = ui.scope.launch(Dispatchers.IO) {
            val again = { send(ui, to, link) }
            val found = withTimeoutOrNull(15_000) { ui.node.recheck(); ui.node.flow.first { to.id in it.online } }
            if (found == null) { step = Step.Failed("${to.name} jest poza zasięgiem. Sprawdź, czy jest włączony i w tej samej sieci.", again); return@launch }
            step = Step.Busy(to, false)
            step = try {
                val t = text
                if (t == null) { ui.deliver(to.id, items); Step.Done("Wysłano na ${to.name}") }
                else if (link) { ui.node.sendLink(to.id, t); Step.Done("Otwarto na ${to.name}") }
                else { ui.node.sendClipboard(to.id, t); Step.Done("Tekst jest w schowku na ${to.name}") }
            } catch (e: SyncException) { Step.Failed(e.message ?: "Nie udało się wysłać.", again) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { Step.Failed("Nie udało się wysłać.", again) }
            if (step is Step.Done) { delay(1400); withContext(Dispatchers.Main) { finish() } }
        }
    }

    @Composable
    private fun Card(ui: Ui) {
        val s by ui.node.flow.collectAsState()
        val quiet = remember { MutableInteractionSource() }
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .45f)).clickable(quiet, null) { if (step !is Step.Busy) finish() }, Alignment.BottomCenter) {
            Column(Modifier.widthIn(max = 560.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp, 16.dp, 0.dp, 0.dp)).background(p.bg).clickable(quiet, null) {}.navigationBarsPadding().verticalScroll(rememberScrollState()).padding(20.dp), Arrangement.spacedBy(14.dp)) {
                val what = text ?: items.firstOrNull()?.name?.let { if (items.size > 1) "$it i ${files(items.size - 1)} więcej" else it } ?: ""
                // Strona i jeden laptop: nie ma o co więcej pytać.
                val one = s.config.peers.filter { it.mine }.singleOrNull()?.takeIf { it.kind == Kind.COMPUTER && text?.let { t -> Node.isLink(t) } == true }
                when (val x = step) {
                    Step.Ask -> if (one != null) {
                        Row(horizontalArrangement = Arrangement.spacedBy(13.dp), verticalAlignment = Alignment.CenterVertically) { Tile(Ic.Laptop, false, one.id in s.online); Column(Modifier.weight(1f)) { H1("Dokończ na laptopie", 20.sp); Mut(intent.getStringExtra(Intent.EXTRA_SUBJECT)?.trim()?.ifEmpty { null } ?: what, 14.sp, lines = 2) } }
                        Pill("Otwórz na ${one.name}", { send(ui, one, true) }, Modifier.fillMaxWidth(), Ic.Globe, big = true)
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { Pill("Do schowka", { send(ui, one, false) }, Modifier.weight(1f), tone = Tone.Card, big = true); Pill("Anuluj", { finish() }, Modifier.weight(1f), tone = Tone.Card, big = true) }
                    } else {
                        Head("Wyślij na komputer", what)
                        if (s.config.peers.isEmpty()) { Mut("Najpierw połącz komputer w aplikacji SyncPhone."); Pill("Otwórz SyncPhone", { startActivity(Intent(this@ShareActivity, MainActivity::class.java)); finish() }, Modifier.fillMaxWidth()) }
                        val link = text?.let { Node.isLink(it) } == true
                        for (o in s.config.peers.filter { it.mine || text == null }.sortedByDescending { it.id in s.online }) {
                            val on = o.id in s.online
                            Row(Modifier.fillMaxWidth().clip(Round.l).background(p.card).then(if (link) Modifier else Modifier.clickable { send(ui, o, false) }).padding(12.dp), Arrangement.spacedBy(13.dp), Alignment.CenterVertically) {
                                if (o.mine) Tile(if (o.kind == Kind.PHONE) Ic.Phone else Ic.Laptop, o.kind == Kind.PHONE, on) else Avatar(o.name, true)
                                Column(Modifier.weight(1f)) { T(o.name, 17.sp, true, lines = 1); Mut(if (on) "W domowej sieci" else "Poza zasięgiem", 14.sp) }
                                if (!link) Icon(Ic.Send, 22.dp, p.mut)
                            }
                            if (link) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Pill("Otwórz stronę", { send(ui, o, true) }, Modifier.weight(1f), Ic.Globe); Pill("Do schowka", { send(ui, o, false) }, Modifier.weight(1f), Ic.Clip, Tone.Tint) }
                        }
                    }
                    is Step.Busy -> {
                        Head(if (x.searching) "Łączę z ${x.to.name}…" else "Wysyłam na ${x.to.name}", what)
                        val pr = s.sending
                        Bar(if (x.searching) 0f else pr?.fraction ?: 0f)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Mut(if (pr != null && !x.searching) "${pr.filesDone} z ${files(pr.filesTotal)}" + (pr.secondsLeft?.let { ". ${left(it)}" } ?: "") else "", 14.sp, Modifier.weight(1f))
                            Pill("Przerwij", { if (!x.searching) ui.node.cancelSending(); job?.cancel(); finish() }, tone = Tone.Card)
                        }
                    }
                    is Step.Done -> Row(horizontalArrangement = Arrangement.spacedBy(13.dp), verticalAlignment = Alignment.CenterVertically) { Tile(Ic.Check, false); Column { T(x.text, 18.sp, true); if (items.isNotEmpty()) Mut("${files(items.size)}, folder Pobrane / SyncPhone", 14.sp) } }
                    is Step.Failed -> { Head("Nie wysłano", x.text); Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Pill("Zamknij", { finish() }, Modifier.weight(1f), tone = Tone.Card); x.again?.let { Pill("Spróbuj ponownie", it, Modifier.weight(1f)) } } }
                }
            }
        }
    }

    @Composable private fun Head(title: String, about: String) = Column(verticalArrangement = Arrangement.spacedBy(3.dp)) { H1(title, 23.sp); if (about.isNotEmpty()) Mut(about, 15.sp, lines = 3) }
}
