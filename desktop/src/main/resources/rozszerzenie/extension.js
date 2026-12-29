// Pozwala SyncPhone nacisnąć przycisk powiadomienia, które pokazuje GNOME. Samo niczego nie odczytuje ani nie wysyła.
// Działa też przy zablokowanym ekranie, bo wtedy telefon przydaje się najbardziej.
import Gio from 'gi://Gio';
import * as Main from 'resource:///org/gnome/shell/ui/main.js';
import {Extension} from 'resource:///org/gnome/shell/extensions/extension.js';

const IFACE = `<node><interface name="pl.syncphone.Przyciski"><method name="Press">
  <arg type="s" direction="in" name="app"/><arg type="s" direction="in" name="id"/>
  <arg type="i" direction="in" name="act"/><arg type="s" direction="in" name="label"/>
  <arg type="b" direction="out" name="done"/></method></interface></node>`;

export default class SyncPhoneExtension extends Extension {
    enable() {
        this._dbus = Gio.DBusExportedObject.wrapJSObject(IFACE, this);
        this._dbus.export(Gio.DBus.session, '/pl/syncphone/Przyciski');
        this._name = Gio.DBus.session.own_name('pl.syncphone.Przyciski', Gio.BusNameOwnerFlags.NONE, null, null);
    }

    disable() {
        Gio.DBus.session.unown_name(this._name);
        this._dbus.unexport();
        this._dbus = null;
    }

    /** Puste app oznacza zwykłe powiadomienie pulpitu, a act równe -1 stuknięcie w samo powiadomienie. */
    Press(app, id, act, label) {
        const all = Main.notificationDaemon;
        const note = app
            ? all._gtkNotificationDaemon._sources[app]?._notifications[id]
            : all._fdoNotificationDaemon._notifications.get(Number(id));
        if (!note)
            return false;
        if (act < 0) {
            note.activate();
            return true;
        }
        // Program mógł w tym czasie podmienić przyciski, dlatego napis musi się zgadzać.
        const button = note.actions[act];
        if (button?.label !== label)
            return false;
        button.activate();
        return true;
    }
}
