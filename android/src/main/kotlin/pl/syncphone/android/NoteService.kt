package pl.syncphone.android

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Process
import android.provider.Settings
import android.provider.Telephony
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.telecom.TelecomManager
import pl.syncphone.core.*
import java.util.concurrent.ConcurrentHashMap

/** Podaje powiadomienia telefonu na laptop i wysyła odpowiedzi, które tam napisano. */
class NoteService : NotificationListenerService() {
    /** Ostatnia treść każdego powiadomienia, żeby odświeżenie tego samego nie wyskakiwało drugi raz. */
    private val shown = ConcurrentHashMap<String, String>()
    private val sent = ConcurrentHashMap.newKeySet<String>()

    override fun onListenerConnected() {
        me = this
        // To, co już wisi w telefonie, nie jest nowe.
        try { activeNotifications?.forEach { s -> read(s)?.let { shown[s.key] = it.title + "\n" + it.text } } } catch (_: SecurityException) {}
        if (Hub.node == null && hasFiles() && Hub.ensure().node.config.let { it.notes && it.background }) SyncService.start(this) else if (Hub.node?.config?.background == false) Hub.rest()
    }
    override fun onListenerDisconnected() { me = null; shown.clear(); sent.clear() }

    override fun onNotificationPosted(s: StatusBarNotification, map: RankingMap) {
        val node = Hub.node ?: return
        if (!node.config.notes) return
        val r = Ranking(); if (map.getRanking(s.key, r) && (r.importance < android.app.NotificationManager.IMPORTANCE_LOW || r.isSuspended)) return
        val n = read(s) ?: return
        if (shown.put(s.key, n.title + "\n" + n.text) == n.title + "\n" + n.text) return
        val c = node.config
        if (n.kind != null) { val a = c.noteApps[s.packageName] ?: NoteApp(n.app, n.kind!!).also { node.setNoteApp(s.packageName, it) }; if (!a.on) return }
        else if (!c.noteOthers || r.importance < android.app.NotificationManager.IMPORTANCE_DEFAULT) return
        val secret = c.hideCodes && Notes.hasCode(n.title, n.text)
        sent += s.key
        node.sendNote(if (secret) n.copy(title = if (n.title.any { it.isDigit() }) n.app else n.title, text = Notes.HIDDEN, reply = false) else n)
    }

    override fun onNotificationRemoved(s: StatusBarNotification) { shown.remove(s.key); if (sent.remove(s.key)) Hub.node?.noteGone(s.key) }

    private fun read(s: StatusBarNotification): PhoneNote? {
        val n = s.notification; val x = n.extras
        if (s.packageName == packageName || s.user != Process.myUserHandle() || n.visibility == Notification.VISIBILITY_SECRET) return null
        if (n.flags and (Notification.FLAG_GROUP_SUMMARY or Notification.FLAG_LOCAL_ONLY) != 0) return null
        val call = n.category == Notification.CATEGORY_CALL
        // O tym samym mówi już karta z reguły „Ktoś dzwoni”.
        if (call && Hub.node?.automat?.rules?.call == true) return null
        // Rozmowa, która już trwa, i połączenia wychodzące nikogo nie interesują.
        if (call) { val type = x.getInt("android.callType", 0); if (type > 1 || type == 0 && n.fullScreenIntent == null) return null }
        else if (n.flags and (Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE) != 0 || x.containsKey(Notification.EXTRA_MEDIA_SESSION) ||
            n.category in setOf(Notification.CATEGORY_TRANSPORT, Notification.CATEGORY_PROGRESS, Notification.CATEGORY_SERVICE)) return null
        var title = (x.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE) ?: x.getCharSequence(Notification.EXTRA_TITLE) ?: "").toString().trim()
        var text = (x.getCharSequence(Notification.EXTRA_BIG_TEXT)?.takeIf { it.isNotBlank() } ?: x.getCharSequence(Notification.EXTRA_TEXT) ?: "").toString().trim()
        @Suppress("DEPRECATION") val messages = Notification.MessagingStyle.Message.getMessagesFromBundleArray(x.getParcelableArray(Notification.EXTRA_MESSAGES))
        messages.maxByOrNull { it.timestamp }?.let { m ->
            // Bez nadawcy to moja własna odpowiedź.
            val who = m.senderPerson?.name?.toString() ?: return null
            text = (m.text ?: "").toString().trim(); if (x.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION)) text = "$who: $text" else if (title.isEmpty()) title = who
        }
        if (title.isEmpty() && text.isEmpty()) return null
        val reply = !call && action(n) != null
        val kind = when { call || n.category == Notification.CATEGORY_MISSED_CALL -> NoteKind.CALL; n.category == Notification.CATEGORY_EMAIL -> NoteKind.MAIL; reply || n.category == Notification.CATEGORY_MESSAGE -> NoteKind.MESSAGE; else -> null }
        return PhoneNote(s.key, label(s), title, text, reply && kind != NoteKind.MAIL, kind)
    }

    @Suppress("DEPRECATION") private fun label(s: StatusBarNotification): String =
        ((try { packageManager.getApplicationInfo(s.packageName, 0) } catch (_: PackageManager.NameNotFoundException) { null }) ?: s.notification.extras.getParcelable<ApplicationInfo>("android.appInfo"))
            ?.let { try { it.loadLabel(packageManager).toString() } catch (_: Exception) { null } }?.takeIf { it != s.packageName } ?: s.packageName.substringAfterLast('.').replaceFirstChar { it.uppercase() }

    private fun action(n: Notification): Pair<PendingIntent, Array<RemoteInput>>? =
        n.actions?.firstNotNullOfOrNull { a -> a.remoteInputs?.takeIf { r -> r.any { it.allowFreeFormInput } }?.let { a.actionIntent to it } }

    private fun answer(key: String, text: String): Boolean {
        val n = try { activeNotifications?.find { it.key == key }?.notification } catch (_: SecurityException) { null } ?: return false
        val (go, fields) = action(n) ?: return false
        val i = Intent(); RemoteInput.addResultsToIntent(fields, i, Bundle().apply { fields.filter { it.allowFreeFormInput }.forEach { putCharSequence(it.resultKey, text) } }); RemoteInput.setResultsSource(i, RemoteInput.SOURCE_FREE_FORM_INPUT)
        return try { go.send(this, 0, i); true } catch (_: PendingIntent.CanceledException) { false }
    }

    companion object {
        @Volatile private var me: NoteService? = null
        fun reply(key: String, text: String) = me?.answer(key, text) ?: false
        fun name(c: Context) = ComponentName(c, NoteService::class.java)
        fun allowed(c: Context) = c.getSystemService(android.app.NotificationManager::class.java).isNotificationListenerAccessGranted(name(c))

        private val MESSAGES = listOf("com.whatsapp", "com.whatsapp.w4b", "org.telegram.messenger", "org.thoughtcrime.securesms", "com.facebook.orca", "com.instagram.android", "com.discord", "com.viber.voip", "com.microsoft.teams", "com.Slack", "com.google.android.apps.dynamite")
        private val MAILS = listOf("com.google.android.gm", "com.microsoft.office.outlook")
        /** Lista od razu pokazuje znane aplikacje, zanim przyjdzie pierwsze powiadomienie. */
        fun prepare(c: Context, node: Node) {
            val pm = c.packageManager; val have = node.config.noteApps
            fun add(id: String?, k: NoteKind) { if (id == null || id in have) return; val a = try { pm.getApplicationInfo(id, 0) } catch (_: PackageManager.NameNotFoundException) { return }; if (a.enabled) node.setNoteApp(id, NoteApp(a.loadLabel(pm).toString(), k)) }
            add(Telephony.Sms.getDefaultSmsPackage(c), NoteKind.MESSAGE); MESSAGES.forEach { add(it, NoteKind.MESSAGE) }; MAILS.forEach { add(it, NoteKind.MAIL) }
            add(c.getSystemService(TelecomManager::class.java)?.defaultDialerPackage, NoteKind.CALL)
        }
        fun settings(c: Context): List<Intent> = listOf(
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, name(c).flattenToString()), Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
    }
}
