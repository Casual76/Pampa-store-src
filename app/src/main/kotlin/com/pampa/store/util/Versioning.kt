package com.pampa.store.util

private val numericPart = Regex("\\d+")
private val previewPart = Regex("(?:^|[.\\-_]|(?<=\\d))(alpha|beta|rc)(?=$|[.\\-_\\d])", RegexOption.IGNORE_CASE)
private val previewOrder = listOf("alpha", "beta", "rc")

fun isPreviewVersion(version: String): Boolean = previewPart.containsMatchIn(version.substringBefore('+'))

/**
 * Confronta due stringhe di versione con la stessa normalizzazione di [isVersionNewer]:
 * ignora il prefisso `v`, i metadati di build `+...` e le varianti sintattiche equivalenti
 * (es. `1.4.0-beta2` e `1.4.0-beta.2`).
 */
fun areVersionsEquivalent(first: String, second: String): Boolean {
    val a = first.trim().substringBefore('+').substringBefore(" (").trim()
    val b = second.trim().substringBefore('+').substringBefore(" (").trim()
    if (a.isEmpty() || b.isEmpty()) return a == b
    return !isVersionNewer(a, b) && !isVersionNewer(b, a)
}

fun isVersionNewer(candidate: String, current: String, candidateCode: Long? = null, currentCode: Long? = null): Boolean {
    if (candidate == current) return candidateCode != null && currentCode != null && candidateCode > currentCode
    // Android rifiuta sempre un codice più basso, qualunque sia il nome.
    if (candidateCode != null && currentCode != null && candidateCode < currentCode) return false
    val left = candidate.substringBefore('+')
    val right = current.substringBefore('+')
    val leftPreview = previewPart.find(left)
    val rightPreview = previewPart.find(right)
    val core = compareNumbers(
        left.substring(0, leftPreview?.range?.first ?: left.length).substringBefore('-'),
        right.substring(0, rightPreview?.range?.first ?: right.length).substringBefore('-'),
    )
    if (core != 0) return core > 0
    if (rightPreview == null) return false
    if (leftPreview == null) return true

    val rank = previewOrder.indexOf(leftPreview.groupValues[1].lowercase())
        .compareTo(previewOrder.indexOf(rightPreview.groupValues[1].lowercase()))
    if (rank != 0) return rank > 0
    return compareNumbers(left.substring(leftPreview.range.last + 1), right.substring(rightPreview.range.last + 1)) > 0
}

private fun compareNumbers(first: String, second: String): Int {
    val left = numericPart.findAll(first).map { it.value.trimStart('0') }.toList()
    val right = numericPart.findAll(second).map { it.value.trimStart('0') }.toList()
    val width = maxOf(left.size, right.size)
    for (index in 0 until width) {
        val a = left.getOrElse(index) { "" }
        val b = right.getOrElse(index) { "" }
        val length = a.length.compareTo(b.length)
        if (length != 0) return length
        val comparison = a.compareTo(b)
        if (comparison != 0) return comparison
    }
    return 0
}

internal fun versionChange(from: String?, to: String, fromCode: Long?, toCode: Long?): String = when {
    from == null -> to
    from == to && fromCode != null && toCode != null && fromCode != toCode -> "$from ($fromCode) → $to ($toCode)"
    else -> "$from → $to"
}

fun formatBytes(bytes: Long): String = when {
    bytes <= 0L -> "—"
    bytes < 1_024L * 1_024L -> "${bytes / 1_024L} KB"
    else -> "%.1f MB".format(bytes / (1_024.0 * 1_024.0))
}
