package pl.syncphone.desktop

import java.io.File
import java.util.concurrent.TimeUnit

/** Wirtualna kamera „SyncPhone”, czyli moduł jądra v4l2loopback z naszą nazwą. */
object VirtualCamera {
    private const val NAME = "SyncPhone"
    fun device(): File? = File(System.getProperty("syncphone.v4l") ?: "/sys/class/video4linux").listFiles()?.firstOrNull { try { File(it, "name").readText().trim() == NAME } catch (_: Exception) { false } }?.let { File("/dev", it.name) }?.takeIf { it.canWrite() }

    /** Pyta o hasło i dodaje moduł. Zwraca opis kłopotu albo null, gdy kamera jest gotowa. */
    fun install(): String? {
        val log = File.createTempFile("syncphone-kamera", ".log")
        val code = try { ProcessBuilder("pkexec", "sh", "-c", SCRIPT).redirectErrorStream(true).redirectOutput(log).start().waitFor() } catch (_: Exception) { return "Brakuje programu pkexec, który pyta o hasło. Zainstaluj pakiet „pkexec” i spróbuj jeszcze raz." }
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        // Prawa do nowego urządzenia pojawiają się chwilę po nim.
        while (code == 0 && device() == null && System.nanoTime() < end) Thread.sleep(100)
        if (code == 0 && device() != null) { log.delete(); return null }
        return when (code) {
            126, 127 -> "Bez hasła nie mogę dodać kamery. Nic się nie zmieniło."
            20 -> "Ten system nie używa programu apt. Zainstaluj pakiet „v4l2loopback” jego menedżerem pakietów i spróbuj jeszcze raz."
            21 -> "Nie udało się pobrać modułu v4l2loopback. Sprawdź internet i spróbuj jeszcze raz. Szczegóły: ${log.path}"
            22 -> "Inny program używa teraz wirtualnej kamery, na przykład OBS. Zamknij go i spróbuj jeszcze raz."
            23 -> "Secure Boot nie wpuścił modułu, bo to nie jest jądro z Ubuntu. W terminalu wpisz „sudo update-secureboot-policy --enroll-key”, uruchom komputer ponownie i na niebieskim ekranie wybierz „Enroll MOK”."
            25 -> "W katalogu /etc/modprobe.d jest już inne ustawienie v4l2loopback. Usuń je i spróbuj jeszcze raz. Szczegóły: ${log.path}"
            0 -> "Kamera jest dodana, ale system nie daje do niej dostępu. Wyloguj się i zaloguj ponownie."
            else -> "Moduł kamery nie ruszył. Uruchom komputer ponownie i spróbuj jeszcze raz. Szczegóły: ${log.path}"
        }
    }

    /** Najpierw gotowy, podpisany moduł z Ubuntu; dopiero bez niego budowanie na miejscu. */
    val SCRIPT = """
        export PATH=/usr/sbin:/usr/bin:/sbin:/bin DEBIAN_FRONTEND=noninteractive
        K=$(uname -r)
        have() { modinfo -k "${'$'}K" v4l2loopback >/dev/null 2>&1; }
        get() { apt-get install -y -o DPkg::Lock::Timeout=120 "$@"; }
        ready() { for p in "linux-main-modules-v4l2loopback-${'$'}K" "linux-modules-extra-${'$'}K"; do apt-cache show "${'$'}p" >/dev/null 2>&1 && get "${'$'}p" && have && return 0; done; return 1; }
        grep -ls '^[[:space:]]*options[[:space:]]*v4l2loopback' /etc/modprobe.d/*.conf | grep -v '/syncphone.conf${'$'}' && exit 25
        if ! have; then
            command -v apt-get || exit 20
            ready || { apt-get update; ready; } || get v4l2loopback-dkms "linux-headers-${'$'}K"
            have || exit 21
            # Po aktualizacji jądra moduł ma przyjść razem z nim.
            . /etc/os-release; H="generic-hwe-${'$'}VERSION_ID"
            if dpkg -s "linux-image-${'$'}H" >/dev/null 2>&1 && apt-cache show "linux-modules-v4l2loopback-${'$'}H" >/dev/null 2>&1; then get "linux-modules-v4l2loopback-${'$'}H"; fi
        fi
        if [ -d /sys/module/v4l2loopback ]; then modprobe -r v4l2loopback || exit 22; fi
        echo 'options v4l2loopback devices=1 exclusive_caps=1 max_buffers=2 card_label="$NAME"' > /etc/modprobe.d/syncphone.conf
        echo v4l2loopback > /etc/modules-load.d/syncphone.conf
        if ! modprobe v4l2loopback; then
            rm -f /etc/modules-load.d/syncphone.conf
            mokutil --sb-state 2>/dev/null | grep -q enabled && exit 23
            exit 24
        fi
        udevadm settle -t 5
        exit 0
    """.trimIndent()
}
