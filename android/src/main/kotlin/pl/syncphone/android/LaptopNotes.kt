package pl.syncphone.android

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import pl.syncphone.core.*
import kotlin.concurrent.thread

/** Powiadomienia z laptopa, razem z ich przyciskami. */
object LaptopNotes {
    const val OPEN = "pl.syncphone.OTWORZ_NA_LAPTOPIE"
    private const val ID = 2
    private const val KEY = "syncphone.klucz"
    /** Android pokazuje najwyżej trzy przyciski. */
    private const val ROOM = 3
    /** MainActivity może uruchomić każda aplikacja, więc otwieranie na laptopie wymaga hasła znanego tylko nam. */
    private fun pass(c: Context): String { val memo = c.getSharedPreferences("powiadomienia", Context.MODE_PRIVATE)
        return memo.getString("haslo", null) ?: java.util.UUID.randomUUID().toString().also { memo.edit().putString("haslo", it).apply() } }

    class Press(val peer: String, val key: String, val act: Int, val label: String, val tag: String)

    /** To samo powiadomienie z tego samego programu zastępuje poprzednie, zamiast się mnożyć. */
    fun show(c: Context, peer: Peer, n: DeskNote) {
        val tag = "komputer|${n.app}|${n.title}"
        val b = Notification.Builder(c, MIRROR).setSmallIcon(R.drawable.ic_stat).setContentTitle(n.title.ifBlank { n.app }).setContentText(n.text)
            .setStyle(Notification.BigTextStyle().bigText(n.text)).setSubText(if (n.title.isBlank()) peer.name else "${n.app}, ${peer.name}").setAutoCancel(true).setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentIntent(PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
        val key = n.key
        if (key != null) {
            b.addExtras(Bundle().apply { putString(KEY, "${peer.id}|$key") })
            val acts = n.acts.withIndex().filter { it.value.isNotBlank() }.take(ROOM)
            for ((i, label) in acts) b.addAction(button(label, PendingIntent.getBroadcast(c, 0, fill(Intent(c, PressReceiver::class.java), Press(peer.id, key, i, label, tag)), FLAGS)))
            if (n.open && acts.size < ROOM) b.addAction(button(tr("Otwórz i pokaż ekran", "Open and show screen"), PendingIntent.getActivity(c, 0, fill(Intent(c, MainActivity::class.java).setAction(OPEN), Press(peer.id, key, Node.OPEN, "", tag)).putExtra("haslo", pass(c)), FLAGS)))
        }
        manager(c).notify(tag, ID, b.build())
    }
    /** Przycisk może coś na laptopie usunąć albo wysłać, więc zablokowany telefon najpierw prosi o odblokowanie. */
    private fun button(label: String, p: PendingIntent) = Notification.Action.Builder(null, label, p).apply { if (Build.VERSION.SDK_INT >= 31) setAuthenticationRequired(true) }.build()

    /** Zamknięte na laptopie znika też tutaj, chyba że w tym miejscu jest już nowsze. */
    fun gone(c: Context, peer: String, key: String) { for (s in manager(c).activeNotifications) if (s.id == ID && s.notification.extras.getString(KEY) == "$peer|$key") manager(c).cancel(s.tag, ID) }

    private const val FLAGS = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    /** Adres odróżnia od siebie przyciski, bo sam Android nie patrzy na dołączone dane. */
    private fun fill(i: Intent, p: Press) = i.setData(Uri.Builder().scheme("syncphone").authority("laptop").appendPath(p.peer).appendPath(p.key).appendPath("${p.act}").build())
        .putExtra("laptop", p.peer).putExtra("klucz", p.key).putExtra("numer", p.act).putExtra("napis", p.label).putExtra("znacznik", p.tag)
    fun read(i: Intent): Press? { return Press(i.getStringExtra("laptop") ?: return null, i.getStringExtra("klucz") ?: return null, i.getIntExtra("numer", Node.OPEN), i.getStringExtra("napis") ?: "", i.getStringExtra("znacznik") ?: "") }
    fun trusted(c: Context, i: Intent) = i.getStringExtra("haslo") == pass(c)

    /** Naciska na laptopie; poza głównym wątkiem. Zwraca opis kłopotu albo null. */
    fun press(c: Context, p: Press): String? = try {
        Hub.ensure().node.pressNote(p.peer, p.key, p.act, p.label); manager(c).cancel(p.tag, ID); null
    } catch (e: Gone) { manager(c).cancel(p.tag, ID); e.message } catch (e: SyncException) { e.message }

    private fun manager(c: Context) = c.getSystemService(NotificationManager::class.java)
}

class PressReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val p = LaptopNotes.read(i) ?: return; if (!hasFiles()) return
        val app = c.applicationContext; val wait = goAsync()
        thread(name = "syncphone-przycisk") {
            try { LaptopNotes.press(app, p)?.let { LivePhone.main.post { Toast.makeText(app, it, Toast.LENGTH_LONG).show() } } } finally { wait.finish() }
        }
    }
}
