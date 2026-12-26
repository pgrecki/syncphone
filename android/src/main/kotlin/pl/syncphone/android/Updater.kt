package pl.syncphone.android

import pl.syncphone.core.tr
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import pl.syncphone.core.AppVersion
import pl.syncphone.core.SyncException
import java.io.File

/** Nowa wersja aplikacji, którą telefon bierze z laptopa. */
object Updater {
    const val OPEN = "pl.syncphone.AKTUALIZUJ"
    private const val NOTE = 6
    /** Po zgodzie na instalowanie Android potrafi zamknąć aplikację, więc zapisujemy, że użytkownik na to czeka. */
    private fun memory(c: Context) = c.getSharedPreferences("aktualizacja", Context.MODE_PRIVATE)
    val current = AppVersion(BuildConfig.VERSION_CODE, BuildConfig.VERSION_NAME, BuildConfig.FULL)

    private fun note(c: Context, title: String, text: String, target: Intent = Intent(c, MainActivity::class.java).setAction(OPEN)) =
        c.getSystemService(NotificationManager::class.java).notify(NOTE, Notification.Builder(c, NEWS).setSmallIcon(R.drawable.ic_stat).setContentTitle(title).setContentText(text).setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(c, NOTE, target, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build())

    fun ready(c: Context, from: String, v: AppVersion) { if (!Hub.visible) note(c, tr("Nowa wersja SyncPhone ${v.name}", "New SyncPhone version ${v.name}"), tr("Czeka na $from. Dotknij, żeby zaktualizować.", "It's waiting on $from. Tap to update.")) }

    fun allowed(c: Context): Boolean {
        if (c.packageManager.canRequestPackageInstalls()) return true
        val a = (Hub.ui?.host as? PhoneHost)?.activity?.get()
        if (!Hub.visible || a == null) { note(c, tr("SyncPhone czeka na Twoją zgodę", "SyncPhone needs your permission"), tr("Dotknij, żeby pozwolić na aktualizacje z laptopa.", "Tap to allow updates from the laptop.")); return false }
        memory(c).edit().putLong("czeka", System.currentTimeMillis()).commit()
        LivePhone.main.post {
            try { a.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${c.packageName}"))); android.widget.Toast.makeText(a, tr("Włącz zezwolenie dla SyncPhone i wróć", "Turn on the permission for SyncPhone and come back"), android.widget.Toast.LENGTH_LONG).show() }
            catch (_: android.content.ActivityNotFoundException) { Hub.ui?.message = tr("Ten telefon nie pozwala aplikacjom instalować aktualizacji.", "This phone doesn't let apps install updates.") }
        }
        return false
    }

    /** Po powrocie z ustawień: czy dokończyć aktualizację. */
    fun resumed(c: Context): Boolean {
        val t = memory(c).getLong("czeka", 0); if (t == 0L) return false
        memory(c).edit().remove("czeka").apply()
        return System.currentTimeMillis() - t < 10 * 60_000 && c.packageManager.canRequestPackageInstalls()
    }

    fun install(c: Context, apk: File, v: AppVersion) {
        // Podpis sprawdza Android. My pilnujemy, żeby laptop podał właśnie tę aplikację i nowszą.
        val info = c.packageManager.getPackageArchiveInfo(apk.path, 0)
        if (info?.packageName != c.packageName || info.longVersionCode != v.code.toLong() || v.code <= current.code) { apk.delete(); throw SyncException(tr("To nie jest nowsza wersja SyncPhone.", "This isn't a newer version of SyncPhone.")) }
        val pi = c.packageManager.packageInstaller
        for (s in pi.mySessions) try { pi.abandonSession(s.sessionId) } catch (_: SecurityException) {}
        val p = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(c.packageName); setSize(apk.length())
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        try {
            val id = pi.createSession(p)
            pi.openSession(id).use { s ->
                s.openWrite("syncphone", 0, apk.length()).use { o -> apk.inputStream().use { it.copyTo(o, 1 shl 16) }; s.fsync(o) }
                // Android dopisuje do tej odpowiedzi swój wynik, dlatego nie może być niezmienna; trafia tylko do naszej klasy.
                val back = PendingIntent.getBroadcast(c, id, Intent(c, UpdateReceiver::class.java), PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                s.commit(back.intentSender)
            }
        } catch (_: java.io.IOException) { throw SyncException(tr("W telefonie brakuje miejsca na nową wersję.", "The phone doesn't have enough space for the new version.")) } finally { apk.delete() }
    }

    fun done(c: Context) = note(c, tr("SyncPhone zaktualizowany", "SyncPhone updated"), tr("Działa już wersja ${current.name}.", "Version ${current.name} is now running."), Intent(c, MainActivity::class.java))

    fun result(c: Context, i: Intent) {
        val r = i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (r != PackageInstaller.STATUS_PENDING_USER_ACTION) Hub.node?.updateOver()
        when (r) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION") val ask = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                val a = (Hub.ui?.host as? PhoneHost)?.activity?.get()
                if (Hub.visible && a != null) a.startActivity(ask) else note(c, tr("Dokończ aktualizację SyncPhone", "Finish updating SyncPhone"), tr("Dotknij, żeby ją zainstalować.", "Tap to install it."), ask)
            }
            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> {}
            else -> {
                val why = when (r) {
                    PackageInstaller.STATUS_FAILURE_BLOCKED -> if (BuildConfig.FULL) tr("Google Play Protect ją zatrzymał. Pełną wersję zainstaluj kablem.", "Google Play Protect blocked it. Install the full edition over a cable.") else tr("Google Play Protect ją zatrzymał.", "Google Play Protect blocked it.")
                    PackageInstaller.STATUS_FAILURE_STORAGE -> tr("W telefonie brakuje miejsca.", "The phone is out of space.")
                    PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INVALID -> tr("Plik ma inny podpis niż ta aplikacja.", "The file is signed differently from this app.")
                    else -> tr("Android jej nie przyjął.", "Android didn't accept it.")
                }
                if (Hub.visible) Hub.ui?.message = tr("Aktualizacja się nie udała. $why", "The update failed. $why") else note(c, tr("Aktualizacja SyncPhone się nie udała", "SyncPhone update failed"), why)
            }
        }
    }
}

class UpdateReceiver : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) = Updater.result(c, i) }
