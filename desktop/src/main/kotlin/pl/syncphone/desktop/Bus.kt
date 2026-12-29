package pl.syncphone.desktop

import pl.syncphone.core.tr
import org.freedesktop.dbus.DBusPath
import org.freedesktop.dbus.Struct
import org.freedesktop.dbus.Tuple
import org.freedesktop.dbus.annotations.DBusInterfaceName
import org.freedesktop.dbus.annotations.Position
import org.freedesktop.dbus.connections.impl.DBusConnection
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder
import org.freedesktop.dbus.interfaces.DBus
import org.freedesktop.dbus.interfaces.DBusInterface
import org.freedesktop.dbus.interfaces.Properties
import org.freedesktop.dbus.messages.DBusSignal
import org.freedesktop.dbus.types.UInt32
import org.freedesktop.dbus.types.UInt64
import org.freedesktop.dbus.types.Variant
import java.awt.image.BufferedImage
import java.util.concurrent.CompletableFuture

// Interfejsy pulpitu: ikona przy zegarze, menu, powiadomienia, wybór plików i tryb ciemny.

@DBusInterfaceName("org.kde.StatusNotifierWatcher")
interface Watcher : DBusInterface { fun RegisterStatusNotifierItem(service: String) }

@DBusInterfaceName("org.kde.StatusNotifierItem")
interface NotifierItem : DBusInterface {
    fun Activate(x: Int, y: Int)
    fun SecondaryActivate(x: Int, y: Int)
    fun ContextMenu(x: Int, y: Int)
    fun Scroll(delta: Int, orientation: String)
    class NewIcon(path: String) : DBusSignal(path)
    class NewToolTip(path: String) : DBusSignal(path)
}

class Pixmap(@field:Position(0) val width: Int, @field:Position(1) val height: Int, @field:Position(2) val data: ByteArray) : Struct()
class ToolTip(@field:Position(0) val icon: String, @field:Position(1) val pixmap: Array<Pixmap>, @field:Position(2) val title: String, @field:Position(3) val text: String) : Struct()

class MenuNode(@field:Position(0) val id: Int, @field:Position(1) val props: @JvmSuppressWildcards Map<String, Variant<*>>, @field:Position(2) val children: @JvmSuppressWildcards List<Variant<*>>) : Struct()
class MenuProps(@field:Position(0) val id: Int, @field:Position(1) val props: @JvmSuppressWildcards Map<String, Variant<*>>) : Struct()
class MenuEvent(@field:Position(0) val id: Int, @field:Position(1) val event: String, @field:Position(2) val data: Variant<*>, @field:Position(3) val time: UInt32) : Struct()
class LayoutReply<A, B>(@field:Position(0) val revision: A, @field:Position(1) val layout: B) : Tuple()
class ShowReply<A, B>(@field:Position(0) val updates: A, @field:Position(1) val errors: B) : Tuple()

@DBusInterfaceName("com.canonical.dbusmenu")
interface DbusMenu : DBusInterface {
    fun GetLayout(parentId: Int, depth: Int, names: List<String>): LayoutReply<UInt32, MenuNode>
    fun GetGroupProperties(ids: @JvmSuppressWildcards List<Int>, names: List<String>): List<MenuProps>
    fun GetProperty(id: Int, name: String): Variant<*>
    fun Event(id: Int, event: String, data: Variant<*>, time: UInt32)
    fun EventGroup(events: @JvmSuppressWildcards List<MenuEvent>): List<Int>
    fun AboutToShow(id: Int): Boolean
    fun AboutToShowGroup(ids: @JvmSuppressWildcards List<Int>): ShowReply<List<Int>, List<Int>>
    class LayoutUpdated(path: String, val revision: UInt32, val parent: Int) : DBusSignal(path, revision, parent)
}

@DBusInterfaceName("org.freedesktop.Notifications")
interface Notifications : DBusInterface {
    fun Notify(app: String, replaces: UInt32, icon: String, title: String, body: String, actions: List<String>, hints: @JvmSuppressWildcards Map<String, Variant<*>>, timeout: Int): UInt32
    fun CloseNotification(id: UInt32)
    class ActionInvoked(path: String, val id: UInt32, val action: String) : DBusSignal(path, id, action)
    class NotificationClosed(path: String, val id: UInt32, val reason: UInt32) : DBusSignal(path, id, reason)
}

@DBusInterfaceName("org.freedesktop.portal.Settings")
interface PortalSettings : DBusInterface {
    fun Read(namespace: String, key: String): Variant<*>
    class SettingChanged(path: String, val namespace: String, val key: String, val value: Variant<*>) : DBusSignal(path, namespace, key, value)
}

@DBusInterfaceName("org.freedesktop.portal.FileChooser")
interface PortalFiles : DBusInterface { fun OpenFile(parent: String, title: String, options: @JvmSuppressWildcards Map<String, Variant<*>>): DBusPath }

@DBusInterfaceName("org.freedesktop.portal.Request")
interface PortalRequest : DBusInterface {
    class Response(path: String, val code: UInt32, val results: @JvmSuppressWildcards Map<String, Variant<*>>) : DBusSignal(path, code, results)
}

@DBusInterfaceName("org.freedesktop.portal.RemoteDesktop")
interface PortalRemote : DBusInterface {
    fun CreateSession(options: @JvmSuppressWildcards Map<String, Variant<*>>): DBusPath
    fun SelectDevices(session: DBusPath, options: @JvmSuppressWildcards Map<String, Variant<*>>): DBusPath
    fun Start(session: DBusPath, parent: String, options: @JvmSuppressWildcards Map<String, Variant<*>>): DBusPath
    fun NotifyPointerMotion(session: DBusPath, options: @JvmSuppressWildcards Map<String, Variant<*>>, x: Double, y: Double)
    fun NotifyPointerMotionAbsolute(session: DBusPath, options: @JvmSuppressWildcards Map<String, Variant<*>>, stream: UInt32, x: Double, y: Double)
    fun NotifyPointerButton(session: DBusPath, options: @JvmSuppressWildcards Map<String, Variant<*>>, button: Int, state: UInt32)
    fun NotifyPointerAxis(session: DBusPath, options: @JvmSuppressWildcards Map<String, Variant<*>>, x: Double, y: Double)
    fun NotifyKeyboardKeysym(session: DBusPath, options: @JvmSuppressWildcards Map<String, Variant<*>>, sym: Int, state: UInt32)
}

@DBusInterfaceName("org.freedesktop.portal.ScreenCast")
interface PortalScreen : DBusInterface {
    fun CreateSession(options: @JvmSuppressWildcards Map<String, Variant<*>>): DBusPath
    fun SelectSources(session: DBusPath, options: @JvmSuppressWildcards Map<String, Variant<*>>): DBusPath
    fun Start(session: DBusPath, parent: String, options: @JvmSuppressWildcards Map<String, Variant<*>>): DBusPath
}

@DBusInterfaceName("org.freedesktop.portal.Session")
interface PortalSession : DBusInterface { fun Close() }

@DBusInterfaceName("org.mpris.MediaPlayer2.Player")
interface MediaPlayer : DBusInterface { fun PlayPause(); fun Pause(); fun Next(); fun Previous() }

@DBusInterfaceName("pl.syncphone.App")
interface AppBus : DBusInterface {
    fun Show()
    /** Moje telefony jako „id⇥nazwa⇥1 lub 0”, gdzie 1 oznacza, że telefon jest w sieci. */
    fun Devices(): List<String>
    /** Pusty device oznacza: jedyny telefon albo zapytaj. */
    fun Send(paths: List<String>, device: String)
    fun Sync(path: String)
}

/** Prośby z menedżera plików i drugiego uruchomienia programu. */
interface Calls { fun show(); fun devices(): List<String>; fun send(paths: List<String>, device: String); fun sync(path: String) }

@DBusInterfaceName("org.gnome.Mutter.IdleMonitor")
interface IdleMonitor : DBusInterface { fun GetIdletime(): UInt64 }

@DBusInterfaceName("org.freedesktop.ScreenSaver")
interface ScreenSaver : DBusInterface { fun GetActive(): Boolean; fun Lock(); fun Inhibit(app: String, reason: String): UInt32; fun UnInhibit(cookie: UInt32) }

@DBusInterfaceName("org.gnome.ScreenSaver")
interface GnomeScreenSaver : DBusInterface { fun GetActive(): Boolean; fun Lock() }

/** KDE: „Nie przeszkadzać” trwa, dopóki trzymamy otrzymany numer. */
@DBusInterfaceName("org.freedesktop.Notifications")
interface PlasmaQuiet : DBusInterface { fun Inhibit(app: String, reason: String, hints: @JvmSuppressWildcards Map<String, Variant<*>>): UInt32; fun UnInhibit(cookie: UInt32) }

@DBusInterfaceName("org.bluez.Adapter1")
interface Adapter : DBusInterface { fun SetDiscoveryFilter(f: @JvmSuppressWildcards Map<String, Variant<*>>); fun StartDiscovery(); fun StopDiscovery() }

/** [key] odróżnia pozycję od innych, gdy jej napis się zmienia. [checked] daje pole wyboru, a [items] podmenu. */
class MenuItem(val label: String, val separator: Boolean = false, val icon: String? = null, val key: String = label, val enabled: Boolean = true, val checked: Boolean? = null, val visible: Boolean = true, val items: List<MenuItem> = emptyList(), val action: () -> Unit = {}) {
    internal fun look(): List<Any?> = listOf(label, separator, icon, key, enabled, checked, visible, items.map { it.look() })
}

/** Połączenie z pulpitem. Każda funkcja działa niezależnie: brak jednej nie psuje pozostałych. */
class Desktop(private val calls: Calls) {
    private fun show() = calls.show()
    internal val bus: DBusConnection? = try { DBusConnectionBuilder.forSessionBus().withShared(false).build() } catch (_: Throwable) { null }
    @Volatile var hasTray = false; private set
    private var menu: List<MenuItem> = emptyList()
    /** Numer pozycji nie zmienia się razem z menu, więc kliknięcie w starsze menu nie uruchomi czegoś innego. */
    private val numbers = HashMap<String, Int>()
    /** Wersja menu, którą panel ostatnio pobrał. Sygnał o zmianie potrafi go ominąć, więc przy otwieraniu porównujemy. */
    @Volatile private var served = -1L
    private var shown: Map<Int, MenuItem> = emptyMap()
    private var kids: Map<Int, List<Int>> = emptyMap()
    private fun put(new: List<MenuItem>): Boolean = synchronized(numbers) {
        val same = new.map { it.look() } == menu.map { it.look() }; menu = new
        val all = LinkedHashMap<Int, MenuItem>(); val under = HashMap<Int, List<Int>>()
        fun walk(l: List<MenuItem>, up: Int, path: String) { under[up] = l.mapIndexed { n, x ->
            val key = path + if (x.separator) "—$n" else x.key
            numbers.getOrPut(key) { numbers.size + 1 }.also { all[it] = x; walk(x.items, it, "$key/") } } }
        walk(new, 0, ""); shown = all; kids = under
        if (!same) revision++
        !same
    }
    private var revision = 1L
    private var active = true
    private var tip = "SyncPhone"

    fun publish(): Boolean {
        val b = bus ?: return true
        return try { b.exportObject("/pl/syncphone/App", object : AppBus {
            override fun Show() = show(); override fun getObjectPath() = "/pl/syncphone/App"
            override fun Devices() = calls.devices()
            override fun Send(paths: List<String>, device: String) = calls.send(paths, device)
            override fun Sync(path: String) = calls.sync(path)
        }); b.requestBusName(NAME); true } catch (_: Exception) { false }
    }
    /** Przekazuje prośbę programowi, który już działa. */
    fun tellOther(f: (AppBus) -> Unit) = try { f(bus!!.getRemoteObject(NAME, "/pl/syncphone/App", AppBus::class.java)); true } catch (_: Exception) { false }

    // ---- ikona przy zegarze ----
    private inner class Item : NotifierItem, Properties {
        override fun getObjectPath() = ITEM
        override fun Activate(x: Int, y: Int) = show()
        override fun SecondaryActivate(x: Int, y: Int) = show()
        override fun ContextMenu(x: Int, y: Int) {}
        override fun Scroll(delta: Int, orientation: String) {}
        private fun all(): Map<String, Variant<*>> = mapOf(
            "Category" to Variant("ApplicationStatus"), "Id" to Variant("syncphone"), "Title" to Variant("SyncPhone"), "Status" to Variant("Active"),
            "WindowId" to Variant(0), "IconName" to Variant(""), "OverlayIconName" to Variant(""), "AttentionIconName" to Variant(""),
            "IconPixmap" to Variant(listOf(22, 32, 48).map { pixmap(trayIcon(it, active)) }.toTypedArray(), "a(iiay)"),
            "ToolTip" to Variant(ToolTip("", emptyArray(), "SyncPhone", tip), "(sa(iiay)ss)"),
            "ItemIsMenu" to Variant(false), "Menu" to Variant(DBusPath(MENU)))
        @Suppress("UNCHECKED_CAST") override fun <A : Any?> Get(iface: String?, name: String?): A = all()[name] as A
        override fun <A : Any?> Set(iface: String?, name: String?, value: A) {}
        override fun GetAll(iface: String?): Map<String, Variant<*>> = all()
    }

    private inner class MenuObject : DbusMenu, Properties {
        override fun getObjectPath() = MENU
        private fun props(i: Int): Map<String, Variant<*>> {
            val x = if (i == 0) return mapOf("children-display" to Variant("submenu")) else shown[i] ?: return emptyMap()
            if (x.separator) return mapOf("type" to Variant("separator"))
            return buildMap {
                put("label", Variant(x.label.replace("_", "__"))); put("enabled", Variant(x.enabled)); put("visible", Variant(x.visible)); x.icon?.let { put("icon-name", Variant(it)) }
                x.checked?.let { put("toggle-type", Variant("checkmark")); put("toggle-state", Variant(if (it) 1 else 0)) }
                if (x.items.isNotEmpty()) put("children-display", Variant("submenu"))
            }
        }
        private fun tree(i: Int, depth: Int): MenuNode = MenuNode(i, props(i), if (depth == 0) emptyList() else kids[i].orEmpty().map { Variant(tree(it, depth - 1), "(ia{sv}av)") })
        override fun GetLayout(parentId: Int, depth: Int, names: List<String>) = synchronized(numbers) { if (parentId == 0) served = revision; LayoutReply(UInt32(revision), tree(parentId, depth)) }
        override fun GetGroupProperties(ids: List<Int>, names: List<String>) = synchronized(numbers) { ids.ifEmpty { listOf(0) + shown.keys }.map { MenuProps(it, props(it)) } }
        override fun GetProperty(id: Int, name: String): Variant<*> = props(id)[name] ?: Variant("")
        override fun Event(id: Int, event: String, data: Variant<*>, time: UInt32) { if (event == "clicked") synchronized(numbers) { shown[id] }?.takeIf { it.enabled }?.action?.invoke() }
        override fun EventGroup(events: List<MenuEvent>): List<Int> { events.forEach { Event(it.id, it.event, it.data, it.time) }; return emptyList() }
        override fun AboutToShow(id: Int) = id == 0 && refresh()
        override fun AboutToShowGroup(ids: List<Int>) = ShowReply<List<Int>, List<Int>>(if (0 in ids && refresh()) listOf(0) else emptyList(), emptyList())
        private fun all(): Map<String, Variant<*>> = mapOf("Version" to Variant(UInt32(3)), "TextDirection" to Variant("ltr"), "Status" to Variant("normal"), "IconThemePath" to Variant(emptyArray<String>(), "as"))
        @Suppress("UNCHECKED_CAST") override fun <A : Any?> Get(iface: String?, name: String?): A = all()[name] as A
        override fun <A : Any?> Set(iface: String?, name: String?, value: A) {}
        override fun GetAll(iface: String?): Map<String, Variant<*>> = all()
    }

    fun startTray(items: List<MenuItem>) {
        put(items)
        val b = bus ?: return
        try {
            b.exportObject(ITEM, Item()); b.exportObject(MENU, MenuObject())
            // Panel może się pojawić później niż my (autostart) albo uruchomić ponownie.
            b.addSigHandler(DBus.NameOwnerChanged::class.java) { s -> if (s.name == WATCHER) { if (s.newOwner.isNotEmpty()) Thread { register() }.start() else hasTray = false } }
            register()
        } catch (_: Exception) {}
    }

    private fun register() {
        hasTray = try { bus!!.getRemoteObject(WATCHER, "/StatusNotifierWatcher", Watcher::class.java).RegisterStatusNotifierItem(bus.uniqueName); true } catch (_: Exception) { false }
    }

    /** Pozycje, które zależą od chwili otwarcia menu, np. od schowka. */
    @Volatile var fresh: (() -> List<MenuItem>)? = null
    private fun refresh(): Boolean {
        val new = fresh?.invoke() ?: return false
        put(new); return served != revision
    }

    fun updateTray(items: List<MenuItem>, active: Boolean, tip: String) {
        val iconChanged = active != this.active; val menuChanged = put(items); val tipChanged = tip != this.tip
        this.active = active; this.tip = tip
        try {
            if (iconChanged) bus?.sendMessage(NotifierItem.NewIcon(ITEM))
            if (tipChanged) bus?.sendMessage(NotifierItem.NewToolTip(ITEM))
            if (menuChanged) bus?.sendMessage(DbusMenu.LayoutUpdated(MENU, UInt32(revision), 0))
        } catch (_: Exception) {}
    }

    // ---- powiadomienia ----
    fun notify(title: String, text: String) { try {
        bus?.getRemoteObject("org.freedesktop.Notifications", "/org/freedesktop/Notifications", Notifications::class.java)
            ?.Notify("SyncPhone", UInt32(0), "syncphone", title, text.replace("&", "&amp;").replace("<", "&lt;"), emptyList(), mapOf("desktop-entry" to Variant("syncphone")), -1)
    } catch (_: Exception) {} }

    /** Powiadomienie z telefonu. Zwraca numer, pod którym pulpit zgłosi naciśnięty przycisk. */
    fun noteShow(replaces: Long, title: String, text: String, actions: List<Pair<String, String>>): Long? = try {
        bus?.getRemoteObject("org.freedesktop.Notifications", "/org/freedesktop/Notifications", Notifications::class.java)
            ?.Notify("SyncPhone", UInt32(replaces), "syncphone", title, text.replace("&", "&amp;").replace("<", "&lt;"), actions.flatMap { listOf(it.first, it.second) }, mapOf("desktop-entry" to Variant("syncphone")), -1)?.toLong()
    } catch (_: Exception) { null }
    fun noteClose(id: Long) { try { bus?.getRemoteObject("org.freedesktop.Notifications", "/org/freedesktop/Notifications", Notifications::class.java)?.CloseNotification(UInt32(id)) } catch (_: Exception) {} }
    fun watchNotes(action: (Long, String) -> Unit, closed: (Long) -> Unit) { try {
        bus?.addSigHandler(Notifications.ActionInvoked::class.java) { action(it.id.toLong(), it.action) }
        bus?.addSigHandler(Notifications.NotificationClosed::class.java) { closed(it.id.toLong()) }
    } catch (_: Exception) {} }

    /** Czy ekran jest zablokowany; null, gdy pulpit tego nie mówi. */
    fun locked(): Boolean? {
        val b = bus
        if (b != null) {
            try { return b.getRemoteObject("org.gnome.ScreenSaver", "/org/gnome/ScreenSaver", GnomeScreenSaver::class.java).GetActive() } catch (_: Exception) {}
            try { return b.getRemoteObject("org.freedesktop.ScreenSaver", "/org/freedesktop/ScreenSaver", ScreenSaver::class.java).GetActive() } catch (_: Exception) {}
        }
        return try {
            val p = ProcessBuilder("sh", "-c", "s=\$(loginctl show-user \"\$(id -u)\" -p Display --value) && loginctl show-session \"\$s\" -p LockedHint --value").redirectError(ProcessBuilder.Redirect.DISCARD).start()
            when (p.inputStream.readBytes().decodeToString().trim()) { "yes" -> true; "no" -> false; else -> null }
        } catch (_: Exception) { null }
    }

    /** Blokuje ekran; false, gdy pulpit tego nie potrafi. */
    fun lock(): Boolean {
        fun shut(): Boolean { repeat(10) { if (locked() == true) return true; Thread.sleep(200) }; return false }
        val b = bus
        if (b != null) try { b.getRemoteObject("org.gnome.ScreenSaver", "/org/gnome/ScreenSaver", GnomeScreenSaver::class.java).Lock(); if (shut()) return true } catch (_: Exception) {}
        try {
            val p = ProcessBuilder("sh", "-c", "s=\$(loginctl show-user \"\$(id -u)\" -p Display --value) && [ -n \"\$s\" ] && loginctl lock-session \"\$s\"").redirectErrorStream(true).start()
            p.inputStream.readBytes(); if (p.waitFor() == 0 && shut()) return true
        } catch (_: java.io.IOException) {}
        if (b != null) try { b.getRemoteObject("org.freedesktop.ScreenSaver", "/org/freedesktop/ScreenSaver", ScreenSaver::class.java).Lock(); if (shut()) return true } catch (_: Exception) {}
        return false
    }

    private var awake: UInt32? = null
    private val busy = HashSet<String>()
    /** Ekran nie gaśnie, dopóki trwa film albo ktoś ogląda ten ekran z telefonu. */
    @Synchronized fun awake(who: String, want: Boolean) {
        if (want) busy += who else busy -= who
        val on = busy.isNotEmpty()
        if (on == (awake != null)) return
        val s = try { bus?.getRemoteObject("org.freedesktop.ScreenSaver", "/org/freedesktop/ScreenSaver", ScreenSaver::class.java) } catch (_: Exception) { null } ?: return
        val old = awake; awake = null
        try { if (on) awake = s.Inhibit("SyncPhone", tr("Trwa film albo podgląd z telefonu", "Playing a video or viewed from the phone")) else s.UnInhibit(old!!) } catch (_: Exception) {}
    }

    // ---- sterowanie i muzyka ----
    internal fun remote() = portal("RemoteDesktop", PortalRemote::class.java)
    internal fun screen() = portal("ScreenCast", PortalScreen::class.java)
    private fun <A : DBusInterface> portal(name: String, type: Class<A>): A? = try {
        val b = bus!!
        // Samo wywołanie nie wystarczy: portal bez tej funkcji odpowiada błędem dopiero później.
        b.getRemoteObject(PORTAL, PORTAL_PATH, Properties::class.java).Get<Any>("org.freedesktop.portal.$name", "version")
        b.getRemoteObject(PORTAL, PORTAL_PATH, type)
    } catch (_: Exception) { null }

    /** Wywołuje portal i czeka na odpowiedź użytkownika: kod oraz wyniki. */
    internal fun request(seconds: Long = 15, call: (HashMap<String, Variant<*>>) -> Unit): Pair<Int, Map<String, Any?>>? {
        val b = bus ?: return null
        val token = "sp" + System.nanoTime()
        val path = "/org/freedesktop/portal/desktop/request/${b.uniqueName.drop(1).replace('.', '_')}/$token"
        val done = CompletableFuture<Pair<Int, Map<String, Any?>>>()
        val h = b.addSigHandler(PortalRequest.Response::class.java) { r -> if (r.path == path) done.complete(r.code.toInt() to r.results.mapValues { it.value.value }) }
        return try { call(hashMapOf("handle_token" to Variant(token))); done.get(seconds, java.util.concurrent.TimeUnit.SECONDS) } catch (_: java.util.concurrent.TimeoutException) { null } finally { h.close() }
    }
    internal fun closeSession(s: DBusPath) { try { bus?.getRemoteObject(PORTAL, s.path, PortalSession::class.java)?.Close() } catch (_: Exception) {} }

    class PlayerInfo(val id: String, val app: String, val title: String, val artist: String, val playing: Boolean, val art: String?)
    internal fun player(id: String): MediaPlayer? = try { bus?.getRemoteObject(id, "/org/mpris/MediaPlayer2", MediaPlayer::class.java) } catch (_: Exception) { null }
    /** Programy, które potrafią grać i coś mają na liście. */
    internal fun players(): List<PlayerInfo> {
        val b = bus ?: return emptyList()
        val names = try { b.getRemoteObject("org.freedesktop.DBus", "/org/freedesktop/DBus", DBus::class.java).ListNames().filter { it.startsWith(MPRIS) && !it.endsWith(".playerctld") }.sorted() } catch (_: Exception) { return emptyList() }
        return names.mapNotNull { n -> try {
            val props = b.getRemoteObject(n, "/org/mpris/MediaPlayer2", Properties::class.java)
            val all = props.GetAll("org.mpris.MediaPlayer2.Player")
            @Suppress("UNCHECKED_CAST") val meta = (all["Metadata"]?.value as? Map<String, Any?>)?.mapValues { (it.value as? Variant<*>)?.value ?: it.value } ?: emptyMap()
            val status = all["PlaybackStatus"]?.value?.toString() ?: "Stopped"
            val title = meta["xesam:title"]?.toString()?.trim() ?: ""
            if (status == "Stopped" || title.isEmpty() && status != "Playing") return@mapNotNull null
            val artist = when (val a = meta["xesam:artist"]) { is Array<*> -> a.filterNotNull().joinToString(); is List<*> -> a.filterNotNull().joinToString(); else -> a?.toString() ?: "" }
            val app = try { props.Get<Any>("org.mpris.MediaPlayer2", "Identity").let { if (it is Variant<*>) it.value else it }.toString() } catch (_: Exception) { n.removePrefix(MPRIS).substringBefore('.') }
            PlayerInfo(n, app.replaceFirstChar { it.uppercase() }.take(60), title.take(200), artist.take(200), status == "Playing", meta["mpris:artUrl"]?.toString()?.takeIf { it.isNotEmpty() })
        } catch (_: Exception) { null } }
    }

    /** Nikt nie pracuje przy komputerze od minuty albo ekran jest zablokowany. Gdy pulpit tego nie mówi, uznajemy, że tak. */
    fun away(): Boolean {
        val b = bus ?: return true
        val locked = locked()
        if (locked == true) return true
        val idle = try { b.getRemoteObject("org.gnome.Mutter.IdleMonitor", "/org/gnome/Mutter/IdleMonitor/Core", IdleMonitor::class.java).GetIdletime().toLong() } catch (_: Exception) { null }
        return idle?.let { it > 60_000 } ?: (locked == null)
    }

    // ---- tryb ciemny ----
    fun watchDark(changed: (Boolean) -> Unit) {
        val b = bus
        fun unwrap(v: Any?): Any? = if (v is Variant<*>) unwrap(v.value) else v
        if (b != null) try {
            val now = unwrap(b.getRemoteObject(PORTAL, PORTAL_PATH, PortalSettings::class.java).Read("org.freedesktop.appearance", "color-scheme"))
            changed((now as Number).toInt() == 1)
            b.addSigHandler(PortalSettings.SettingChanged::class.java) { s -> if (s.namespace == "org.freedesktop.appearance" && s.key == "color-scheme") (unwrap(s.value) as? Number)?.let { changed(it.toInt() == 1) } }
            return
        } catch (_: Exception) {}
        // Pulpit bez portalu: pytamy gsettings.
        Thread { var last: Boolean? = null; while (true) { val d = gsettingsDark(); if (d != last) { last = d; changed(d) }; Thread.sleep(4000) } }.apply { isDaemon = true; start() }
    }
    private fun gsettingsDark(): Boolean {
        fun get(k: String) = try { val p = ProcessBuilder("gsettings", "get", "org.gnome.desktop.interface", k).redirectErrorStream(true).start(); p.inputStream.readBytes().decodeToString().lowercase() } catch (_: Exception) { "" }
        return "prefer-dark" in get("color-scheme") || "dark" in get("gtk-theme")
    }

    // ---- wybór plików ----
    /** Systemowe okno wyboru; null oznacza, że pulpit go nie udostępnia. */
    fun choose(folder: Boolean): List<String>? {
        val b = bus ?: return null
        return try {
            val token = "sp" + System.nanoTime()
            val path = "/org/freedesktop/portal/desktop/request/${b.uniqueName.drop(1).replace('.', '_')}/$token"
            val done = CompletableFuture<List<String>>()
            b.addSigHandler(PortalRequest.Response::class.java) { r -> if (r.path == path) {
                @Suppress("UNCHECKED_CAST") val uris = (r.results["uris"]?.value as? Any)?.let { if (it is Array<*>) it.toList() else it as? List<*> }?.map { it.toString() } ?: emptyList()
                done.complete(if (r.code.toInt() == 0) uris.map { java.nio.file.Paths.get(java.net.URI(it)).toString() } else emptyList()) } }
            val o = HashMap<String, Variant<*>>(); o["handle_token"] = Variant(token); o[if (folder) "directory" else "multiple"] = Variant(true)
            b.getRemoteObject(PORTAL, PORTAL_PATH, PortalFiles::class.java).OpenFile("", if (folder) tr("Wybierz folder", "Choose a folder") else tr("Wybierz pliki", "Choose files"), o)
            done.get()
        } catch (_: Exception) { null }
    }

    fun close() { try { bus?.disconnect() } catch (_: Exception) {} }

    companion object {
        const val NAME = "pl.syncphone.SyncPhone"
        private const val ITEM = "/StatusNotifierItem"; private const val MENU = "/MenuBar"; private const val WATCHER = "org.kde.StatusNotifierWatcher"
        private const val MPRIS = "org.mpris.MediaPlayer2."
        private const val PORTAL = "org.freedesktop.portal.Desktop"; private const val PORTAL_PATH = "/org/freedesktop/portal/desktop"

        fun trayIcon(s: Int, active: Boolean): BufferedImage = BufferedImage(s, s, BufferedImage.TYPE_INT_ARGB).apply {
            createGraphics().run {
                setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON)
                val w = s * .3; val h = s * .78; val y = (s - h) / 2; val gap = s * .09
                fun bar(x: Double, c: Int) { color = java.awt.Color(if (active) c else 0x8f96a1); fill(java.awt.geom.RoundRectangle2D.Double(x, y, w, h, w, w)) }
                bar(s / 2.0 - gap / 2 - w, 0xf0672f); bar(s / 2.0 + gap / 2, 0x5b82ff); dispose()
            }
        }
        private fun pixmap(i: BufferedImage): Pixmap {
            val d = java.nio.ByteBuffer.allocate(i.width * i.height * 4)
            for (y in 0 until i.height) for (x in 0 until i.width) d.putInt(i.getRGB(x, y))
            return Pixmap(i.width, i.height, d.array())
        }
    }
}
