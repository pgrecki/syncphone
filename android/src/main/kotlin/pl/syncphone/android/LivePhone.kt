package pl.syncphone.android

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.view.Display
import pl.syncphone.core.*
import java.util.concurrent.ConcurrentHashMap

/** Obraz i dźwięk po stronie telefonu. Stan zmieniamy tylko w głównym wątku. */
@SuppressLint("StaticFieldLeak")
object LivePhone : LiveSide {
    lateinit var app: Application
    val main = Handler(Looper.getMainLooper())

    /** Prośba, która czeka na zgodę. */
    class Ask(val live: Live, val feeds: MutableSet<Feed>, val direct: Boolean) { val call = feeds.any { it.call } }
    var ask: Ask? = null; private set
    /** Użytkownik nacisnął przycisk w telefonie, więc naszego pytania już nie potrzeba. */
    private val here = ConcurrentHashMap<Pair<String, Feed>, Long>()
    var askScreen: Activity? = null

    private var projection: MediaProjection? = null
    private var target: Live? = null
    /** Od Androida 14 jedna zgoda wystarcza na jeden obraz. */
    private var pictureUsed = false
    private var screen: ScreenSender? = null
    private var sound: SoundSender? = null
    private var soundWithScreen = false
    /** Komputer, który stracił obraz przez zablokowanie telefonu. */
    private var resume: Live? = null
    private val players = ConcurrentHashMap<String, SoundPlayer>()

    /** Bez tego Wi-Fi oszczędza baterię i kursor na laptopie szarpie. */
    private val quick by lazy { app.getSystemService(WifiManager::class.java).createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "syncphone:pilot").apply { setReferenceCounted(false) } }

    /** Zaraz przyjdzie prośba z tego telefonu. */
    fun touched(peer: String, f: Feed, on: Boolean) { if (on) here[peer to f] = System.currentTimeMillis() else if (f == Feed.MIC) Calls.muted() }

    // ---- źródło ----
    override fun start(l: Live, f: Feed) { main.post {
        val direct = here.remove(l.pid to f)?.let { System.currentTimeMillis() - it < 3000 } == true
        if (f.call && Calls.ready(l, f)) { Calls.enable(l, f); return@post }
        val pr = projection
        if (!f.call && pr != null && target === l && !(f == Feed.SCREEN && pictureUsed)) { enable(l, f, pr); return@post }
        val now = ask
        if (now != null && now.live === l && now.call == f.call) now.feeds += f
        else { now?.let { refuse(it, Why.DENIED) }; ask = Ask(l, mutableSetOf(f), direct) }
        show()
    } }

    private fun show() {
        val a = ask ?: return
        val i = Intent(app, AskActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // W tle system może nie pozwolić otworzyć okna, więc prośba jest też w powiadomieniach.
        if (!Hub.visible) app.getSystemService(NotificationManager::class.java).notify(ASK, Notification.Builder(app, ASKS).setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(a.live.name + when { Feed.CAMERA in a.feeds -> tr(" chce użyć kamery telefonu", " wants to use the phone's camera"); Feed.MIC in a.feeds -> tr(" chce użyć mikrofonu telefonu", " wants to use the phone's microphone"); Feed.SCREEN in a.feeds -> tr(" chce pokazać ten ekran", " wants to show this screen"); else -> tr(" chce zagrać dźwięk telefonu", " wants to play the phone's sound") }).setContentText(tr("Stuknij, żeby odpowiedzieć", "Tap to respond")).setAutoCancel(true)
            .setCategory(Notification.CATEGORY_CALL).setTimeoutAfter(120_000).setContentIntent(PendingIntent.getActivity(app, ASK, i, PendingIntent.FLAG_IMMUTABLE)).build())
        try { app.startActivity(i) } catch (_: Exception) {}
    }

    private fun refuse(a: Ask, why: Why) { for (f in a.feeds) a.live.report(f, Phase.OFF, why); if (ask === a) closeAsk() }
    private fun closeAsk() { ask = null; app.getSystemService(NotificationManager::class.java).cancel(ASK); askScreen?.let { askScreen = null; it.finish() } }
    fun denied() { ask?.let { refuse(it, Why.DENIED) } }

    /** Zgoda z okna Androida; nagrywać wolno dopiero z działającej usługi. */
    fun allowed(data: Intent?) {
        val a = ask ?: return
        if (a.call) Calls.grant(a) else { end(null); target = a.live }
        try { app.startForegroundService(Intent(app, LiveService::class.java).putExtra("zgoda", data).putExtra("rozmowa", a.call)) }
        catch (e: Exception) { android.util.Log.w("SyncPhone", "usługa: $e"); refuse(a, Why.FAILED) }
    }

    fun begin(data: Intent?) {
        val a = ask ?: return
        if (a.call) { ask = null; closeAsk(); Calls.begin(a); return }
        if (data == null) return
        try {
            val pr = app.getSystemService(MediaProjectionManager::class.java).getMediaProjection(Activity.RESULT_OK, data) ?: throw IllegalStateException("brak zgody")
            pr.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { if (projection === pr) { projection = null; end(if (locked()) Why.LOCKED else Why.ENDED) } }
                override fun onCapturedContentResize(w: Int, h: Int) { screen?.resize(w, h); LiveControl.whole = screen?.isWhole(w, h) != false; tellControl() }
            }, main)
            projection = pr; pictureUsed = false
            val feeds = a.feeds.toList(); ask = null; closeAsk()
            for (f in feeds) enable(a.live, f, pr)
        } catch (e: Exception) { android.util.Log.w("SyncPhone", "nagrywanie: $e"); refuse(a, Why.FAILED); end(null) }
        LiveService.refresh()
    }

    private fun locked() = app.getSystemService(KeyguardManager::class.java).isKeyguardLocked || !app.getSystemService(PowerManager::class.java).isInteractive
    fun canRecord() = app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    private fun enable(l: Live, f: Feed, pr: MediaProjection) {
        try {
            if (f == Feed.SCREEN) {
                pictureUsed = true; resume = null; LiveControl.whole = true
                screen = ScreenSender(app, l, pr); l.report(f, Phase.ON); LiveControl.tell(l)
                if (sound == null && canRecord() && !l.state.on(Feed.COMPUTER_SOUND)) { soundWithScreen = true; enable(l, Feed.PHONE_SOUND, pr) }
            } else if (sound == null) {
                if (!canRecord()) { l.report(f, Phase.OFF, Why.DENIED); return }
                sound = SoundSender(app, l, pr); l.report(f, Phase.ON)
            }
        } catch (e: Exception) { android.util.Log.w("SyncPhone", "start $f: $e"); if (f == Feed.SCREEN) { screen?.close(); screen = null } else { sound?.close(); sound = null }; l.report(f, Phase.OFF, Why.FAILED) }
        LiveService.refresh()
    }

    override fun stop(l: Live, f: Feed) { main.post {
        ask?.let { a -> if (a.live === l && a.feeds.remove(f) && a.feeds.isEmpty()) closeAsk() }
        if (f.call) { Calls.stop(l, f); return@post }
        if (target !== l) return@post
        if (f == Feed.SCREEN) {
            screen?.close(); screen = null
            if (soundWithScreen && sound != null) { quiet(); l.report(Feed.PHONE_SOUND, Phase.OFF, Why.ENDED) }
        } else if (f == Feed.PHONE_SOUND) quiet()
        release()
    } }

    private fun quiet() { sound?.close(); sound = null; soundWithScreen = false }
    private fun release() { if (screen == null && sound == null) { val pr = projection; projection = null; target = null; pr?.stop() }; LiveService.refresh() }

    /** Kończy nagrywanie z naszej strony. */
    fun end(why: Why?) {
        val l = target; val had = screen != null; val heard = sound != null
        screen?.close(); screen = null; quiet()
        if (l != null) { if (had) l.report(Feed.SCREEN, Phase.OFF, why ?: Why.ENDED); if (heard) l.report(Feed.PHONE_SOUND, Phase.OFF, why ?: Why.ENDED); if (had && why == Why.LOCKED) resume = l }
        release()
    }

    /** Ekran zgasł: obraz się kończy, a sam dźwięk gra dalej, dopóki pozwala na to Android. */
    fun screenOff() {
        val l = target ?: return
        if (screen == null) return
        screen?.close(); screen = null; l.report(Feed.SCREEN, Phase.OFF, Why.LOCKED); resume = l
        if (soundWithScreen) { quiet(); l.report(Feed.PHONE_SOUND, Phase.OFF, Why.LOCKED) }
        release()
    }

    /** Po odblokowaniu jedno stuknięcie wystarczy, żeby wrócić do pokazywania. */
    fun unlocked() {
        val l = resume ?: return; resume = null
        app.getSystemService(NotificationManager::class.java).notify(ASK, Notification.Builder(app, ASKS).setSmallIcon(R.drawable.ic_stat).setContentTitle(tr("Wrócić do pokazywania ekranu?", "Go back to showing the screen?")).setContentText(tr("Stuknij, żeby ${l.name} znów widział ten ekran", "Tap to let ${l.name} see this screen again"))
            .setAutoCancel(true).setTimeoutAfter(120_000).setContentIntent(PendingIntent.getActivity(app, 9, Intent(app, AskActivity::class.java).setAction(AGAIN).putExtra("komputer", l.pid).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)).build())
    }

    override fun needKey(l: Live, f: Feed) { if (f == Feed.CAMERA) Calls.camera?.refresh() else screen?.refresh() }
    override fun congested(l: Live, f: Feed) { if (f == Feed.CAMERA) Calls.camera?.slower() else screen?.slower() }

    // ---- odbiór ----
    override fun changed(l: Live, f: Feed, on: Boolean) {
        if (f == Feed.DESKTOP) DeskView.turn(l, on)
        if (f == Feed.CONTROL || f == Feed.DESKTOP) { main.post { try { if (on) quick.acquire() else if (quick.isHeld) quick.release() } catch (_: Exception) {} }; return }
        if (f != Feed.COMPUTER_SOUND) return
        players.remove(l.pid)?.close()
        if (on) try { players[l.pid] = SoundPlayer(app) { Hub.node?.live?.want(l.pid, f, false) } } catch (e: Exception) { android.util.Log.w("SyncPhone", "głośnik: $e") }
        main.post { LiveService.refresh() }
    }
    override fun frame(l: Live, f: Feed, flags: Int, time: Long, data: ByteArray) { if (f == Feed.DESKTOP) DeskView.frame(l, flags and Live.KEY != 0, time, data) else players[l.pid]?.play(data) }

    override fun message(l: Live, m: LiveMsg) {
        when (m.t) {
            "refresh" -> needKey(l, m.f ?: Feed.SCREEN)
            "setcam" -> Live.cam(m)?.let { c -> main.post { Calls.set(l, c) } }
            "allow" -> main.post { LiveControl.set(m.on, remote = true) }
            else -> if (target === l && l.state.on(Feed.SCREEN)) main.post { LiveControl.act(m) }
        }
    }

    val recording get() = projection != null || ask != null && target === ask?.live
    val busy get() = ask != null || Calls.on || projection != null || players.isNotEmpty()
    val showing get() = screen != null
    val playing get() = players.isNotEmpty()
    val who get() = target?.name
    fun tellControl() { main.post { target?.let(LiveControl::tell) } }

    fun prepare(a: Application) {
        app = a; SoundSender.restore(a)
        a.registerReceiver(object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) = unlocked() }, IntentFilter(Intent.ACTION_USER_PRESENT))
    }

    const val ASK = 6
    const val ASKS = "prosby"
    const val AGAIN = "pl.syncphone.WZNOW"
}

/** Trzyma nagrywanie i odtwarzanie przy życiu oraz pokazuje przycisk „Zakończ”. */
class LiveService : Service() {
    private var receiver: BroadcastReceiver? = null
    private var wake: PowerManager.WakeLock? = null
    private var cpu: PowerManager.WakeLock? = null
    private var wifi: List<WifiManager.WifiLock> = emptyList()
    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, id: Int): Int {
        if (i?.action == "koniec") { LivePhone.end(Why.ENDED); Calls.end(Why.ENDED); Hub.node?.let { n -> n.flow.value.live.keys.forEach { n.live.want(it, Feed.COMPUTER_SOUND, false) } }; return START_NOT_STICKY }
        now = this
        val data = i?.let { if (Build.VERSION.SDK_INT >= 33) it.getParcelableExtra("zgoda", Intent::class.java) else @Suppress("DEPRECATION") it.getParcelableExtra("zgoda") }
        if (!card()) { stopSelf(); LivePhone.denied(); return START_NOT_STICKY }
        if (receiver == null) receiver = object : BroadcastReceiver() { override fun onReceive(c: Context, x: Intent) { LivePhone.screenOff() } }.also { registerReceiver(it, IntentFilter(Intent.ACTION_SCREEN_OFF)) }
        if (data != null || i?.getBooleanExtra("rozmowa", false) == true) LivePhone.begin(data) else update()
        return START_NOT_STICKY
    }

    @SuppressLint("InlinedApi")
    private fun card(): Boolean {
        val types = (if (LivePhone.recording) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0) or (if (LivePhone.playing) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0) or Calls.types
        val title = if (Calls.on) tr("${Calls.who} używa ${if (Calls.camera != null || Calls.wantsCamera) "kamery" else "mikrofonu"} telefonu", "${Calls.who} is using the phone's ${if (Calls.camera != null || Calls.wantsCamera) "camera" else "microphone"}") else if (LivePhone.showing || LivePhone.recording && !LivePhone.playing) tr("${LivePhone.who ?: "Laptop"} widzi lub słyszy ten telefon", "${LivePhone.who ?: "Laptop"} can see or hear this phone") else tr("Gra dźwięk laptopa", "Playing the laptop's sound")
        val n = Notification.Builder(this, WORK).setSmallIcon(R.drawable.ic_stat).setContentTitle(title).setContentText(tr("Stuknij, żeby otworzyć SyncPhone", "Tap to open SyncPhone")).setOngoing(true)
            .setContentIntent(PendingIntent.getActivity(this, 7, Intent(this, MainActivity::class.java).setAction("pl.syncphone.NAZYWO"), PendingIntent.FLAG_IMMUTABLE))
            .addAction(Notification.Action.Builder(null, tr("Zakończ", "End"), PendingIntent.getService(this, 8, Intent(this, LiveService::class.java).setAction("koniec"), PendingIntent.FLAG_IMMUTABLE)).build()).build()
        return try { startForeground(7, n, if (types == 0) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else types); true } catch (e: Exception) { android.util.Log.w("SyncPhone", "usługa na żywo: $e"); false }
    }

    @Suppress("DEPRECATION")
    private fun update() {
        if (!LivePhone.recording && !LivePhone.playing && !Calls.on) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return }
        card()
        val pm = getSystemService(PowerManager::class.java)
        if (cpu == null) cpu = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "syncphone:nazywo").apply { setReferenceCounted(false); acquire(12 * 3600_000L) }
        if (wifi.isEmpty()) wifi = listOf(WifiManager.WIFI_MODE_FULL_HIGH_PERF, WifiManager.WIFI_MODE_FULL_LOW_LATENCY).map { applicationContext.getSystemService(WifiManager::class.java).createWifiLock(it, "syncphone:nazywo").apply { setReferenceCounted(false); acquire() } }
        // Samo wygaśnięcie ekranu zablokowałoby telefon i przerwało pokazywanie.
        if (LivePhone.showing && wake == null) wake = pm.newWakeLock(PowerManager.SCREEN_DIM_WAKE_LOCK, "syncphone:ekran").apply { setReferenceCounted(false); acquire(12 * 3600_000L) }
        else if (!LivePhone.showing) { wake?.release(); wake = null }
    }

    override fun onDestroy() { if (now === this) now = null; receiver?.let { unregisterReceiver(it) }; wake?.release(); cpu?.release(); wifi.forEach { it.release() }; Hub.rest(); super.onDestroy() }

    companion object {
        private var now: LiveService? = null
        fun refresh() {
            val s = now
            if (s != null) s.update()
            else if (LivePhone.playing || Calls.on) try { LivePhone.app.startForegroundService(Intent(LivePhone.app, LiveService::class.java)) } catch (e: Exception) { android.util.Log.w("SyncPhone", "usługa: $e") }
        }
    }
}

/** Obraz ekranu jako H.264, kodowany sprzętowo. */
class ScreenSender(private val c: Context, private val live: Live, private val projection: MediaProjection) {
    private val display = c.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
    private var coder: VideoCoder
    private var picture: VirtualDisplay? = null
    private var own = false
    private var size: Point
    private var limit = 1920
    private var closed = false
    private val turn = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) {}
        override fun onDisplayRemoved(id: Int) {}
        override fun onDisplayChanged(id: Int) { if (id == Display.DEFAULT_DISPLAY && !own) real().let { restart(it.x, it.y) } }
    }

    init {
        size = fit(real()); coder = openFitting()
        c.getSystemService(DisplayManager::class.java).registerDisplayListener(turn, LivePhone.main)
    }

    @Suppress("DEPRECATION")
    private fun real() = Point().also { display.getRealSize(it) }
    private fun fit(p: Point): Point {
        val k = minOf(1f, limit.toFloat() / maxOf(p.x, p.y))
        val round = { v: Int -> maxOf(16, Math.round(v * k / 8) * 8) }
        return Point(round(p.x), round(p.y))
    }

    private fun open(): VideoCoder {
        val v = VideoCoder(live, Feed.SCREEN, size.x, size.y, 60, 10_000_000)
        try {
            val old = picture; val dpi = c.resources.displayMetrics.densityDpi
            if (old == null) picture = projection.createVirtualDisplay("SyncPhone", size.x, size.y, dpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, v.surface, null, null)
            else { old.resize(size.x, size.y, dpi); old.surface = v.surface }
            v.start(); return v
        } catch (e: Exception) { v.close(); picture?.release(); picture = null; throw e }
    }
    /** Słabsze telefony nie kodują tak dużego obrazu. */
    private fun openFitting(): VideoCoder { while (true) try { return open() } catch (e: VideoCoder.TooBig) { if (picture != null || limit <= 960) throw e; limit = if (limit > 1280) 1280 else 960; size = fit(real()) } }

    fun resize(w: Int, h: Int) { own = true; if (w > 0 && h > 0) restart(w, h) }
    /** Pokazujemy cały ekran, a nie jedną aplikację. */
    fun isWhole(w: Int, h: Int) = real().let { it.x == w && it.y == h }
    private fun restart(w: Int, h: Int) {
        val n = fit(Point(w, h)); if (closed || n == size) return
        size = n
        val old = coder
        try { coder = open() } catch (e: Exception) { android.util.Log.w("SyncPhone", "obrót: $e") }
        old.close()
    }

    fun refresh() = coder.refresh()
    fun slower() = coder.slower()

    fun close() { closed = true; c.getSystemService(DisplayManager::class.java).unregisterDisplayListener(turn); coder.close(); picture?.release(); picture = null }
}

/** Dźwięk innych aplikacji; w telefonie na ten czas zapada cisza. */
class SoundSender(private val c: Context, private val live: Live, projection: MediaProjection) {
    @Volatile private var closed = false
    private val audio = c.getSystemService(AudioManager::class.java)
    private val memo = c.getSharedPreferences("nazywo", Context.MODE_PRIVATE)
    private val rec: AudioRecord

    init {
        @SuppressLint("MissingPermission")
        rec = AudioRecord.Builder().setAudioPlaybackCaptureConfig(AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA).addMatchingUsage(AudioAttributes.USAGE_GAME).addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(48000).setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build()).setBufferSizeInBytes(48000 * 4 / 5).build()
        rec.startRecording()
        if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) { rec.release(); throw IllegalStateException("nagrywanie dźwięku nie ruszyło") }
        if (memo.getBoolean("wyciszaj", true)) mute(); Thread(::run, "dźwięk").start()
    }

    private fun mute() { try { val v = audio.getStreamVolume(AudioManager.STREAM_MUSIC); if (v > 0) { memo.edit().putInt("glosnosc", v).apply(); audio.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0) } } catch (_: SecurityException) {} }

    private fun run() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val b = ByteArray(1920); var quiet = 0; var time = 0L; var heard = false
        while (!closed) {
            val n = rec.read(b, 0, b.size); if (n <= 0) { if (n < 0) break; continue }
            time += n * 1_000_000L / (48000 * 4)
            quiet = if ((0 until n).all { b[it] == 0.toByte() }) quiet + 1 else 0
            if (quiet == 0) heard = true
            // Niektóre telefony po wyciszeniu oddają samą ciszę; wtedy dźwięk musi grać w obu miejscach.
            if (!heard && quiet == 300 && memo.contains("glosnosc") && audio.isMusicActive) { memo.edit().putBoolean("wyciszaj", false).apply(); restore(c) }
            if (quiet < 50) live.send(Feed.PHONE_SOUND, 0, time, b.copyOf(n))
        }
        rec.release()
    }

    fun close() { closed = true; try { rec.stop() } catch (_: IllegalStateException) {}; restore(c) }

    companion object {
        /** Oddaje głośność sprzed wyciszenia, także po nagłym zamknięciu aplikacji. */
        fun restore(c: Context) {
            val memo = c.getSharedPreferences("nazywo", Context.MODE_PRIVATE); val v = memo.getInt("glosnosc", 0); if (v == 0) return
            memo.edit().remove("glosnosc").apply()
            val a = c.getSystemService(AudioManager::class.java)
            try { if (a.getStreamVolume(AudioManager.STREAM_MUSIC) == 0) a.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0) } catch (_: SecurityException) {}
        }
    }
}

/** Gra dźwięk komputera; milknie na czas rozmowy i po odłączeniu słuchawek. */
class SoundPlayer(private val c: Context, private val stop: () -> Unit) {
    private val audio = c.getSystemService(AudioManager::class.java)
    private val look = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE).build()
    private val fmt = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(48000).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build()
    private val track = AudioTrack.Builder().setAudioAttributes(look).setAudioFormat(fmt).setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
        .setBufferSizeInBytes(maxOf(AudioTrack.getMinBufferSize(48000, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT), 48000 * 4 * 15 / 100)).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(look).setOnAudioFocusChangeListener({ when (it) {
        AudioManager.AUDIOFOCUS_LOSS -> stop(); AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> track.setVolume(0f); AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> track.setVolume(.25f); AudioManager.AUDIOFOCUS_GAIN -> track.setVolume(1f) } }, LivePhone.main).build()
    private val unplugged = object : BroadcastReceiver() { override fun onReceive(x: Context, i: Intent) = stop() }
    @Volatile private var closed = false

    init { audio.requestAudioFocus(focus); c.registerReceiver(unplugged, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)); track.play() }

    /** Nadmiar po zacięciu sieci przepada, więc opóźnienie nie rośnie. */
    fun play(b: ByteArray) { if (!closed) try { track.write(b, 0, b.size, AudioTrack.WRITE_NON_BLOCKING) } catch (_: IllegalStateException) {} }
    fun close() { if (closed) return; closed = true; c.unregisterReceiver(unplugged); audio.abandonAudioFocusRequest(focus); try { track.pause(); track.flush() } catch (_: IllegalStateException) {}; track.release() }
}
