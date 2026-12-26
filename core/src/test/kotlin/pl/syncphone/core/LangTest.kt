package pl.syncphone.core

import org.junit.jupiter.api.parallel.Isolated
import java.io.File
import java.util.Locale
import kotlin.test.*

/** Język jest wspólny dla całego programu, więc te testy nie mogą iść obok innych. */
@Isolated
class LangTest {
    private val before = Locale.getDefault()
    private val dir = java.nio.file.Files.createTempDirectory("jezyk").toFile()
    @AfterTest fun tidy() { Locale.setDefault(before); Lang.choose(Lang.SYSTEM); dir.deleteRecursively() }

    @Test fun `bez wyboru jest język urządzenia, a nieznany daje angielski`() {
        Lang.load(dir)
        for ((device, want) in listOf("pl-PL" to "Folder", "en-US" to "Folder EN", "de-DE" to "Folder EN", "uk-UA" to "Folder EN")) {
            Locale.setDefault(Locale.forLanguageTag(device)); assertEquals(want, tr("Folder", "Folder EN"), device)
        }
    }

    @Test fun `wybór wygrywa z językiem urządzenia i przeżywa ponowne uruchomienie`() {
        Locale.setDefault(Locale.forLanguageTag("pl-PL")); Lang.load(dir)
        Lang.choose(Lang.ENGLISH); assertFalse(Lang.polish)
        Lang.load(File(dir, "gdzie indziej")); assertTrue(Lang.polish)
        Lang.load(dir); assertFalse(Lang.polish)
        Lang.choose(Lang.SYSTEM); assertTrue(Lang.polish); Lang.load(dir); assertEquals(Lang.SYSTEM, Lang.choice.value)
        File(dir, "jezyk").writeText("xx"); Lang.load(dir); assertEquals(Lang.SYSTEM, Lang.choice.value)
    }

    @Test fun `odmiana i zdania reguł`() {
        Lang.load(dir); Lang.choose(Lang.ENGLISH)
        assertEquals("1 new file", Node.plural(1, "nowy plik", "nowe pliki", "nowych plików", "new file", "new files"))
        assertEquals("3 new files", Node.plural(3, "nowy plik", "nowe pliki", "nowych plików", "new file", "new files"))
        assertEquals("At 7:05, lock the laptop.", Automat.text(Rule("r", gdy = When.TIME, then = Then.LOCK, at = 425)))
        assertEquals("When I connect headphones to my phone, play the laptop's sound in them.", Automat.text(Rule("r", gdy = When.HEADPHONES, then = Then.SOUND)))
        Lang.choose(Lang.POLISH)
        assertEquals("O 7:05 zablokuj laptop.", Automat.text(Rule("r", gdy = When.TIME, then = Then.LOCK, at = 425)))
        assertEquals("22 nowe pliki", Node.plural(22, "nowy plik", "nowe pliki", "nowych plików", "new file", "new files"))
    }
}
