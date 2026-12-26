package pl.syncphone.ui

import kotlin.test.*

class TypedTest {
    @Test fun `zmiana w polu zamienia się na klawisze`() {
        assertEquals(0 to "a", typed("", "a")); assertEquals(1 to "", typed("ab", "a")); assertEquals(2 to "ąz", typed("wac", "wąz"))
        // Podpowiedź klawiatury poprawia całe słowo.
        assertEquals(2 to "ęć ", typed("piec", "pięć ")); assertEquals(1 to "", typed("a😀", "a")); assertEquals(1 to "😁", typed("a😀", "a😁"))
    }
}
