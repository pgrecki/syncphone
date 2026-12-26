package pl.syncphone.desktop

import pl.syncphone.ui.*
import kotlin.test.*

class TelephoneTest {
    @Test fun `numer do wybrania`() {
        assertEquals("+48600700800", Telephone.dialable(" +48 600-700-800 ")); assertEquals("225550101", Telephone.dialable("(22) 555 01 01")); assertEquals("*100#", Telephone.dialable("*100#"))
        // Telefon dostaje tylko cyfry i znaki klawiatury, więc nic innego nie trafi do komendy.
        for (x in listOf("", "Ania", "600;ATH", "600+700", "+", "\r\n", "1".repeat(41))) assertNull(Telephone.dialable(x), x)
        assertEquals("600700", Telephone.dialable("600\r\n700"))
    }
    @Test fun `czego brakuje w systemie`() {
        assertEquals(TalkState(TalkPhase.OLD, version = "1.0.5"), Telephone.lacking("Server Name: PulseAudio (on PipeWire 1.0.5)\n"))
        assertEquals(TalkState(TalkPhase.OLD), Telephone.lacking("Server Name: pulseaudio\nServer Version: 16.1"))
        // Dźwięk jest dość nowy, ale bez wtyczki Bluetooth.
        for (v in listOf("1.4.7", "1.6.2", "2.0")) assertEquals(TalkState(TalkPhase.NO_SOUND), Telephone.lacking("Server Name: PulseAudio (on PipeWire $v)"))
        assertEquals(TalkPhase.NO_SOUND, Telephone.lacking(null).phase)
    }
    @Test fun `która rozmowa trwa`() {
        fun c(id: String, s: TalkStep) = TalkCall(id, "600700800", null, s)
        val t = TalkState(calls = listOf(c("a", TalkStep.HELD), c("b", TalkStep.ACTIVE), c("d", TalkStep.WAITING))); assertEquals(listOf("b", "a", "d"), listOf(t.now?.id, t.held?.id, t.rings?.id))
        val h = TalkState(calls = listOf(c("a", TalkStep.HELD))); assertEquals("a", h.now?.id); assertNull(h.held); assertNull(h.rings)
    }
    @Test fun `zapis numeru`() { assertEquals("+48 600 700 800", phoneNumber("+48600700800")); assertEquals("600 700 800", phoneNumber("600700800")); assertEquals("+1 202", phoneNumber("+1 202")); assertEquals("112", phoneNumber("112")); assertEquals("Nieznany numer", callName(TalkCall("a", "", null, TalkStep.ACTIVE))) }
}
