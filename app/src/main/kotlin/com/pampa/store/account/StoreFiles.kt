package com.pampa.store.account

import java.io.File
import java.io.IOException
import java.nio.file.DirectoryIteratorException
import java.nio.file.Files
import java.nio.file.NoSuchFileException // Quella di Java: senza questa riga Kotlin prende la sua, che qui non arriva mai.
import java.nio.file.attribute.BasicFileAttributes

// E-318 · «Non c'è» e «adesso non si legge» sono due risposte diverse, e `File.exists()` le confonde: dice falso anche per un
// errore di passaggio. Qui «assente» è solo quello che il sistema dice assente; il resto è un'eccezione, cioè «riprova dopo».
// Nel dubbio non si cancella e non si crea niente. Quando lo Store passa all'engine R39.5, [readOrAbsent] diventa la sua.

/** I byte del file, o `null` solo se di sicuro non c'è. */
@Throws(IOException::class)
internal fun File.readOrAbsent(): ByteArray? = try {
    Files.readAllBytes(toPath())
} catch (_: NoSuchFileException) {
    null
}

/** Falso solo se di sicuro non c'è. */
@Throws(IOException::class)
internal fun File.presentOrThrow(): Boolean = try {
    Files.readAttributes(toPath(), BasicFileAttributes::class.java)
    true
} catch (_: NoSuchFileException) {
    false
}

/** Vero solo se la cartella di sicuro non c'è o è vuota: un elenco che non si legge è un «forse c'è qualcosa». */
internal fun File.surelyEmpty(): Boolean = try {
    Files.newDirectoryStream(toPath()).use { !it.iterator().hasNext() }
} catch (_: NoSuchFileException) {
    true
} catch (_: IOException) {
    false
} catch (_: DirectoryIteratorException) {
    false
}
