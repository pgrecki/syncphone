package pl.syncphone.desktop

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import pl.syncphone.core.DeskNote
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class MirrorTest {
    private fun parse(s: String) = Mirror.parse(Json.parseToJsonElement(s).jsonObject)
    private fun fdo(app: String, acts: String, hints: String = "") = parse("""{"type":"method_call","cookie":7,"sender":":1.9","member":"Notify","payload":{"type":"susssasa{sv}i","data":["$app",0,"","Ala","Będziesz <b>jutro</b>?",[$acts],{$hints},-1]}}""")

    @Test fun `przyciski zwykłych powiadomień bez domyślnego`() {
        assertEquals(DeskNote("Poczta", "Ala", "Będziesz jutro?", null, listOf("Odpowiedz", "Usuń"), true), fdo("Poczta", """"default","Otwórz","r","Odpowiedz","d","Usuń""""))
        assertEquals(DeskNote("Poczta", "Ala", "Będziesz jutro?"), fdo("Poczta", ""))
        assertNull(fdo("SyncPhone", "")); assertNull(fdo("Poczta", "", """"urgency":{"type":"y","data":0}"""))
    }

    @Test fun `powiadomienia GTK mają własny klucz`() = assertEquals(DeskNote("Klient", "Spotkanie", "Za 5 minut", "org.proba.Klient|spot", listOf("Przyjmij"), true),
        parse("""{"type":"method_call","member":"AddNotification","payload":{"type":"ssa{sv}","data":["org.proba.Klient","spot",{"title":{"type":"s","data":"Spotkanie"},"body":{"type":"s","data":"Za 5 minut"},
            "buttons":{"type":"aa{sv}","data":[{"label":{"type":"s","data":"Przyjmij"},"action":{"type":"s","data":"app.odp"}}]}}]}}"""))

    @Test fun `lista rozszerzeń z ustawień GNOME`() { assertEquals(listOf("a@b", "c@d"), NoteButtons.names("['a@b', 'c@d']")); assertEquals(emptyList(), NoteButtons.names("@as []")) }
}
