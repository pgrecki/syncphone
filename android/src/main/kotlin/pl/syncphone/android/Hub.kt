package pl.syncphone.android

import android.app.*
import android.content.*
import android.database.ContentObserver
import android.graphics.Bitmap
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.ImageDecoder
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.media.MediaScannerConnection
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.*
import android.provider.MediaStore
import android.provider.Settings
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import pl.syncphone.core.*
import pl.syncphone.ui.Ui
import pl.syncphone.ui.shrink
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

const val WORK = "praca"
const val NEWS = "nowe"
const val MIRROR = "komputer"
const val RING = "dzwonek"

class SyncApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Lang.load(File(filesDir, "syncphone"))
        Hub.app = this; LivePhone.prepare(this)
        channels()
        MainScope().launch { Lang.choice.drop(1).collect { channels() } }
    }
    override fun onConfigurationChanged(c: android.content.res.Configuration) { super.onConfigurationChanged(c); channels() }

    /** Ponowne utworzenie zmienia tylko nazwy, ustawienia użytkownika zostają. */
    private fun channels() {
        getSystemService(NotificationManager::class.java).createNotificationChannels(listOf(
            NotificationChannel(WORK, tr("Praca w tle", "Background work"), NotificationManager.IMPORTANCE_MIN).apply { setShowBadge(false) },
            NotificationChannel(NEWS, tr("Nowe pliki i prośby", "New files and requests"), NotificationManager.IMPORTANCE_DEFAULT),
            NotificationChannel(MIRROR, tr("Powiadomienia z komputera", "Notifications from the computer"), NotificationManager.IMPORTANCE_DEFAULT),
            NotificationChannel(RING, tr("Szukanie telefonu", "Find my phone"), NotificationManager.IMPORTANCE_HIGH).apply { setSound(null, null) },
            NotificationChannel(LivePhone.ASKS, tr("Pytania o ekran i dźwięk", "Screen and sound requests"), NotificationManager.IMPORTANCE_HIGH)))
    }
}

fun hasFiles() = Environment.isExternalStorageManager()

fun decodeImage(src: ImageDecoder.Source, px: Int, long: Int = Int.MAX_VALUE): Bitmap = ImageDecoder.decodeBitmap(src) { d, info, _ ->
    val k = shrink(info.size.width, info.size.height, px, long)
    d.setTargetSize(maxOf(1, (info.size.width * k).toInt()), maxOf(1, (info.size.height * k).toInt()))
    d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
}

/** Jeden węzeł na proces, wspólny dla ekranu i usługi w tle. */
object Hub {
    lateinit var app: Application
    /** Stan Compose, więc ekran sam przełącza się na nowy węzeł. */
    var ui by mutableStateOf<Ui?>(null); private set
    val node get() = ui?.node
    private val news = AtomicInteger(100)
    private val ids = HashMap<String, Int>()
    @Volatile private var screen = false
    val visible get() = screen

    @Synchronized
    fun ensure(): Ui = ui ?: run {
        val n = Node(File(app.filesDir, "syncphone"), PhoneEnv(app))
        n.start(); Ui(n, PhoneHost(app)).also { u ->
            ui = u; pace(); Automation.start(app, n)
            u.scope.launch(Dispatchers.IO) { if (BuildConfig.FULL) try { NoteService.prepare(app, n) } catch (_: Exception) {} }
            u.scope.launch { n.flow.map { s -> s.config.peers.filter { it.mine }.map { it.id to it.name } }.distinctUntilChanged().collect(::shortcuts) }
        }
    }

    @Synchronized
    fun stop() { Automation.stop(); ui?.let { it.scope.cancel(); it.node.close() }; ui = null }

    /** Bez pracy w tle zamykamy się, gdy nikt już nie patrzy i nic nie trwa. */
    fun rest() { if (!screen && !LivePhone.busy && node?.let { !it.config.background && !it.isWorking() } == true) stop() }

    /** Na ekranie odświeżamy często, w tle oszczędzamy baterię i polegamy na sygnałach od systemu. */
    fun onScreen(v: Boolean) {
        screen = v; pace(); if (v) node?.recheck()
        for ((r, ms) in listOf(blind to 15_000L, tired to 5 * 60_000L)) { LivePhone.main.removeCallbacks(r); if (!v) LivePhone.main.postDelayed(r, ms) }
        if (v) resume()
    }
    /** Pilot zostawiony w tle po chwili się rozłącza i wraca razem z ekranem. Obraz laptopa, na który nikt nie patrzy, znika szybciej. */
    private var left: Pair<String, Feed>? = null
    private val tired = Runnable { leave(Feed.CONTROL) }
    private val blind: Runnable = object : Runnable { override fun run() {
        // Dopóki laptop czeka na zgodę, użytkownik może być właśnie przy nim.
        if (node?.flow?.value?.live?.values?.any { it.of(Feed.DESKTOP).phase == Phase.ASKING } == true) LivePhone.main.postDelayed(this, 15_000L) else leave(Feed.DESKTOP)
    } }
    private fun leave(f: Feed) { val n = node ?: return; n.flow.value.live.entries.find { it.value.of(f).phase != Phase.OFF }?.let { left = it.key to f; n.live.want(it.key, f, false) } }
    private fun resume() { val (l, f) = left ?: return; left = null; ui?.let { if (it.stack.last() == if (f == Feed.DESKTOP) pl.syncphone.ui.Screen.Desktop else pl.syncphone.ui.Screen.Control) it.live(l, f, true) } }
    private fun pace() { node?.run { tickMs = if (screen) 10_000 else 60_000; pollMs = if (screen) 5_000 else 600_000 } }

    /** Nazwy komputerów wprost w systemowym „Udostępnij”. */
    private fun shortcuts(l: List<Pair<String, String>>) = try {
        app.getSystemService(ShortcutManager::class.java).dynamicShortcuts = l.take(4).map { (id, name) ->
            ShortcutInfo.Builder(app, id).setShortLabel(name).setLongLived(true).setCategories(setOf("pl.syncphone.CEL")).setIcon(Icon.createWithResource(app, R.mipmap.ic_launcher))
                .setIntent(Intent(app, MainActivity::class.java).setAction("pl.syncphone.WYSLIJ").putExtra("dokad", id)).build() }.toMutableList()
        Unit
    } catch (_: Exception) {}

    /** To samo powiadomienie z tego samego programu zastępuje poprzednie, zamiast się mnożyć. */
    fun mirrored(from: String, program: String, title: String, text: String) {
        val head = title.ifBlank { program }
        app.getSystemService(NotificationManager::class.java).notify("komputer|$program|$title", 2, Notification.Builder(app, MIRROR).setSmallIcon(R.drawable.ic_stat).setContentTitle(head).setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text)).setSubText(if (title.isBlank()) from else "$program, $from").setAutoCancel(true).setVisibility(Notification.VISIBILITY_PRIVATE)
            .setContentIntent(PendingIntent.getActivity(app, 0, Intent(app, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)).build())
    }

    fun link(from: String, url: String) = app.getSystemService(NotificationManager::class.java).notify(3, Notification.Builder(app, NEWS).setSmallIcon(R.drawable.ic_stat).setContentTitle(tr("Strona z $from", "Page from $from")).setContentText(url).setAutoCancel(true)
        .setContentIntent(PendingIntent.getActivity(app, 3, Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build())

    fun notify(title: String, text: String) {
        val nm = app.getSystemService(NotificationManager::class.java)
        val open = PendingIntent.getActivity(app, 0, Intent(app, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val id = synchronized(ids) { ids.getOrPut(title) { news.incrementAndGet() } }
        nm.notify(id, Notification.Builder(app, NEWS).setSmallIcon(R.drawable.ic_stat).setContentTitle(title).setContentText(text).setContentIntent(open).setAutoCancel(true).build())
    }
}

private class PhoneEnv(val c: Context) : Env {
    private val storage = Environment.getExternalStorageDirectory()
    override val kind = Kind.PHONE
    override val live = LivePhone
    override val app get() = Updater.current
    override fun mayInstall() = Updater.allowed(c)
    override fun install(apk: File, version: AppVersion) = Updater.install(c, apk, version)
    override fun updateReady(peer: Peer, version: AppVersion) = Updater.ready(c, peer.name, version)
    override val defaultName = (Settings.Global.getString(c.contentResolver, "device_name") ?: Build.MODEL).take(40)
    override fun defaultRoot() = File(storage, "SyncPhone")
    override fun downloads(): File = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
    override fun allowedRoots() = listOf(storage)
    override fun suggestions(): List<Suggestion> {
        val all = listOf(tr("Aparat", "Camera") to "DCIM/Camera", tr("Zrzuty ekranu", "Screenshots") to "Pictures/Screenshots", tr("Zrzuty ekranu", "Screenshots") to "DCIM/Screenshots", tr("Pobrane", "Downloads") to "Download", tr("Dokumenty", "Documents") to "Documents", tr("Zdjęcia", "Pictures") to "Pictures", tr("Filmy", "Videos") to "Movies", tr("Muzyka", "Music") to "Music")
        return all.mapNotNull { (n, p) ->
            val d = File(storage, p); val files = d.walkTopDown().maxDepth(4).onEnter { it.name != META }.filter { it.isFile && !it.name.startsWith(".") }.take(20_000).toList()
            if (files.isEmpty()) return@mapNotNull null
            val img = files.filter { Node.isImage(it.name) }.maxByOrNull { it.lastModified() }
            val preview = img?.let { try { val o = ByteArrayOutputStream(); decodeImage(ImageDecoder.createSource(it), 260).compress(Bitmap.CompressFormat.JPEG, 78, o); Base64.encodeToString(o.toByteArray(), Base64.NO_WRAP) } catch (_: Exception) { null } }
            Suggestion(n, d.path, files.size, img != null, preview)
        }.distinctBy { it.name }.take(6)
    }
    override fun charging() = c.getSystemService(BatteryManager::class.java).isCharging
    override fun setClipboard(text: String) = c.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("SyncPhone", text))
    override fun notify(title: String, text: String) = Hub.notify(title, text)
    override fun battery() = c.getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).takeIf { it in 0..100 }
    override fun ring(from: String): Boolean { Bell.start(c, from); return true }
    override fun stopRing() = Bell.end(c)
    override fun quietNow() = Automation.quietNow(c)
    override fun setQuiet(on: Boolean) = Automation.setQuiet(c, on)
    override fun openLink(from: String, url: String) = Hub.link(from, url)
    override fun mirrored(from: String, app: String, title: String, text: String) = Hub.mirrored(from, app, title, text)
    override fun answerNote(key: String, text: String) = NoteService.reply(key, text)
    override fun setFocus(on: Boolean) = Automation.focus(on)
    override fun who(number: String) = Automation.contact(number)
    override fun people(text: String) = Automation.people(text)
    override fun callAct(what: String, text: String?) = Automation.callAct(what, text)
    override fun newPhotos(since: Long) = File(storage, "DCIM/Camera").listFiles { f -> f.isFile && !f.name.startsWith(".") && Tidying.of(f.name) == Tidy.PHOTOS && f.lastModified() > since }?.sortedBy { it.lastModified() } ?: emptyList()
    override fun log(text: String) { android.util.Log.i("SyncPhone", text) }
    override fun fileChanged(file: File) = MediaScannerConnection.scanFile(c, arrayOf(file.path), null, null)
}

/** Dzwoni kanałem budzika, więc słychać go także przy wyciszonym telefonie. */
object Bell {
    private const val ID = 4
    private val main = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var beeper: ToneGenerator? = null
    private var volume: Int? = null

    fun start(c: Context, from: String) = main.post {
        stop(c)
        val audio = c.getSystemService(AudioManager::class.java)
        try {
            val max = audio.getStreamMaxVolume(AudioManager.STREAM_ALARM); val now = audio.getStreamVolume(AudioManager.STREAM_ALARM)
            if (now < max * 3 / 4) { audio.setStreamVolume(AudioManager.STREAM_ALARM, max * 3 / 4, 0); volume = now }
        } catch (_: SecurityException) {}
        val tones = listOfNotNull(RingtoneManager.getActualDefaultRingtoneUri(c, RingtoneManager.TYPE_ALARM), RingtoneManager.getActualDefaultRingtoneUri(c, RingtoneManager.TYPE_RINGTONE))
        player = tones.firstNotNullOfOrNull { tone ->
            val m = MediaPlayer()
            try {
                m.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                m.setDataSource(c, tone); m.isLooping = true; m.prepare(); m.start(); m
            } catch (_: Exception) { m.release(); null }
        }
        // Dźwięk użytkownika może być skasowany; sygnał wbudowany w system działa zawsze.
        if (player == null) beeper = try { ToneGenerator(AudioManager.STREAM_ALARM, 100).also(::beep) } catch (_: RuntimeException) { null }
        val off = PendingIntent.getBroadcast(c, ID, Intent(c, BellReceiver::class.java), PendingIntent.FLAG_IMMUTABLE)
        c.getSystemService(NotificationManager::class.java).notify(ID, Notification.Builder(c, RING).setSmallIcon(R.drawable.ic_stat).setContentTitle(tr("Tu jestem!", "I'm here!")).setContentText(tr("$from szuka tego telefonu", "$from is looking for this phone")).setCategory(Notification.CATEGORY_ALARM)
            .setContentIntent(off).setDeleteIntent(off).addAction(Notification.Action.Builder(null, tr("Wycisz", "Stop ringing"), off).build()).build())
        main.postDelayed(timeout.also { t -> t.c = c }, 30_000)
    }.let {}

    /** Z wątku sieci, po kolei za [start]. */
    fun end(c: Context) { main.post { stop(c) } }

    private fun beep(t: ToneGenerator) { if (beeper != null && beeper !== t) return; t.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 900); main.postDelayed({ if (beeper === t) beep(t) }, 1300) }

    private val timeout = object : Runnable { var c: Context? = null; override fun run() { c?.let(::stop) } }

    fun stop(c: Context) {
        main.removeCallbacks(timeout)
        player?.release(); player = null; beeper?.release(); beeper = null
        volume?.let { try { c.getSystemService(AudioManager::class.java).setStreamVolume(AudioManager.STREAM_ALARM, it, 0) } catch (_: SecurityException) {} }; volume = null
        c.getSystemService(NotificationManager::class.java).cancel(ID)
    }
}

class BellReceiver : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) = Bell.stop(c.applicationContext) }

/** Trzyma łączność, gdy aplikacja jest zamknięta. */
class SyncService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var wake: PowerManager.WakeLock
    private lateinit var wifi: WifiManager.WifiLock
    private lateinit var multicast: WifiManager.MulticastLock
    private val media = object : ContentObserver(Handler(Looper.getMainLooper())) { override fun onChange(self: Boolean) { Hub.node?.poke() } }
    private val network = object : ConnectivityManager.NetworkCallback() { override fun onAvailable(n: Network) { Hub.node?.recheck() }
        override fun onLost(n: Network) { Hub.node?.automat?.left() } }
    private val power = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { Hub.node?.syncNow() } }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startForeground(1, card(tr("Czekam na urządzenia w sieci", "Waiting for devices on the network"), false))
        if (!hasFiles()) { stopSelf(); return }
        val node = Hub.ensure().node
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "syncphone:kopiowanie").apply { setReferenceCounted(false) }
        val w = applicationContext.getSystemService(WifiManager::class.java)
        wifi = w.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "syncphone").apply { setReferenceCounted(false) }
        multicast = w.createMulticastLock("syncphone").apply { setReferenceCounted(false); acquire() }
        contentResolver.registerContentObserver(MediaStore.Files.getContentUri("external"), true, media)
        getSystemService(ConnectivityManager::class.java).registerNetworkCallback(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), network)
        registerReceiver(power, IntentFilter(Intent.ACTION_POWER_CONNECTED))
        WakeReceiver.plan(this)
        scope.launch {
            while (true) {
                // Telefon nie zaśnie w połowie kopiowania.
                if (node.isWorking()) { wake.acquire(60_000); wifi.acquire() } else { if (wake.isHeld) wake.release(); if (wifi.isHeld) wifi.release() }
                delay(3000)
            }
        }
        scope.launch {
            combine(node.flow, Lang.choice) { s, lang ->
                val busy = s.status.entries.firstOrNull { it.value.progress != null }
                when {
                    s.config.paused -> tr("Synchronizacja wstrzymana", "Syncing is paused")
                    busy != null -> tr("Kopiuję: ${s.config.folders.find { it.id == busy.key }?.name ?: "pliki"}", "Copying: ${s.config.folders.find { it.id == busy.key }?.name ?: "files"}")
                    s.online.isNotEmpty() -> tr("Połączono: ", "Connected: ") + s.config.peers.filter { it.id in s.online }.joinToString { it.name }
                    else -> tr("Czekam na urządzenia w sieci", "Waiting for devices on the network")
                }.let { Triple(it, s.config.paused, lang) }
            }.distinctUntilChanged().collect { (t, paused) -> getSystemService(NotificationManager::class.java).notify(1, card(t, paused)) }
        }
        scope.launch { node.flow.map { it.config.background }.distinctUntilChanged().collect { if (!it) stopSelf() } }
    }

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        if (i?.action == "pauza") Hub.node?.let { it.setPaused(!it.config.paused) }
        return START_STICKY
    }

    private fun card(text: String, paused: Boolean): Notification = Notification.Builder(this, WORK).setSmallIcon(R.drawable.ic_stat).setContentTitle("SyncPhone").setContentText(text).setOngoing(true)
        .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
        .addAction(Notification.Action.Builder(null, if (paused) tr("Wznów", "Resume") else tr("Wstrzymaj", "Pause"), PendingIntent.getService(this, 1, Intent(this, SyncService::class.java).setAction("pauza"), PendingIntent.FLAG_IMMUTABLE)).build()).build()

    override fun onDestroy() {
        scope.cancel()
        if (::wake.isInitialized) {
            if (wake.isHeld) wake.release(); if (wifi.isHeld) wifi.release(); if (multicast.isHeld) multicast.release()
            contentResolver.unregisterContentObserver(media); getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(network); unregisterReceiver(power)
        }
        super.onDestroy()
    }

    companion object {
        fun start(c: Context) { if (hasFiles()) try { c.startForegroundService(Intent(c, SyncService::class.java)) } catch (_: IllegalStateException) {} }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action == Intent.ACTION_MY_PACKAGE_REPLACED) Updater.done(c)
        if (i.action != Intent.ACTION_BOOT_COMPLETED && i.action != Intent.ACTION_MY_PACKAGE_REPLACED || !hasFiles()) return
        if (Hub.ensure().node.config.background) SyncService.start(c) else Hub.stop()
    }
}

/** Co kwadrans budzi telefon na chwilę, żeby zajrzeć, czy jest coś do zrobienia. */
class WakeReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        plan(c)
        val n = Hub.node ?: return
        c.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "syncphone:kontrola").acquire(20_000)
        n.recheck(); Automation.beacon()
    }
    companion object {
        fun plan(c: Context) = c.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, SystemClock.elapsedRealtime() + 15 * 60_000L,
            PendingIntent.getBroadcast(c, 2, Intent(c, WakeReceiver::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
    }
}
