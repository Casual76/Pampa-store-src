package com.pampa.store.wear.protocol

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull

sealed interface Decoded {
    data class Valid(val message: WearMessage) : Decoded
    data class FutureVersion(val version: Int) : Decoded
    data object Unreadable : Decoded
}

object WearCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    /** Rifiuta anche in uscita dati che il destinatario non potrebbe usare. */
    fun encode(message: WearMessage): ByteArray? {
        val outgoing = when (message) {
            is Offer -> message.copy(notes = shortNotes(message.notes))
            is Catalog -> message.copy(apps = message.apps.map { if (it.iconUrl.isIconUrl()) it else it.copy(iconUrl = "") })
            else -> message
        }
        if (!outgoing.isValid()) return null
        val bytes = json.encodeToString(WearMessage.serializer(), outgoing).encodeToByteArray()
        return bytes.takeIf { it.size <= outgoing.endpoint.maxBytes }
    }

    fun decode(path: String, bytes: ByteArray): Decoded {
        WearPaths.futureVersion(path)?.let { return Decoded.FutureVersion(it) }
        val endpoint = Endpoint.entries.firstOrNull { it.path == path } ?: return Decoded.Unreadable
        if (bytes.size !in 1..endpoint.maxBytes) return Decoded.Unreadable
        return try {
            val text = bytes.decodeToString(throwOnInvalidSequence = true)
            val root = json.parseToJsonElement(text) as? JsonObject ?: return Decoded.Unreadable
            // Una versione futura potrebbe aver cambiato anche i campi obbligatori.
            val version = (root["protocolVersion"] as? JsonPrimitive)?.takeUnless { it.isString }
                ?.intOrNull ?: return Decoded.Unreadable
            if (version > PROTOCOL_VERSION) return Decoded.FutureVersion(version)
            if (version != PROTOCOL_VERSION) return Decoded.Unreadable
            val message = json.decodeFromJsonElement<WearMessage>(root)
            if (message.endpoint == endpoint && message.isValid()) Decoded.Valid(message) else Decoded.Unreadable
        } catch (_: Exception) {
            Decoded.Unreadable
        } catch (_: StackOverflowError) {
            // Anche pochi KiB possono contenere migliaia di array annidati.
            Decoded.Unreadable
        }
    }

    private fun shortNotes(text: String): String {
        val clean = text.trim()
        if (clean.length <= MAX_NOTES) return clean
        var end = MAX_NOTES - 1
        if (clean[end - 1].isHighSurrogate()) end--
        return clean.take(end).trimEnd() + "…"
    }
}
