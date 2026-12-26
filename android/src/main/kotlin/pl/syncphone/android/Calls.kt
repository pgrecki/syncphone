package pl.syncphone.android

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.Range
import android.util.Size
import android.view.OrientationEventListener
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.viewinterop.AndroidView
import pl.syncphone.core.*
import kotlin.math.abs
import kotlin.math.atan

/** Telefon jako kamera i mikrofon laptopa. Stan zmieniamy tylko w głównym wątku. */
@SuppressLint("StaticFieldLeak")
object Calls {
    const val OPEN = "pl.syncphone.KAMERA"
    private var live: Live? = null
    var camera: CameraSender? = null; private set
    private var mic: MicSender? = null
    /** Zgoda dotyczyła też mikrofonu i nikt go w telefonie nie wyciszył. */
    private var micAllowed = false
    private var granted: Set<Feed> = emptySet()
    var preview: Surface? = null; private set
    private val memo get() = LivePhone.app.getSharedPreferences("nazywo", Context.MODE_PRIVATE)

    val on get() = camera != null || mic != null || granted.isNotEmpty()
    val wantsCamera get() = Feed.CAMERA in granted
    val who get() = live?.name ?: "Laptop"
    @get:SuppressLint("InlinedApi")
    val types get() = (if (camera != null || wantsCamera) ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA else 0) or
        // Kamera od razu zastrzega mikrofon, bo z tła Android nie pozwoliłby go później włączyć.
        (if (on && LivePhone.canRecord()) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0)

    fun needs(f: Set<Feed>) = listOfNotNull(Manifest.permission.CAMERA.takeIf { Feed.CAMERA in f }, Manifest.permission.RECORD_AUDIO.takeIf { Feed.MIC in f })
    private fun may(p: String) = LivePhone.app.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    /** Bez nowego pytania: mikrofon w trwającej rozmowie, na którą była już zgoda. */
    fun ready(l: Live, f: Feed) = f == Feed.MIC && live === l && camera != null && micAllowed && LivePhone.canRecord()
    fun muted() { LivePhone.main.post { micAllowed = false } }

    fun grant(a: LivePhone.Ask) {
        if (live !== a.live) end(Why.ENDED)
        live = a.live; granted = a.feeds.toSet(); if (Feed.MIC in a.feeds) micAllowed = true
    }

    fun begin(a: LivePhone.Ask) {
        val f = a.feeds.toList(); val was = camera
        for (x in f) enable(a.live, x)
        granted = emptySet()
        if (camera != null && was == null) try { LivePhone.app.startActivity(Intent(LivePhone.app, MainActivity::class.java).setAction(OPEN).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (_: Exception) {}
        LiveService.refresh()
    }

    fun enable(l: Live, f: Feed) {
        val p = if (f == Feed.CAMERA) Manifest.permission.CAMERA else Manifest.permission.RECORD_AUDIO
        if (!may(p)) { l.report(f, Phase.OFF, Why.DENIED); return }
        try {
            if (f == Feed.CAMERA) { if (camera == null) camera = CameraSender(LivePhone.app, l, Cam(hd = memo.getBoolean("hd", true), mirror = memo.getBoolean("lustro", false)), ::broken); l.reportCam(camera!!.cam) }
            else if (mic == null) mic = MicSender(l)
            l.report(f, Phase.ON)
        } catch (e: Exception) { android.util.Log.w("SyncPhone", "rozmowa $f: $e"); l.report(f, Phase.OFF, Why.FAILED) }
        LiveService.refresh()
    }

    private fun broken(c: CameraSender) { LivePhone.main.post { if (camera === c) { camera = null; c.close(); live?.report(Feed.CAMERA, Phase.OFF, Why.FAILED); rest() } } }

    fun stop(l: Live, f: Feed) {
        if (live !== l) return
        if (f == Feed.CAMERA) { camera?.close(); camera = null } else { mic?.close(); mic = null }
        rest()
    }
    fun end(why: Why) {
        val l = live ?: return; val c = camera != null; val m = mic != null
        camera?.close(); camera = null; mic?.close(); mic = null
        if (c) l.report(Feed.CAMERA, Phase.OFF, why); if (m) l.report(Feed.MIC, Phase.OFF, why)
        rest()
    }
    private fun rest() { if (camera == null) micAllowed = false; if (camera == null && mic == null && granted.isEmpty()) live = null; LiveService.refresh() }

    fun set(peer: String, c: Cam) { if (live?.pid == peer) live?.let { set(it, c) } }
    fun set(l: Live, c: Cam) {
        val x = camera ?: return; if (live !== l) return
        x.set(c); memo.edit().putBoolean("hd", x.cam.hd).putBoolean("lustro", x.cam.mirror).apply(); l.reportCam(x.cam)
    }
    fun show(s: Surface?) { preview = s; camera?.session() }
}

/** Obraz z kamery wprost do kodera, bez kopiowania przez pamięć aplikacji. */
class CameraSender(private val c: Context, private val live: Live, start: Cam, private val broken: (CameraSender) -> Unit) {
    private class Lens(val id: String, val zoom: Float, val turn: Int, val front: Boolean, val light: Boolean)
    private val man = c.getSystemService(CameraManager::class.java)
    private val thread = HandlerThread("kamera").apply { start() }
    private val h = Handler(thread.looper)
    private val lenses = find()
    var cam = start.copy(lens = lenses.keys.first(), lenses = lenses.keys.toList(), light = false, hasLight = lenses.values.first().light); private set
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var coder: VideoCoder? = null
    private var opened: String? = null
    private var tries = 0
    @Volatile private var closed = false
    /** Jak telefon jest trzymany, w ćwiartkach obrotu. */
    @Volatile private var held = 0
    private val tilt = object : OrientationEventListener(c) {
        // Zmiana dopiero przy wyraźnym obrocie, żeby obraz nie skakał przy 45 stopniach.
        override fun onOrientationChanged(d: Int) { if (d != ORIENTATION_UNKNOWN) { val q = ((d + 45) / 90) % 4; val off = abs(((d - held * 90 + 540) % 360) - 180); if (q != held && off > 60) held = q } }
    }
    /** Rozmiar obrazu, ten sam dla kodera i podglądu. */
    @Volatile var size = Size(1280, 720); private set

    init {
        if (lenses.isEmpty()) throw IllegalStateException("brak kamery")
        if (tilt.canDetectOrientation()) tilt.enable()
        size = fitting(); h.post(::open)
    }

    private fun find(): Map<Int, Lens> {
        class One(val id: String, val x: CameraCharacteristics) {
            val back = x[CameraCharacteristics.LENS_FACING] == CameraCharacteristics.LENS_FACING_BACK
            val front = x[CameraCharacteristics.LENS_FACING] == CameraCharacteristics.LENS_FACING_FRONT
            fun lens(zoom: Float) = Lens(id, zoom, x[CameraCharacteristics.SENSOR_ORIENTATION] ?: 90, front, x[CameraCharacteristics.FLASH_INFO_AVAILABLE] == true)
            val angle: Double get() { val s = x[CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE] ?: return .0; val f = x[CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS]?.minOrNull() ?: return .0; return 2 * atan(s.width / 2.0 / f) }
        }
        val all = man.cameraIdList.mapNotNull { try { One(it, man.getCameraCharacteristics(it)) } catch (_: Exception) { null } }
            .filter { CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_BACKWARD_COMPATIBLE in (it.x[CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES] ?: intArrayOf()) }
        val out = LinkedHashMap<Int, Lens>(); val main = all.firstOrNull { it.back } ?: all.firstOrNull { !it.front }
        if (main != null) {
            out[0] = main.lens(1f)
            val least = main.x[CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE]?.lower ?: 1f
            if (least < .8f) out[1] = main.lens(least)
            else all.filter { it.back && it !== main && it.angle > main.angle * 1.25 }.maxByOrNull { it.angle }?.let { out[1] = it.lens(1f) }
        }
        all.firstOrNull { it.front }?.let { out[2] = it.lens(1f) }
        return out
    }
    private val lens get() = lenses.getValue(cam.lens)

    /** Obraz 16:9 w wybranej jakości albo największy mniejszy, jaki kamera potrafi. */
    private fun fitting(): Size {
        val top = if (cam.hd) 1080 else 720
        val all = man.getCameraCharacteristics(lens.id)[CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP]?.getOutputSizes(MediaCodec::class.java)?.filter { it.height <= top && it.width <= 1920 } ?: emptyList()
        return all.filter { abs(it.width * 9 - it.height * 16) < 160 }.maxByOrNull { it.height } ?: all.maxByOrNull { it.width * it.height } ?: Size(640, 480)
    }

    private fun flags(): Int { val l = lens; val turn = (if (l.front) l.turn - held * 90 + 360 else l.turn + held * 90) % 360 / 90; return (turn shl Live.TURN) or if (cam.mirror) Live.MIRROR else 0 }

    @SuppressLint("MissingPermission")
    private fun open() {
        if (closed) return
        val id = lens.id
        if (opened == id && device != null) { make(); return }
        shut(); opened = id
        try {
            man.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(d: CameraDevice) { if (closed || opened != id) { d.close(); return }; device = d; make() }
                override fun onDisconnected(d: CameraDevice) { d.close(); if (device === d || opened == id) fail("zabrana przez inną aplikację") }
                override fun onError(d: CameraDevice, e: Int) { d.close(); if (device === d || opened == id) again("błąd $e") }
            }, h)
        } catch (e: Exception) { again("$e") }
    }
    private fun shut() { session = null; try { device?.close() } catch (_: Exception) {}; device = null; opened = null }
    private fun fail(why: String) { if (closed) return; android.util.Log.w("SyncPhone", "kamera: $why"); broken(this) }
    private fun again(why: String) { shut(); if (closed) return; if (++tries > 3) fail(why) else { android.util.Log.w("SyncPhone", "kamera, próba $tries: $why"); h.postDelayed(::open, 500) } }

    /** Podgląd pojawił się albo zniknął. */
    fun session() { h.post { if (device != null) make() } }

    private fun make() {
        val d = device ?: return; if (closed) return
        try {
            val v = coder ?: VideoCoder(live, Feed.CAMERA, size.width, size.height, 30, if (size.height > 720) 8_000_000 else 5_000_000, ::flags).also { it.start(); coder = it }
            val eye = Calls.preview?.takeIf { it.isValid }
            val outs = listOfNotNull(v.surface, eye)
            d.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, outs.map { OutputConfiguration(it) }, { h.post(it) }, object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) { if (closed || device !== d) return; session = s; tries = 0; ask(outs) }
                override fun onConfigureFailed(s: CameraCaptureSession) { if (device === d) again("nie przyjęła ustawień ${size.width}x${size.height}") }
            }))
        } catch (e: Exception) { again("$e") }
    }
    private var outs: List<Surface> = emptyList()
    private fun ask(o: List<Surface> = outs) {
        val s = session ?: return; outs = o; val x = man.getCameraCharacteristics(lens.id)
        try {
            s.setRepeatingRequest(s.device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                o.forEach(::addTarget)
                // Do 30 klatek; w ciemności kamera może zwolnić, żeby obraz był jaśniejszy.
                x[CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES]?.filter { it.upper == 30 }?.minByOrNull { abs(it.lower - 20) }?.let { r: Range<Int> -> set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, r) }
                if (CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO in (x[CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES] ?: intArrayOf())) set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                if (x[CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE] != null) set(CaptureRequest.CONTROL_ZOOM_RATIO, lens.zoom)
                set(CaptureRequest.FLASH_MODE, if (cam.light && lens.light) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF)
            }.build(), null, h)
        } catch (e: Exception) { if (session === s) again("$e") }
    }

    fun set(n: Cam) {
        val was = cam; val l = n.lens.takeIf { it in lenses } ?: was.lens; val light = lenses.getValue(l).light
        cam = was.copy(lens = l, hd = n.hd, mirror = n.mirror, light = n.light && light, hasLight = light)
        val now = fitting(); val other = now != size; size = now
        h.post { if (other) { coder?.close(); coder = null }; if (other || lenses.getValue(was.lens).id != lens.id) open() else ask() }
    }

    fun refresh() { coder?.refresh() }
    fun slower() { coder?.slower() }
    fun close() { if (closed) return; closed = true; tilt.disable(); h.post { shut(); coder?.close(); coder = null; thread.quitSafely() } }
}

/** Mikrofon telefonu, z tłumieniem echa i szumu, jeśli telefon je ma. */
class MicSender(private val live: Live) {
    @Volatile private var closed = false
    @SuppressLint("MissingPermission")
    private val rec = AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.MIC)
        .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(48000).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build())
        .setBufferSizeInBytes(maxOf(AudioRecord.getMinBufferSize(48000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), 48000 * 2 / 5)).build()
    private val clean = listOfNotNull(if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(rec.audioSessionId) else null, if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(rec.audioSessionId) else null).onEach { try { it.enabled = true } catch (_: IllegalStateException) {} }

    init {
        rec.startRecording()
        if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) { rec.release(); throw IllegalStateException("mikrofon nie ruszył") }
        Thread(::run, "mikrofon").start()
    }
    private fun run() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val b = ByteArray(960); var time = 0L
        while (!closed) {
            val n = rec.read(b, 0, b.size); if (n < 0) break
            time += n * 1_000_000L / (48000 * 2)
            // Laptop dostaje zawsze dwa kanały.
            val o = ByteArray(n * 2); for (i in 0 until n / 2) { o[i * 4] = b[i * 2]; o[i * 4 + 1] = b[i * 2 + 1]; o[i * 4 + 2] = b[i * 2]; o[i * 4 + 3] = b[i * 2 + 1] }
            live.send(Feed.MIC, 0, time, o)
        }
        clean.forEach { it.release() }; rec.release()
    }
    fun close() { closed = true; try { rec.stop() } catch (_: IllegalStateException) {} }
}

/** Podgląd wypełnia miejsce; obrotem i odbiciem przedniej kamery zajmuje się Android. */
@Composable
fun CameraView(modifier: Modifier, s: LiveState) = BoxWithConstraints(modifier.clipToBounds().background(Color.Black), Alignment.Center) {
    val z = Calls.camera?.size ?: return@BoxWithConstraints
    val c = LocalConfiguration.current; val tall = c.screenHeightDp > c.screenWidthDp
    val w = (if (tall) z.height else z.width).toFloat(); val h = (if (tall) z.width else z.height).toFloat(); val k = maxOf(maxWidth / w, maxHeight / h)
    key(z, s.cam?.lens) {
        AndroidView({ x -> SurfaceView(x).apply { holder.setFixedSize(z.width, z.height); holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(o: SurfaceHolder) {}
            override fun surfaceChanged(o: SurfaceHolder, f: Int, w: Int, h: Int) { if (w == z.width && h == z.height) Calls.show(o.surface) }
            override fun surfaceDestroyed(o: SurfaceHolder) { if (Calls.preview === o.surface) Calls.show(null) }
        }) } }, Modifier.requiredSize(k * w, k * h))
    }
}
