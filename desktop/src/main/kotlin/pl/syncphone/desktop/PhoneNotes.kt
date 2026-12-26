package pl.syncphone.desktop

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.*
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import pl.syncphone.core.*
import pl.syncphone.ui.*

/** Powiadomienia z telefonu na pulpicie. */
class PhoneNotes(private val desktop: () -> Desktop, private val open: (Shown) -> Unit) {
    class Shown(val peer: Peer, val note: PhoneNote, val id: Long)
    private val all = LinkedHashMap<String, Shown>()
    /** Pulpit może zgłosić zamknięcie, zanim powie, który przycisk naciśnięto. */
    private val closed = object : LinkedHashMap<Long, Shown>() { override fun removeEldestEntry(e: Map.Entry<Long, Shown>) = size > 20 }
    private fun name(p: Peer, key: String) = p.id + "|" + key

    @Synchronized fun show(p: Peer, n: PhoneNote) {
        val k = name(p, n.key); val old = all[k]
        // Skąd przyszło, stoi w tytule, bo GNOME skleja całą treść w jeden wiersz.
        val head = if (n.title.isBlank() || n.title == n.app) n.app else "${n.title}, ${n.app}"
        val buttons = if (n.reply) listOf("default" to tr("Odpowiedz", "Reply"), "odpowiedz" to tr("Odpowiedz", "Reply"), "zamknij" to tr("Zamknij", "Close")) else listOf("default" to tr("Zamknij", "Close"), "zamknij" to tr("Zamknij", "Close"))
        val id = desktop().noteShow(old?.id ?: 0, head, n.text.ifBlank { tr("Z telefonu ${p.name}", "From ${p.name}") }, buttons) ?: return
        all.remove(k); all[k] = Shown(p, n, id)
        while (all.size > 100) all.remove(all.keys.first())
    }
    @Synchronized fun gone(p: Peer, key: String) { all.remove(name(p, key))?.let { desktop().noteClose(it.id) } }
    @Synchronized private fun find(id: Long) = all.values.find { it.id == id } ?: closed[id]

    /** [other] dostaje przyciski z pozostałych naszych powiadomień. */
    fun watch(other: (Long) -> Unit) = desktop().watchNotes({ id, action -> if (action == "zobacz" || action == "default" && find(id) == null) other(id) else find(id)?.let { s -> if (s.note.reply && action != "zamknij") open(s); desktop().noteClose(id) } },
        { id -> synchronized(this) { all.values.find { it.id == id }?.let { closed[id] = it; all.remove(name(it.peer, it.note.key)) } } })
}

internal fun noteIcon(k: NoteKind?) = when (k) { NoteKind.MAIL -> Ic.Mail; NoteKind.CALL -> Ic.Call; NoteKind.MESSAGE -> Ic.Msg; null -> Ic.Bell }

/** Małe okno z odpowiedzią na wiadomość z telefonu. */
@Composable
fun ReplyBox(node: Node, s: PhoneNotes.Shown, close: () -> Unit) {
    var text by remember(s) { mutableStateOf("") }
    var busy by remember(s) { mutableStateOf(false) }
    var trouble by remember(s) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope(); val focus = remember { FocusRequester() }
    fun send() {
        if (text.isBlank() || busy) return
        busy = true; trouble = null
        scope.launch { try { withContext(Dispatchers.IO) { node.answerNote(s.peer.id, s.note.key, text.trim()) }; close() } catch (e: SyncException) { trouble = e.message; busy = false } }
    }
    LaunchedEffect(s) { focus.requestFocus() }
    Column(Modifier.fillMaxSize().padding(20.dp).onPreviewKeyEvent { e ->
        if (e.type != KeyEventType.KeyDown) false
        else if (e.key == Key.Escape) { close(); true }
        else if ((e.key == Key.Enter || e.key == Key.NumPadEnter) && !e.isShiftPressed) { send(); true }
        else false
    }, Arrangement.spacedBy(14.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(13.dp), verticalAlignment = Alignment.CenterVertically) {
            Tile(noteIcon(s.note.kind), true)
            Column(Modifier.weight(1f)) { T(s.note.title.ifBlank { s.note.app }, bold = true, lines = 1); Mut(tr("${s.note.app}, z telefonu ${s.peer.name}", "${s.note.app}, from ${s.peer.name}"), 14.sp, lines = 1) }
        }
        T(s.note.text, lines = 4)
        Mut(tr("Twoja odpowiedź", "Your reply"), 14.sp)
        BasicTextField(text, { text = it }, Modifier.fillMaxWidth().weight(1f).clip(R.m).border(2.dp, p.computer, R.m).padding(14.dp, 12.dp).focusRequester(focus).semantics { contentDescription = tr("Twoja odpowiedź", "Your reply") },
            enabled = !busy, cursorBrush = SolidColor(p.computer), textStyle = LocalTextStyle.current.copy(color = p.ink))
        trouble?.let { T(it, 14.sp, color = p.phoneInk) }
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp, Alignment.End)) { Pill(tr("Anuluj", "Cancel"), close, tone = Tone.Card); Pill(if (busy) tr("Wysyłam…", "Sending…") else tr("Wyślij", "Send"), ::send, icon = Ic.Send, enabled = text.isNotBlank() && !busy) }
    }
}
