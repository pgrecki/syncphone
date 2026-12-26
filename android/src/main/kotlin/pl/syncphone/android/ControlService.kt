package pl.syncphone.android

import pl.syncphone.core.tr
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Path
import android.graphics.Point
import android.graphics.PointF
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.Display
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.inputmethod.EditorInfo
import pl.syncphone.core.Live
import pl.syncphone.core.LiveMsg

/** Sterowanie z laptopa: kto może i czy teraz. Wszystko w głównym wątku. */
object LiveControl {
    const val HELP = "pl.syncphone.STEROWANIE"
    internal var service: ControlService? = null
    /** Przy pokazywaniu jednej aplikacji położenie myszy nie pasuje do ekranu. */
    var whole = true
    val ready get() = service != null
    private val memo get() = LivePhone.app.getSharedPreferences("nazywo", Context.MODE_PRIVATE)
    private val on get() = ready && whole && memo.getBoolean("sterowanie", true)

    fun tell(l: Live) = l.reportControl(ready && whole, on, BuildConfig.FULL)

    fun set(v: Boolean, remote: Boolean) {
        if (!BuildConfig.FULL) return
        memo.edit().putBoolean("sterowanie", v).apply(); LivePhone.tellControl()
        if (!v || ready) return
        val c = LivePhone.app; val i = Intent(c, AskActivity::class.java).setAction(HELP).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (remote && !Hub.visible) c.getSystemService(NotificationManager::class.java).notify(LivePhone.ASK, Notification.Builder(c, LivePhone.ASKS).setSmallIcon(R.drawable.ic_stat).setContentTitle(tr("Włącz sterowanie z laptopa", "Turn on control from the laptop")).setContentText(tr("Stuknij, żeby zobaczyć, jak to zrobić", "Tap to see how"))
            .setAutoCancel(true).setContentIntent(PendingIntent.getActivity(c, 10, i, PendingIntent.FLAG_IMMUTABLE)).build())
        else c.startActivity(i)
    }

    fun act(m: LiveMsg) { if (on) service?.act(m) }
}

/** Zamienia mysz i klawiaturę laptopa na dotyk i pisanie w telefonie. */
class ControlService : AccessibilityService() {
    override fun onAccessibilityEvent(e: AccessibilityEvent?) {}
    override fun onInterrupt() {}
    override fun onServiceConnected() {
        if (Build.VERSION.SDK_INT >= 33) serviceInfo = serviceInfo.apply { flags = flags or AccessibilityServiceInfo.FLAG_INPUT_METHOD_EDITOR }
        LiveControl.service = this; LivePhone.tellControl()
    }
    override fun onUnbind(i: Intent?): Boolean { gone(); return super.onUnbind(i) }
    override fun onDestroy() { gone(); super.onDestroy() }
    private fun gone() { if (LiveControl.service === this) { LiveControl.service = null; LivePhone.tellControl() } }

    fun act(m: LiveMsg) { when (m.t) {
        "touch" -> touch(m.k, at(m))
        "wheel" -> wheel(m.k, at(m))
        "nav" -> performGlobalAction(when (m.k) { 0 -> GLOBAL_ACTION_BACK; 1 -> GLOBAL_ACTION_HOME; else -> GLOBAL_ACTION_RECENTS })
        "text" -> m.s?.let(::type)
        "press" -> press(m.k)
    } }

    private fun at(m: LiveMsg): PointF {
        val s = Point(); @Suppress("DEPRECATION") getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealSize(s)
        return PointF(m.x.coerceIn(0f, 1f) * (s.x - 1), m.y.coerceIn(0f, 1f) * (s.y - 1))
    }

    // ---- dotyk: krótkie odcinki doklejane jeden do drugiego, dopóki trwa naciśnięcie ----
    private var stroke: GestureDescription.StrokeDescription? = null
    private var spot = PointF()
    private val road = ArrayDeque<PointF>()
    private var held = false
    private var playing = false
    private var pending: (() -> Unit)? = null

    private fun touch(k: Int, p: PointF) {
        draft = null
        when (k) {
            0 -> { if (held || playing) { held = false; pending = { touch(0, p); if (upEarly) touch(2, p) }; upEarly = false; return }; held = true; stroke = null; spot = p; road.clear(); step() }
            1 -> if (held) road += p
            2 -> if (held) { road += p; held = false; if (!playing) step() } else upEarly = true
        }
    }
    private var upEarly = false

    private fun step() {
        val path = Path().apply { moveTo(spot.x, spot.y) }
        val old = stroke; val go = held
        if (road.isEmpty()) path.lineTo(spot.x, spot.y) else { for (q in road) path.lineTo(q.x, q.y); spot = road.last(); road.clear() }
        val s = if (old == null) GestureDescription.StrokeDescription(path, 0, FIRST, true) else old.continueStroke(path, 0, NEXT, go)
        stroke = s; playing = true
        val ok = dispatchGesture(GestureDescription.Builder().addStroke(s).build(), object : GestureResultCallback() {
            override fun onCompleted(g: GestureDescription?) { if (old == null || go) step() else done() }
            // Dotknięcie palcem ma pierwszeństwo przed myszą.
            override fun onCancelled(g: GestureDescription?) { held = false; done() }
        }, null)
        if (!ok) { held = false; done() }
    }
    private fun done() { playing = false; stroke = null; road.clear(); val f = pending; pending = null; if (f != null) f() else roll() }

    // ---- kółko: jeden ruch palca na uzbieraną odległość ----
    private var wheelSum = 0f
    private var wheelAt = PointF()
    private var wheelLast = 0L

    private fun wheel(k: Int, p: PointF) {
        if (k * wheelSum < 0) wheelSum = 0f
        wheelSum += k; wheelAt = p; wheelLast = SystemClock.uptimeMillis(); if (!playing) roll()
    }
    private fun roll() {
        if (wheelSum == 0f || held) return
        val s = Point(); @Suppress("DEPRECATION") getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealSize(s)
        val d = -wheelSum * resources.displayMetrics.density * 1.1f; wheelSum = 0f
        // Ruch musi się zmieścić na ekranie, z dala od krawędzi z gestami systemu.
        val low = s.y * .08f; val high = s.y * .92f
        val y = wheelAt.y.coerceIn(low, high).let { if (d > 0) minOf(it, high - minOf(d, high - low)) else maxOf(it, low + minOf(-d, high - low)) }
        val path = Path().apply { moveTo(wheelAt.x, y); lineTo(wheelAt.x, (y + d).coerceIn(low, high)) }
        playing = true
        if (!dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 110)).build(), object : GestureResultCallback() {
            override fun onCompleted(g: GestureDescription?) = done()
            override fun onCancelled(g: GestureDescription?) = done()
        }, null)) playing = false
    }

    // ---- pisanie ----
    private fun field(): AccessibilityNodeInfo? = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable }

    private fun type(t: String) {
        if (Build.VERSION.SDK_INT >= 33) inputMethod?.currentInputConnection?.let { it.commitText(t, 1, null); return }
        edit { s, a, b -> s.replaceRange(a, b, t) to a + t.length }
    }

    /** Ostatnia zmiana; pole pokazuje ją z opóźnieniem, a kolejna litera nie może zgubić poprzedniej. */
    private class Draft(val node: AccessibilityNodeInfo, val text: String, val cursor: Int, val at: Long)
    private var draft: Draft? = null

    /** Dla starszych Androidów i pól bez połączenia z klawiaturą. */
    private fun edit(f: (String, Int, Int) -> Pair<String, Int>) {
        val n = field() ?: return
        val now = SystemClock.uptimeMillis(); val d = draft?.takeIf { it.node == n && now - it.at < 1500 }
        val old = d?.text ?: if (n.isShowingHintText) "" else n.text?.toString() ?: ""
        val a = d?.cursor ?: n.textSelectionStart.let { if (it in 0..old.length) it else old.length }; val b = d?.cursor ?: n.textSelectionEnd.let { if (it in 0..old.length) it else a }
        val (new, cursor) = f(old, minOf(a, b), maxOf(a, b))
        draft = Draft(n, new, cursor, now)
        n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, new) })
        select(n, cursor)
    }
    private fun select(n: AccessibilityNodeInfo, at: Int) = n.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, Bundle().apply { putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, at); putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, at) })

    private fun press(k: Int) {
        // Laptop przysyła tylko klawisze edycji; innych nie przyjmujemy.
        if (k !in KEYS) return
        if (k != KeyEvent.KEYCODE_DEL && k != KeyEvent.KEYCODE_FORWARD_DEL) draft = null
        if (Build.VERSION.SDK_INT >= 33) {
            val c = inputMethod?.currentInputConnection; val e = inputMethod?.currentInputEditorInfo
            if (c != null) {
                if (k == KeyEvent.KEYCODE_ENTER && e != null) {
                    val action = e.imeOptions and EditorInfo.IME_MASK_ACTION
                    if (e.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION == 0 && action != EditorInfo.IME_ACTION_NONE && action != EditorInfo.IME_ACTION_UNSPECIFIED) { c.performEditorAction(action); return }
                }
                val now = SystemClock.uptimeMillis()
                c.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, k, 0)); c.sendKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, k, 0)); return
            }
            when (k) { KeyEvent.KEYCODE_DPAD_UP -> GLOBAL_ACTION_DPAD_UP; KeyEvent.KEYCODE_DPAD_DOWN -> GLOBAL_ACTION_DPAD_DOWN; KeyEvent.KEYCODE_DPAD_LEFT -> GLOBAL_ACTION_DPAD_LEFT; KeyEvent.KEYCODE_DPAD_RIGHT -> GLOBAL_ACTION_DPAD_RIGHT; KeyEvent.KEYCODE_ENTER -> GLOBAL_ACTION_DPAD_CENTER; else -> null }?.let { performGlobalAction(it) }
            return
        }
        when (k) {
            KeyEvent.KEYCODE_DEL -> edit { s, a, b -> if (a != b) s.removeRange(a, b) to a else if (a == 0) s to 0 else s.offsetByCodePoints(a, -1).let { s.removeRange(it, a) to it } }
            KeyEvent.KEYCODE_FORWARD_DEL -> edit { s, a, b -> if (a != b) s.removeRange(a, b) to a else if (a == s.length) s to a else s.removeRange(a, s.offsetByCodePoints(a, 1)) to a }
            KeyEvent.KEYCODE_ENTER -> field()?.let { if (it.isMultiLine) type("\n") else it.performAction(AccessibilityAction.ACTION_IME_ENTER.id) }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> field()?.let { n -> val len = n.text?.length ?: 0; select(n, (n.textSelectionStart + if (k == KeyEvent.KEYCODE_DPAD_LEFT) -1 else 1).coerceIn(0, len)) }
            KeyEvent.KEYCODE_MOVE_HOME -> field()?.let { select(it, 0) }
            KeyEvent.KEYCODE_MOVE_END -> field()?.let { select(it, it.text?.length ?: 0) }
        }
    }

    private companion object {
        const val FIRST = 20L
        const val NEXT = 16L
        val KEYS = setOf(KeyEvent.KEYCODE_DEL, KeyEvent.KEYCODE_FORWARD_DEL, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_TAB, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_MOVE_HOME, KeyEvent.KEYCODE_MOVE_END, KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_PAGE_DOWN)
    }
}
