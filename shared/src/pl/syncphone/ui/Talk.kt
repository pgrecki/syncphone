package pl.syncphone.ui

import kotlinx.coroutines.flow.StateFlow

// Rozmowy telefoniczne prowadzone na komputerze. Telefon widzi go wtedy tak, jak zestaw głośnomówiący w samochodzie.

/** Co dzieje się z połączeniem Bluetooth; pierwsze pozycje mówią, czego brakuje w systemie. */
enum class TalkPhase { CHECKING, OLD, NO_SOUND, NO_BLUETOOTH, NO_PHONE, OFF, CONNECTING, AWAY, ON }
enum class TalkStep { INCOMING, WAITING, DIALING, ACTIVE, HELD;
    val rings get() = this == INCOMING || this == WAITING }

data class TalkPhone(val address: String, val name: String)
/** [since] to chwila odebrania, 0 przed nią. */
data class TalkCall(val id: String, val number: String, val name: String?, val step: TalkStep, val since: Long = 0)
data class TalkState(
    val phase: TalkPhase = TalkPhase.CHECKING,
    /** Wersja PipeWire, gdy jest za stara; null, gdy dźwiękiem zajmuje się inny program. */
    val version: String? = null,
    /** Telefony sparowane z komputerem przez Bluetooth. */
    val phones: List<TalkPhone> = emptyList(),
    val phone: TalkPhone? = null,
    val calls: List<TalkCall> = emptyList(),
    /** Rozmowę słychać na komputerze, a nie w telefonie. */
    val here: Boolean = false,
    val muted: Boolean = false,
) {
    val rings get() = calls.find { it.step.rings }
    /** Rozmowa, która trwa albo się zaczyna. */
    val now get() = calls.find { it.step == TalkStep.ACTIVE } ?: calls.find { it.step == TalkStep.DIALING } ?: calls.find { it.step == TalkStep.HELD }
    val held get() = calls.find { it.step == TalkStep.HELD }?.takeIf { it != now }
}

/** Funkcje zgłaszają kłopot przez [pl.syncphone.core.SyncException] i czekają na telefon, więc nie wolno ich wołać z wątku okna. */
interface Talk {
    val flow: StateFlow<TalkState>
    /** Ktoś patrzy na ekran rozmów, więc sprawdzaj częściej. */
    fun watch(on: Boolean)
    /** Wybiera telefon; null wyłącza rozmowy na tym komputerze. */
    fun use(phone: TalkPhone?)
    fun answer(c: TalkCall)
    fun end(c: TalkCall)
    /** Zamienia rozmowę trwającą z zawieszoną. */
    fun swap()
    fun dial(number: String)
    fun tone(key: Char)
    fun mute(on: Boolean)
    /** Przenosi trwającą rozmowę na komputer albo z powrotem do telefonu. */
    fun move(here: Boolean)
    /** Ustawienia Bluetooth tego systemu. */
    fun settings()
}
