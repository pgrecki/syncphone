package pl.syncphone.desktop

import java.io.File
import kotlin.test.*

class FilmTest {
    private val film = File(FilmTest::class.java.getResource("/film.mp4")!!.toURI()).path
    private fun until(ms: Long, what: String, ok: () -> Boolean) { val end = System.nanoTime() + ms * 1_000_000; while (!ok()) { if (System.nanoTime() > end) fail(what); Thread.sleep(10) } }

    @Test fun `miniatura ma proporcje i obrót z telefonu`() {
        val i = assertNotNull(Film.still(film, 90)); assertEquals(90, i.width); assertEquals(160, i.height)
        assertNull(Film.still(File.createTempFile("film", ".mp4").apply { writeBytes(ByteArray(5000) { 7 }); deleteOnExit() }.path, 90))
    }

    @Test fun `gra do końca, zatrzymuje się, przewija i gra od nowa`() {
        val m = Film(film)
        try {
            until(5000, "brak obrazu") { m.shape > 0f }
            assertEquals(9f / 16, m.shape, .01f); assertTrue(m.length in 2900..3200)
            until(3000, "film stoi") { m.at() > 400 }
            m.pause(); Thread.sleep(300); val at = m.at(); Thread.sleep(300); assertEquals(at, m.at(), "czas biegnie mimo pauzy"); assertFalse(m.playing)
            m.seek(2000); Thread.sleep(300); assertEquals(2000, m.at())
            m.play(); until(4000, "film się nie kończy") { m.ended }
            assertFalse(m.playing); assertEquals(m.length, m.at())
            m.play(); until(3000, "film nie rusza od nowa") { m.at() in 100..1500 }; assertFalse(m.ended)
        } finally { m.close() }
    }

    @Test fun `zepsuty plik zgłasza kłopot`() {
        val m = Film(File.createTempFile("film", ".mp4").apply { writeText("#EXTM3U\n#EXTINF:3,\n$film\n#EXT-X-ENDLIST\n"); deleteOnExit() }.path)
        until(3000, "brak zgłoszenia") { m.failed }; m.play(); assertFalse(m.playing); m.close()
    }
}
