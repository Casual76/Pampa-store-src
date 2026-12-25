package com.pampa.store.account

import android.content.Context
import android.os.Build
import android.provider.Settings
import java.io.File
import java.text.Normalizer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Come si chiama questo dispositivo: nell'account, dove serve a capire quale disconnettere, e nei messaggi cifrati verso gli
 * altri dispositivi della persona. Chi lo cambia prima di entrare manda il nome che vede.
 */
internal class DeviceName(private val file: File, proposed: String) {
    private val proposal = clean(proposed).ifEmpty { "Android" }
    private val _current = MutableStateFlow(clean(runCatching { file.readText() }.getOrDefault("")).ifEmpty { proposal })
    val current = _current.asStateFlow()

    /** Vuoto vuol dire «quello proposto». */
    fun choose(name: String) {
        val chosen = clean(name).ifEmpty { proposal }
        runCatching {
            if (chosen == proposal) file.delete() else {
                file.parentFile?.mkdirs()
                file.writeText(chosen)
            }
        }
        _current.value = chosen
    }

    companion object {
        /** Quanto il server accetta per un nome: di dispositivo, di passkey e di persona. */
        const val MaxLength = 40
        private val Blank = Regex("[\\s\\p{Cntrl}]+")

        /** Come li vuole il server: NFC, niente a capo né spazi ai bordi, e un'emoji mai tagliata a metà. */
        fun clean(name: String): String {
            val cut = Normalizer.normalize(name, Normalizer.Form.NFC).replace(Blank, " ").trim().take(MaxLength)
            return (if (cut.lastOrNull()?.isHighSurrogate() == true) cut.dropLast(1) else cut).trim()
        }
    }
}

/** Come lo chiamano le impostazioni del telefono («Galaxy S25»): il modello da solo è spesso una sigla («SM-S931B»). */
internal fun proposedDeviceName(context: Context): String =
    runCatching { Settings.Global.getString(context.contentResolver, Settings.Global.DEVICE_NAME) }.getOrNull()
        ?.takeIf(String::isNotBlank) ?: Build.MODEL.orEmpty()
