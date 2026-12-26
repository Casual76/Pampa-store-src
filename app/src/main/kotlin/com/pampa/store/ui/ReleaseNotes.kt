package com.pampa.store.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle

private val Heading = Regex("""#{1,6}\s+(.+?)\s*#*""")
private val Bullet = Regex("""(\s*)[-*]\s+(.+)""")
private val Marked = Regex("""\*\*(?=\S)(.+?)(?<=\S)\*\*|`([^`]+)`""")

/**
 * Le novità arrivano scritte come su GitHub: qui grassetto, titoli, elenchi e codice, cioè i segni che le app Pampa usano davvero. Un segno
 * spaiato, un link o altro resta com'è scritto. Dove serve solo il testo basta `.text`.
 */
internal fun releaseNotes(text: String): AnnotatedString = buildAnnotatedString {
    text.trim().lines().forEachIndexed { index, line ->
        if (index > 0) append('\n')
        val heading = Heading.matchEntire(line)
        val bullet = Bullet.matchEntire(line)
        when {
            heading != null -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { marked(heading.groupValues[1]) }
            bullet != null -> {
                append(bullet.groupValues[1] + "• ")
                marked(bullet.groupValues[2])
            }
            else -> marked(line)
        }
    }
}

private fun AnnotatedString.Builder.marked(line: String) {
    var from = 0
    for (match in Marked.findAll(line)) {
        append(line.substring(from, match.range.first))
        val (bold, code) = match.destructured
        if (bold.isNotEmpty()) withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { marked(bold) } else append(code)
        from = match.range.last + 1
    }
    append(line.substring(from))
}
