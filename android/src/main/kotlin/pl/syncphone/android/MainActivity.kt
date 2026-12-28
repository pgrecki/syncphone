package pl.syncphone.android

import pl.syncphone.core.tr
import android.Manifest
import android.annotation.SuppressLint
import android.app.Application
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.ImageDecoder
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.KeyEvent
import android.util.LruCache
import android.webkit.MimeTypeMap
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.zxing.BarcodeFormat
import com.journeyapps.barcodescanner.BarcodeView
import com.journeyapps.barcodescanner.DefaultDecoderFactory
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import pl.syncphone.core.Cam
import pl.syncphone.core.Feed
import pl.syncphone.core.LiveState
import pl.syncphone.core.Node
import pl.syncphone.core.Peer
import pl.syncphone.core.Invite
import pl.syncphone.core.Rules
import pl.syncphone.core.Source
import pl.syncphone.ui.*
import java.io.File
import java.io.InputStream
import java.lang.ref.WeakReference

val figtree = FontFamily(Font(R.font.figtree_400, FontWeight.Normal), Font(R.font.figtree_700, FontWeight.Bold))

class PhoneHost(private val app: Application) : Host {
    var activity = WeakReference<MainActivity>(null)
    override val phone = true
    private val cache = object : LruCache<String, ImageBitmap>((Runtime.getRuntime().maxMemory() / 6 / 1024).toInt()) { override fun sizeOf(k: String, v: ImageBitmap) = v.width * v.height * 4 / 1024 }
    private val gate = java.util.concurrent.Semaphore(3)

    override fun thumbnail(path: String, px: Int): ImageBitmap? {
        val f = File(path); val key = "$path|${f.lastModified()}|$px"
        cache.get(key)?.let { return it }
        if (!f.isFile) return null
        gate.acquire()
        return try { (if (Node.isVideo(path)) still(path, px) ?: return null else decodeImage(ImageDecoder.createSource(f), px)).asImageBitmap().also { cache.put(key, it) } } catch (_: Throwable) { null } finally { gate.release() }
    }
    override fun decode(bytes: ByteArray) = try { decodeImage(ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes)), 320).asImageBitmap() } catch (_: Exception) { null }
    override fun picture(path: String) = try { decodeImage(ImageDecoder.createSource(File(path)), 1600, 4096).asImageBitmap() } catch (_: Throwable) { null }
    override fun movie(path: String): Movie = PhoneMovie(app, path)
    override fun fullscreen(on: Boolean, wide: Boolean) { activity.get()?.requestedOrientation = if (!on) ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED else if (wide) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT }
    override fun systemBars(show: Boolean) { activity.get()?.window?.let { w -> WindowCompat.getInsetsController(w, w.decorView).run { systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE; if (show) show(WindowInsetsCompat.Type.systemBars()) else hide(WindowInsetsCompat.Type.systemBars()) } } }
    override fun pickFiles(done: (List<Source>) -> Unit) { activity.get()?.pickFiles(done) }
    override fun pickFolder(done: (String) -> Unit) { activity.get()?.pickFolder(done) }

    private fun view(path: String, action: String): Intent {
        val f = File(path); val uri = FileProvider.getUriForFile(app, app.packageName + ".pliki", f)
        val type = MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "application/octet-stream"
        val i = Intent(action).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return if (action == Intent.ACTION_SEND) i.setType(type).putExtra(Intent.EXTRA_STREAM, uri).apply { clipData = ClipData.newRawUri("", uri) } else i.setDataAndType(uri, type)
    }
    override fun open(path: String) { try { activity.get()?.startActivity(view(path, Intent.ACTION_VIEW)) } catch (_: ActivityNotFoundException) { Hub.ui?.message = tr("Żadna aplikacja nie otwiera takich plików", "No app can open this kind of file") } catch (_: IllegalArgumentException) {} }
    override val shareOut: ((String) -> Unit) = { p -> try { activity.get()?.startActivity(Intent.createChooser(view(p, Intent.ACTION_SEND), null)) } catch (_: IllegalArgumentException) {} }
    override fun clipboard() = app.getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(app)?.toString() ?: ""
    override val previewsClipboard = false
    override fun copy(text: String) = app.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("SyncPhone", text))
    override var autostart: Boolean? get() = null; set(_) {}
    override fun pretty(path: String): String { val root = Environment.getExternalStorageDirectory().path; return if (path.startsWith("$root/")) path.removePrefix("$root/").replace("/", " / ") else path }
    private val audio = app.getSystemService(AudioManager::class.java)
    override fun volume(f: Feed) = audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    override fun setVolume(f: Feed, v: Float) = try { audio.setStreamVolume(AudioManager.STREAM_MUSIC, Math.round(v * audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)), 0) } catch (_: SecurityException) {}
    override fun touched(peer: String, f: Feed, on: Boolean) = LivePhone.touched(peer, f, on)
    override val camera: (@Composable (Modifier, Peer, LiveState) -> Unit) = { m, _, s -> CameraView(m, s) }
    override val desk get() = DeskView
    override fun setCam(peer: String, c: Cam) = LivePhone.main.post { Calls.set(peer, c) }.let {}
    override val whole = BuildConfig.FULL
    override val version get() = BuildConfig.VERSION_NAME
    override fun canNotes() = whole && NoteService.allowed(app)
    override fun askNotes() { activity.get()?.let { a -> a.startActivity(Intent(a, AskActivity::class.java).setAction(AskActivity.NOTES)) } }
    override fun awake(on: Boolean) { activity.get()?.window?.run { if (on) addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) } }
    override fun missing(r: Rules) = Automation.missing(app, r)
    override fun ask(n: Need) { activity.get()?.ask(n) }
    override val watched get() = Hub.visible
    override fun beaconTrouble() = Automation.trouble()
    override fun control(peer: String, on: Boolean) = LiveControl.set(on, remote = false)
    private var photos = 0
    /** Podgląd zdjęcia leży na ekranie, który sam może mieć zdjęcie pod paskiem, więc liczymy oba. */
    override fun overPhoto(on: Boolean) { photos = maxOf(0, photos + if (on) 1 else -1); activity.get()?.lightBars(photos > 0) }
    override val scanner: (@Composable (Modifier, (String) -> Unit) -> Unit)? =
        if (app.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) { m, f -> Scanner(m, f) } else null
}

@Composable
private fun Scanner(modifier: Modifier, onCode: (String) -> Unit) {
    val c = LocalContext.current
    var ok by remember { mutableStateOf(c.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok = it }
    val now by rememberUpdatedState(onCode)
    LaunchedEffect(Unit) { if (!ok) ask.launch(Manifest.permission.CAMERA) }
    if (!ok) Column(modifier.padding(24.dp), Arrangement.spacedBy(14.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
        T(tr("Aparat potrzebuje zgody, żeby odczytać kod.", "The camera needs permission to read the code."), color = Color.White)
        Pill(tr("Zezwól na aparat", "Allow camera"), { if ((c as MainActivity).shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) ask.launch(Manifest.permission.CAMERA) else c.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${c.packageName}"))) }, tone = Tone.Tint)
    } else AndroidView({ x -> BarcodeView(x).apply { decoderFactory = DefaultDecoderFactory(listOf(BarcodeFormat.QR_CODE)); decodeContinuous { r -> r?.text?.let { now(it) } }; resume() } }, modifier, onRelease = { it.pause() })
}

/** Plik z innej aplikacji. */
class UriSource(val c: Context, val uri: Uri, override val name: String, override val size: Long) : Source {
    override val mtime = 0L
    override fun open(): InputStream = c.contentResolver.openInputStream(uri) ?: throw java.io.IOException(tr("Brak dostępu do pliku", "No access to the file"))
}

fun uriSource(c: Context, u: Uri): Source {
    var name = "plik"; var size = 0L
    c.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { q -> if (q.moveToFirst()) { q.getString(0)?.let { name = it }; if (!q.isNull(1)) size = q.getLong(1) } }
    return UriSource(c.applicationContext, u, name, size)
}

class MainActivity : ComponentActivity() {
    private var filesDone: ((List<Source>) -> Unit)? = null
    private var folderDone: ((String) -> Unit)? = null
    private val files = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { l -> filesDone?.invoke(l.map(::source)); filesDone = null }
    private val folder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { u -> if (u != null) { val p = pathOf(u); if (p != null) folderDone?.invoke(p) else Hub.ui?.message = tr("Tego miejsca nie da się synchronizować. Wybierz folder w pamięci telefonu.", "This location can't be synced. Choose a folder in the phone's storage.") }; folderDone = null }
    private val news = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }
    private val rules = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { got ->
        Automation.beacon()
        // Po dwóch odmowach Android nie pokazuje już okna, a w aplikacjach spoza sklepu potrafi je od razu zablokować.
        if (got.isNotEmpty() && got.values.none { it } && got.keys.none { shouldShowRequestPermissionRationale(it) }) Hub.ui?.confirm = Ui.Confirm(tr("Android nie dał zgody", "Android didn't give permission"),
            tr("Otwórz informacje o aplikacji i włącz ją w „Uprawnieniach”. Jeśli przełącznik jest szary, stuknij tam ⋮ i wybierz „Zezwól na ustawienia z ograniczeniami”.", "Open the app info and turn it on under “Permissions”. If the switch is greyed out, tap ⋮ there and choose “Allow restricted settings”."), tr("Otwórz ustawienia", "Open settings")) { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
    }
    fun ask(n: Need) {
        if (n == Need.FOCUS) { try { startActivity(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)); android.widget.Toast.makeText(this, tr("Włącz dostęp dla SyncPhone i wróć", "Turn on access for SyncPhone and come back"), android.widget.Toast.LENGTH_LONG).show() } catch (_: android.content.ActivityNotFoundException) {} }
        else rules.launch(Automation.permissions(n))
    }
    private var allowed by mutableStateOf(false)
    private var awake by mutableStateOf(false)

    fun pickFiles(f: (List<Source>) -> Unit) { filesDone = f; picker { files.launch(arrayOf("*/*")) } }
    fun pickFolder(f: (String) -> Unit) { folderDone = f; picker { folder.launch(null) } }
    /** Okrojone systemy nie mają aplikacji Pliki. */
    private fun picker(open: () -> Unit) { try { open() } catch (_: android.content.ActivityNotFoundException) { android.widget.Toast.makeText(this, tr("Włącz w telefonie aplikację Pliki, żeby coś wybrać.", "Enable the Files app on the phone to choose something."), android.widget.Toast.LENGTH_LONG).show() } }

    private fun source(u: Uri) = uriSource(this, u)

    fun lightBars(photo: Boolean) {
        val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars = !photo && !night
    }

    private fun pathOf(u: Uri): String? {
        if (u.authority != "com.android.externalstorage.documents") return null
        val id = DocumentsContract.getTreeDocumentId(u); val volume = id.substringBefore(':'); val rest = id.substringAfter(':', "")
        val root = if (volume == "primary") Environment.getExternalStorageDirectory() else if (volume == "home") File(Environment.getExternalStorageDirectory(), "Documents") else File("/storage/$volume")
        return if (rest.isEmpty()) null else File(root, rest).path
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b); enableEdgeToEdge()
        allowed = hasFiles()
        if (allowed) begin()
        if (b == null) take(intent)
        setContent {
            // Włączenie pracy w tle w ustawieniach działa od razu.
            Hub.ui?.let { u -> LaunchedEffect(u) { u.node.flow.map { it.config.background }.distinctUntilChanged().collect { if (it) SyncService.start(this@MainActivity) } } }
            SyncTheme(isSystemInDarkTheme(), figtree) {
                val ui = Hub.ui
                if (!allowed || ui == null) Welcome() else { BackHandler(ui.album != null || ui.stack.size > 1 || ui.picked.isNotEmpty()) { ui.back() }; App(ui) }
            }
        }
    }
    /** W prezentacji przyciski głośności zmieniają slajdy. */
    private fun slideKey(code: Int): Int {
        val ui = Hub.ui
        if (ui == null || ui.stack.last() != Screen.Control || ui.controlTab != 2) return 0
        return when (code) { KeyEvent.KEYCODE_VOLUME_DOWN -> 1; KeyEvent.KEYCODE_VOLUME_UP -> -1; else -> 0 }
    }
    override fun onKeyDown(code: Int, e: KeyEvent): Boolean { val k = slideKey(code); return k != 0 && (e.repeatCount > 0 || Hub.ui?.slide(k) == true) || super.onKeyDown(code, e) }
    override fun onKeyUp(code: Int, e: KeyEvent) = slideKey(code) != 0 || super.onKeyUp(code, e)
    override fun onNewIntent(i: Intent) { super.onNewIntent(i); take(i) }

    override fun onResume() {
        super.onResume()
        awake = getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)
        if (!allowed && hasFiles()) { begin(); allowed = true; if (Build.VERSION.SDK_INT >= 33) news.launch(Manifest.permission.POST_NOTIFICATIONS); take(intent) }
        if (allowed && Updater.resumed(this)) update()
    }
    private fun update() { val ui = Hub.ui ?: return; ui.run { ui.node.recheck(); kotlinx.coroutines.withTimeoutOrNull(15_000) { ui.node.flow.first { it.updates.isNotEmpty() } }?.let { ui.node.update(it.updates.keys.first()) } ?: run { ui.message = tr("Laptop jest teraz poza zasięgiem. Nowa wersja poczeka.", "The laptop is offline right now. The new version will wait.") } } }
    override fun onStart() { super.onStart(); if (allowed) begin(); Hub.onScreen(true) }
    override fun onStop() {
        super.onStop(); Hub.onScreen(false); Hub.ui?.movie?.pause()
        if (!isChangingConfigurations) Hub.rest()
    }

    private fun begin() {
        val ui = Hub.ensure(); (ui.host as PhoneHost).activity = WeakReference(this)
        if (ui.node.config.background) SyncService.start(this)
    }

    /** Skrót z ikony aplikacji i kod łączenia przysłany w wiadomości. */
    private fun take(i: Intent?) {
        val ui = Hub.ui ?: return
        if (i?.action == "pl.syncphone.WYSLIJ") { ui.sendTo = i.getStringExtra("dokad"); ui.tab(Screen.Send); setIntent(Intent(this, MainActivity::class.java)); return }
        if (i?.action == LaptopNotes.OPEN) {
            val p = LaptopNotes.read(i)?.takeIf { LaptopNotes.trusted(this, i) }; setIntent(Intent(this, MainActivity::class.java)); ui.tab(Screen.Live)
            if (p != null) ui.run { val trouble = LaptopNotes.press(applicationContext, p); if (trouble != null) ui.message = trouble else runOnUiThread { ui.livePeer = p.peer; ui.go(Screen.Desktop) } }
            return
        }
        if (i?.action == Calls.OPEN) { ui.tab(Screen.Live); ui.go(Screen.Camera); setIntent(Intent(this, MainActivity::class.java)); return }
        if (i?.action == Updater.OPEN) { ui.tab(Screen.Start); update(); setIntent(Intent(this, MainActivity::class.java)); return }
        if (i?.action == Automation.OPEN) { ui.tab(Screen.Rules); setIntent(Intent(this, MainActivity::class.java)); return }
        if (i?.action == "pl.syncphone.NAZYWO") { ui.tab(Screen.Live); setIntent(Intent(this, MainActivity::class.java)); return }
        val text = i?.takeIf { it.action == Intent.ACTION_SEND }?.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.trim() ?: return
        // Każda aplikacja może wysłać taki tekst, więc zawsze pytamy.
        val invite = Invite.parse(text) ?: return
        ui.confirm = Ui.Confirm(tr("Połączyć z ${invite.name.take(40)}?", "Connect to ${invite.name.take(40)}?"), if (invite.folder == null) tr("To urządzenie będzie traktowane jak Twoje własne. Połącz tylko, jeśli kod pochodzi od Ciebie.", "This device will be treated as your own. Connect only if the code came from you.") else tr("To zaproszenie do wspólnego folderu.", "This is an invitation to a shared folder."), tr("Połącz", "Connect")) { ui.run { ui.node.joinByCode(text) } }
        setIntent(Intent(this, MainActivity::class.java))
    }

    @SuppressLint("BatteryLife")
    @Composable
    private fun Welcome() = Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp), Arrangement.spacedBy(20.dp)) {
        Logo(); Spacer(Modifier.height(20.dp))
        H1(tr("Twoje pliki na telefonie i komputerze", "Your files on your phone and computer"), 34.sp)
        Mut(tr("SyncPhone kopiuje foldery bezpośrednio między Twoimi urządzeniami w domowej sieci. Nic nie trafia do internetu.", "SyncPhone copies folders directly between your devices on your home network. Nothing goes to the internet."), 17.sp)
        Spacer(Modifier.height(8.dp))
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { H2(tr("Dostęp do plików", "File access")); Mut(tr("Android otworzy ustawienia. Włącz tam „Zezwalaj na zarządzanie wszystkimi plikami” i wróć tutaj.", "Android will open settings. Turn on “Allow access to manage all files” there and come back.")) }
        Pill(tr("Zezwól na dostęp do plików", "Allow file access"), {
            try { startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:$packageName"))) } catch (_: ActivityNotFoundException) { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
        }, Modifier.fillMaxWidth(), Ic.Folder, big = true)
        if (!awake) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { H2(tr("Praca w tle", "Background work")); Mut(tr("Bez tej zgody system może opóźniać kopiowanie, gdy telefon leży nieużywany.", "Without this permission, the system may delay copying while the phone is idle.")) }
            Pill(tr("Pozwól działać w tle", "Allow background work"), { try { startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))) } catch (_: ActivityNotFoundException) {} }, Modifier.fillMaxWidth(), Ic.Sync, Tone.Card, big = true)
        }
    }
}
