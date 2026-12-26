package pl.syncphone.core

import kotlin.test.*

class NotesTest {
    @Test fun `kody jednorazowe`() {
        for (t in listOf("Twój kod to 482913", "Kod autoryzacyjny: 1234 5678", "Haslo SMS: 991204. Kod do operacji nr 3", "mBank: hasło jednorazowe 77120345 do przelewu", "Your verification code is 123-456", "G-512903 is your Google verification code",
            "123 456 to Twój kod logowania", "Use 8841 to sign in", "PIN: 4821", "Kod weryfikacyjny WhatsApp: 123-456", "<#> 551203 is your code.")) assertTrue(Notes.hasCode("Bank", t), t)
        for (t in listOf("Będziesz na 18? Wezmę bilety.", "Spotkajmy się o 18:30", "Masz 12 nowych wiadomości", "Przelew 1250,00 zł wykonany", "Zadzwoń 601 234 567", "Kod pocztowy 30-001 Kraków", "Kod odbioru 482913, paczkomat KRA01",
            "Wojna skończyła się w 1945", "Kodeks z 1997 roku", "Kup pinezki, 2000 sztuk", "Kod jest gotowy, zerkniesz?")) assertFalse(Notes.hasCode("Ania", t), t)
    }
}
