package pl.syncphone.android

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.*
import android.provider.ContactsContract
import android.telecom.TelecomManager
import android.telephony.PhoneNumberUtils
import android.telephony.SmsManager
import android.telephony.TelephonyManager
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import pl.syncphone.core.*
import pl.syncphone.ui.Need

/** Zdarzenia telefonu dla reguł: słuchawki, połączenia, „Nie przeszkadzać” i znak Bluetooth dla laptopa. */
object Automation {
    const val OPEN = "pl.syncphone.REGULY"
    private const val NOTE = 5
    private lateinit var c: Context
    private var node: Node? = null
    private var scope: CoroutineScope? = null
    private val main = Handler(Looper.getMainLooper())
    private val audio get() = c.getSystemService(AudioManager::class.java)
    private val nm get() = c.getSystemService(NotificationManager::class.java)

    private fun can(p: String) = c.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    fun permissions(n: Need): Array<String> = when (n) {
        Need.CALLS -> arrayOf(Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_CALL_LOG, Manifest.permission.READ_CONTACTS, Manifest.permission.ANSWER_PHONE_CALLS, Manifest.permission.SEND_SMS)
        Need.BLUETOOTH -> if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_ADVERTISE) else emptyArray()
        Need.CONTACTS -> arrayOf(Manifest.permission.READ_CONTACTS)
        Need.FOCUS -> emptyArray()
    }
    fun missing(x: Context, r: Rules): List<Need> {
        fun no(p: String) = x.checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED
        val phone = x.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)
        return listOfNotNull(
            Need.CALLS.takeIf { phone && ((r.call || r.needs(When.CALL)) && no(Manifest.permission.READ_PHONE_STATE) || r.call && no(Manifest.permission.READ_CALL_LOG)) },
            Need.FOCUS.takeIf { (r.focus || r.own.any { it.on && it.then == Then.FOCUS }) && !x.getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted },
            Need.BLUETOOTH.takeIf { r.near && permissions(it).any(::no) },
            Need.CONTACTS.takeIf { r.talk && no(Manifest.permission.READ_CONTACTS) })
    }

    @Synchronized fun start(x: Context, n: Node) {
        c = x; node = n; plugged = null
        audio.registerAudioDeviceCallback(devices, main)
        x.registerReceiver(system, IntentFilter().apply { addAction(TelephonyManager.ACTION_PHONE_STATE_CHANGED); addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED); addAction(BluetoothAdapter.ACTION_STATE_CHANGED) })
        n.automat.focusSeen(focused())
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main).also { s -> s.launch {
            n.flow.map { it.config.rules }.distinctUntilChanged().collect { r ->
                beacon(); val lack = missing(x, r)
                // Regułę można włączyć na laptopie, a zgodę daje się tylko tutaj.
                if (lack.isEmpty()) nm.cancel(NOTE)
                else if (!Hub.visible) nm.notify(NOTE, Notification.Builder(x, NEWS).setSmallIcon(R.drawable.ic_stat).setContentTitle(tr("Reguły czekają na Twoją zgodę", "Your rules are waiting for permission")).setContentText(lack.first().text).setAutoCancel(true)
                    .setContentIntent(PendingIntent.getActivity(x, 5, Intent(x, MainActivity::class.java).setAction(OPEN), PendingIntent.FLAG_IMMUTABLE)).build())
            } } }
    }
    @Synchronized fun stop() {
        if (node == null) return
        node = null; scope?.cancel(); audio.unregisterAudioDeviceCallback(devices); c.unregisterReceiver(system); main.removeCallbacksAndMessages(null); quietEnd(); unbeacon()
    }

    // ---- słuchawki ----
    private var plugged: Boolean? = null
    private val HEAD = setOf(AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, 26 /* TYPE_BLE_HEADSET, od Androida 12 */)
    private val devices = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(l: Array<AudioDeviceInfo>) = look()
        override fun onAudioDevicesRemoved(l: Array<AudioDeviceInfo>) = look()
        private fun look() {
            val now = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in HEAD }
            // Pierwsze zgłoszenie opisuje stan zastany, a nie podłączenie.
            if (plugged != null && plugged != now) node?.automat?.happened(When.HEADPHONES, now)
            plugged = now
        }
    }

    private val system = object : BroadcastReceiver() {
        override fun onReceive(x: Context, i: Intent) { when (i.action) {
            TelephonyManager.ACTION_PHONE_STATE_CHANGED -> phone(i)
            NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED -> node?.automat?.let { a -> val on = focused(); scope?.launch(Dispatchers.IO) { a.focusSeen(on) } }
            BluetoothAdapter.ACTION_STATE_CHANGED -> when (i.getIntExtra(BluetoothAdapter.EXTRA_STATE, 0)) {
                BluetoothAdapter.STATE_ON -> beacon()
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> { advertiser = null; sent = null; if (node?.automat?.rules?.near == true) node?.automat?.silent() }
            }
        } }
    }

    // ---- „Nie przeszkadzać” ----
    private fun focused() = nm.currentInterruptionFilter.let { it != NotificationManager.INTERRUPTION_FILTER_ALL && it != NotificationManager.INTERRUPTION_FILTER_UNKNOWN }
    fun focus(on: Boolean): Boolean {
        if (!nm.isNotificationPolicyAccessGranted) return false
        if (focused() == on) return true
        nm.setInterruptionFilter(if (on) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL)
        repeat(10) { if (focused() == on) return true; Thread.sleep(100) }
        // Od Androida 15 aplikacja wyłączy tylko to, co sama włączyła.
        if (!on) Hub.notify(tr("Telefon dalej nie przeszkadza", "The phone is still in Do Not Disturb"), tr("To skupienie włączono w telefonie i tylko tam da się je wyłączyć.", "It was turned on in the phone itself and can only be turned off there."))
        return false
    }

    // ---- połączenia ----
    private var state = CallState.IDLE
    private var number: String? = null
    private var numberAt = 0L
    private var ringer: Int? = null
    private val announce = Runnable { tell() }

    private fun phone(i: Intent) {
        val s = when (i.getStringExtra(TelephonyManager.EXTRA_STATE)) { TelephonyManager.EXTRA_STATE_RINGING -> CallState.RINGING; TelephonyManager.EXTRA_STATE_OFFHOOK -> CallState.ACTIVE; else -> CallState.IDLE }
        @Suppress("DEPRECATION") val n = i.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)?.ifBlank { null }
        main.removeCallbacks(announce)
        if (s == CallState.RINGING) {
            if (state != CallState.RINGING) number = null
            if (n != null) { number = n; numberAt = SystemClock.elapsedRealtime() }
            state = s
            // Android zgłasza dzwonek dwa razy i numer podaje dopiero za drugim.
            if (n != null) tell() else main.postDelayed(announce, 1000)
        } else if (s != state) { state = s; quietEnd(); tell() }
    }
    private fun tell() {
        val s = state; val n = number; val a = node?.automat ?: return
        scope?.launch(Dispatchers.IO) { a.call(PhoneCall(s, n?.let(::name), n != null && can(Manifest.permission.SEND_SMS), can(Manifest.permission.ANSWER_PHONE_CALLS))) }
    }
    /** Nazwa z kontaktów. */
    fun contact(n: String): String? = if (!can(Manifest.permission.READ_CONTACTS)) null else try {
        c.contentResolver.query(Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(n)), arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    } catch (_: RuntimeException) { null }
    private fun name(n: String) = contact(n) ?: PhoneNumberUtils.formatNumber(n, c.resources.configuration.locales[0].country.ifEmpty { "PL" }) ?: n
    /** Kontakty, których nazwa albo numer pasuje do [text]. */
    fun people(text: String): List<Person>? = if (!can(Manifest.permission.READ_CONTACTS)) null else try {
        val f = ContactsContract.CommonDataKinds.Phone.CONTENT_FILTER_URI
        val l = ArrayList<Person>()
        c.contentResolver.query(Uri.withAppendedPath(f, Uri.encode(text)), arrayOf(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER), null, null, ContactsContract.CommonDataKinds.Phone.STARRED + " DESC, " + ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)?.use {
            while (it.moveToNext() && l.size < 60) { val n = it.getString(1) ?: continue; l += Person(it.getString(0) ?: n, n) }
        }
        // Ten sam numer bywa zapisany kilka razy: w telefonie, na karcie i w komunikatorach, raz z +48, a raz bez.
        l.distinctBy { it.name to it.number.filter { x -> x.isDigit() }.takeLast(9) }
    } catch (_: RuntimeException) { null }
    fun quietNow(x: Context): Boolean? = if (!x.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY)) null else x.getSystemService(AudioManager::class.java).ringerMode != AudioManager.RINGER_MODE_NORMAL
    /** Zostaje na stałe, także gdy właśnie trwa rozmowa, więc zapominamy, co miało wrócić po jej końcu. */
    @Synchronized fun setQuiet(x: Context, on: Boolean): Boolean {
        val a = x.getSystemService(AudioManager::class.java)
        ringer = null
        if (quietNow(x) == on) return true
        return try { a.ringerMode = if (on) AudioManager.RINGER_MODE_VIBRATE else AudioManager.RINGER_MODE_NORMAL; quietNow(x) == on } catch (_: SecurityException) { false }
    }
    @Synchronized private fun quiet(): Boolean = try {
        val now = audio.ringerMode
        if (now == AudioManager.RINGER_MODE_NORMAL) { audio.ringerMode = AudioManager.RINGER_MODE_VIBRATE; ringer = now }
        true
    } catch (_: SecurityException) { false }
    @Synchronized private fun quietEnd() { ringer?.let { try { audio.ringerMode = it } catch (_: SecurityException) {} }; ringer = null }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun callAct(what: String, text: String?): Boolean? {
        val rings = state == CallState.RINGING
        return when (what) {
            "wycisz" -> if (!rings) null else quiet()
            "odrzuć" -> if (!rings) null else can(Manifest.permission.ANSWER_PHONE_CALLS) && c.getSystemService(TelecomManager::class.java).endCall()
            "sms" -> {
                // Pisanie trwa dłużej niż dzwonek, więc odpisać można jeszcze przez kilka minut, ale tylko temu, kto dzwonił.
                val to = number?.takeIf { SystemClock.elapsedRealtime() - numberAt < 5 * 60_000 } ?: return null
                if (text.isNullOrBlank() || !can(Manifest.permission.SEND_SMS)) return false
                if (rings && can(Manifest.permission.ANSWER_PHONE_CALLS)) c.getSystemService(TelecomManager::class.java).endCall()
                val sms = if (Build.VERSION.SDK_INT >= 31) c.getSystemService(SmsManager::class.java) else SmsManager.getDefault()
                try { sms.sendMultipartTextMessage(to, null, sms.divideMessage(text), null, null); true } catch (_: Exception) { false }
            }
            else -> false
        }
    }

    // ---- znak dla laptopa ----
    private var advertiser: BluetoothLeAdvertiser? = null
    private var sent: String? = null
    private val adapter get() = c.getSystemService(BluetoothManager::class.java)?.adapter
    @Volatile private var failed = false
    private val result = object : AdvertiseCallback() {
        override fun onStartFailure(code: Int) { if (code != ADVERTISE_FAILED_ALREADY_STARTED) { failed = true; sent = null } }
        override fun onStartSuccess(s: AdvertiseSettings) { failed = false }
    }
    private val again = Runnable { beacon() }

    /** Dlaczego laptop nie usłyszy telefonu. */
    fun trouble(): String? = when { adapter == null -> tr("Ten telefon nie ma Bluetooth", "This phone has no Bluetooth"); adapter?.isEnabled != true -> tr("Włącz Bluetooth w telefonie", "Turn on Bluetooth on the phone"); failed || adapter?.bluetoothLeAdvertiser == null -> tr("Ten telefon nie potrafi nadawać sygnału", "This phone can't broadcast a signal"); else -> null }

    fun beacon() { main.post { refresh() } }
    @SuppressLint("MissingPermission")
    private fun refresh() {
        main.removeCallbacks(again)
        val n = node ?: return; val r = n.config.rules; val key = r.key
        if (!r.near || key == null || permissions(Need.BLUETOOTH).any { !can(it) }) { unbeacon(); return }
        val now = System.currentTimeMillis(); val name = "$key|${Beacon.now(now)}"
        main.postDelayed(again, Beacon.STEP - now % Beacon.STEP + 1000)
        if (name == sent) return
        unbeacon()
        val a = (if (adapter?.isEnabled == true) adapter?.bluetoothLeAdvertiser else null) ?: return
        val settings = AdvertiseSettings.Builder().setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED).setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM).setConnectable(false).setTimeout(0).build()
        val data = AdvertiseData.Builder().setIncludeDeviceName(false).addServiceData(ParcelUuid.fromString(Beacon.UUID), Beacon.token(key, n.id, Beacon.now(now))).build()
        try { a.startAdvertising(settings, data, result); advertiser = a; sent = name } catch (_: RuntimeException) { failed = true }
    }
    @SuppressLint("MissingPermission")
    private fun unbeacon() { try { advertiser?.stopAdvertising(result) } catch (_: RuntimeException) {}; advertiser = null; sent = null }
}
