# Pozycje „Wyślij na telefon” i „Synchronizuj z telefonem” w menu plików (GNOME). Ten sam plik działa też w Caja.
import os
import shutil
import subprocess
import time

from gi.repository import Gio, GLib, GObject

if "caja" in os.path.basename(open("/proc/self/comm").read().strip()):
    from gi.repository import Caja as Files
else:
    from gi.repository import Nautilus as Files


def polski():
    # Najpierw wybór z ustawień programu, potem język systemu. Gdy go nie mamy, angielski.
    dane = os.environ.get("SYNCPHONE_DATA") or os.path.join(GLib.get_user_data_dir(), "syncphone")
    try:
        with open(os.path.join(dane, "jezyk")) as f:
            wybor = f.read().strip()
    except OSError:
        wybor = ""
    jezyk = wybor if wybor in ("pl", "en") else next((x for x in GLib.get_language_names()), "")
    return jezyk.startswith("pl")


def tr(pl, en):
    return pl if polski() else en


PROGRAMY = ["/opt/syncphone/bin/syncphone", os.path.expanduser("~/.local/opt/syncphone/bin/syncphone")]


def call(method, args, timeout):
    bus = Gio.bus_get_sync(Gio.BusType.SESSION, None)
    return bus.call_sync("pl.syncphone.SyncPhone", "/pl/syncphone/App", "pl.syncphone.App", method, args, None,
                         Gio.DBusCallFlags.NO_AUTO_START, timeout, None).unpack()


class SyncPhoneMenu(GObject.GObject, Files.MenuProvider):
    def __init__(self):
        super().__init__()
        self.phones, self.checked = [], 0

    def devices(self):
        # Menu nie może czekać na program, więc pytamy krótko i nie częściej niż co kilka sekund.
        if time.monotonic() - self.checked > 3:
            try:
                self.phones = [x.split("\t") for x in call("Devices", None, 200)[0]]
            except GLib.Error:
                self.phones = []
            self.checked = time.monotonic()
        return self.phones

    def run(self, method, paths, args, option):
        try:
            call(method, args, 2000)
        except GLib.Error:
            program = next((p for p in PROGRAMY if os.path.exists(p)), shutil.which("syncphone"))
            if program:
                subprocess.Popen([program, option] + paths, start_new_session=True)

    def send(self, _item, paths, device):
        self.run("Send", paths, GLib.Variant("(ass)", (paths, device)), "--wyslij")

    def sync(self, _item, paths):
        self.run("Sync", paths, GLib.Variant("(s)", (paths[0],)), "--synchronizuj")

    # Starsze wersje podają okno jako pierwszy argument, nowsze tylko pliki.
    def get_file_items(self, *args):
        files = args[-1]
        paths = [f.get_location().get_path() for f in files]
        if not paths or None in paths:
            return []
        phones, items = self.devices(), []
        if len(phones) > 1:
            top = Files.MenuItem(name="SyncPhone::wyslij", label=tr("Wyślij na telefon", "Send to phone"))
            menu = Files.Menu()
            top.set_submenu(menu)
            for ident, name, online in phones:
                item = Files.MenuItem(name="SyncPhone::wyslij::" + ident[:12], label=name if online == "1" else name + tr(" (poza zasięgiem)", " (offline)"))
                item.connect("activate", self.send, paths, ident)
                menu.append_item(item)
        else:
            top = Files.MenuItem(name="SyncPhone::wyslij", label=tr("Wyślij na ", "Send to ") + (phones[0][1] if phones else tr("telefon", "phone")))
            top.connect("activate", self.send, paths, phones[0][0] if phones else "")
        items.append(top)
        if len(files) == 1 and files[0].is_directory():
            item = Files.MenuItem(name="SyncPhone::synchronizuj", label=tr("Synchronizuj z telefonem…", "Sync with phone…"))
            item.connect("activate", self.sync, paths)
            items.append(item)
        return items

    def get_background_items(self, *args):
        return []
