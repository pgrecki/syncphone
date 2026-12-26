package pl.syncphone.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.util.Locale

/** Język programu: wybrany przez użytkownika, a bez wyboru taki jak w urządzeniu. Gdy go nie mamy, angielski. */
object Lang {
    const val SYSTEM = ""
    const val POLISH = "pl"
    const val ENGLISH = "en"

    private val state = MutableStateFlow(SYSTEM)
    /** Wybór użytkownika; [SYSTEM] oznacza język urządzenia. */
    val choice: StateFlow<String> = state.asStateFlow()
    /** Interfejs podstawia tu odczyt, który sam odświeża ekran po zmianie języka. */
    @Volatile var read: () -> String = { state.value }
    @Volatile private var file: File? = null

    /** Wybór leży w osobnym pliku, bo napisy są potrzebne, zanim wczytają się ustawienia, także w menu plików. */
    fun load(dir: File) {
        val f = File(dir, "jezyk"); file = f
        state.value = try { known(f.readText().trim()) } catch (_: java.io.IOException) { SYSTEM }
    }
    fun choose(v: String) {
        val now = known(v)
        file?.let { f -> try { f.parentFile?.mkdirs(); f.writeText(now) } catch (_: java.io.IOException) {} }
        state.value = now
    }
    private fun known(v: String) = if (v == POLISH || v == ENGLISH) v else SYSTEM

    /** Kod języka, w którym program teraz mówi. */
    val code: String get() = read().ifEmpty { if (Locale.getDefault(Locale.Category.DISPLAY).language == POLISH) POLISH else ENGLISH }
    val polish get() = code == POLISH
    /** Zapis liczb i dat w języku programu. */
    val locale: Locale get() = if (polish) Locale("pl") else Locale.UK
}

/** Ten sam napis po polsku i po angielsku. */
fun tr(pl: String, en: String): String = if (Lang.polish) pl else en
