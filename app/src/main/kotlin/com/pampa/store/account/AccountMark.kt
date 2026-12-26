package com.pampa.store.account

import java.io.File

/** Una cosa sola da ricordare fra un'apertura e l'altra dello Store, legata all'account di cui parla. */
internal class AccountMark(private val file: File, private val accountId: () -> String?) {
    @Synchronized
    fun keep(value: String?) {
        val account = accountId()
        runCatching {
            // Senza sapere di chi è non si scrive, e non si butta quello che c'è: letto da un altro account non vale comunque.
            if (value == null) file.delete() else if (account != null) {
                file.parentFile?.mkdirs()
                file.writeText("$account|$value")
            }
        }
    }

    @Synchronized
    fun read(): String? = runCatching { file.readText().trim().split('|', limit = 2) }.getOrNull()
        ?.takeIf { it.size == 2 && it[0] == accountId() }?.get(1)
}
