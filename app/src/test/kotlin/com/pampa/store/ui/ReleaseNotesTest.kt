package com.pampa.store.ui

import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.assertEquals
import org.junit.Test

/** Come scrivono le novità le app nel catalogo vero: grassetto, titoli, elenchi, codice, e i casi in cui un asterisco è solo un asterisco. */
class ReleaseNotesTest {
    private fun bold(text: String) = releaseNotes(text).run { spanStyles.filter { it.item.fontWeight == FontWeight.Bold }.map { this.text.substring(it.start, it.end) } }

    @Test
    fun theMarksBecomeFormatting() {
        val notes = "Fluid Transit 2.0 ha una grafica nuova.\n\n- **Vetro nuovo ovunque:** barra e **menu**.\n  * riga interna\n\n## Correzioni\n- Il codice `eid.istruzione` si legge.\n"
        assertEquals(
            "Fluid Transit 2.0 ha una grafica nuova.\n\n• Vetro nuovo ovunque: barra e menu.\n  • riga interna\n\nCorrezioni\n• Il codice eid.istruzione si legge.",
            releaseNotes(notes).text,
        )
        assertEquals(listOf("Vetro nuovo ovunque:", "menu", "Correzioni"), bold(notes))
    }

    @Test
    fun whatIsNotAMarkStaysAsWritten() {
        for (text in listOf("", "3 * 4 ** 2", "**aperto e mai chiuso", "un ` da solo", "#hashtag", "-5 gradi", "1.2.0 → 1.1.2", "** spazi **")) assertEquals(text, releaseNotes(text).text)
        assertEquals(emptyList<String>(), bold("3 * 4 ** 2"))
        assertEquals("a capo\r\nWindows".replace("\r", ""), releaseNotes("a capo\r\nWindows").text)
    }

    @Test
    fun aMarkInsideAnotherAndTwoOnALine() {
        assertEquals("il codice eid e basta", releaseNotes("**il codice `eid`** e **basta**").text)
        assertEquals(listOf("il codice eid", "basta"), bold("**il codice `eid`** e **basta**"))
    }
}
