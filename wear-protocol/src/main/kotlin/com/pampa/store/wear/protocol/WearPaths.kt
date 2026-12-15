package com.pampa.store.wear.protocol

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

enum class Endpoint(name: String, val maxBytes: Int) {
    HELLO("hello", 4096),
    HELLO_REQUEST("hello-request", 1024),
    INVENTORY("inventory", 32 * 1024),
    CATALOG("catalog", 64 * 1024),
    OFFER("offer", 8192),
    STATUS("status", 2048),
    CANCEL("cancel", 1024),
    INSTALL_REQUEST("install-request", 2048);

    val path = WearPaths.ROOT + name
}

val WearMessage.endpoint: Endpoint
    get() = when (this) {
        is Hello -> Endpoint.HELLO
        is HelloRequest -> Endpoint.HELLO_REQUEST
        is Inventory -> Endpoint.INVENTORY
        is Catalog -> Endpoint.CATALOG
        is Offer -> Endpoint.OFFER
        is Status -> Endpoint.STATUS
        is Cancel -> Endpoint.CANCEL
        is InstallRequest -> Endpoint.INSTALL_REQUEST
    }

object WearPaths {
    const val CAPABILITY = "pampa_store_wear"
    const val ROOT = "/pampa-store/v1/"
    const val APK_PREFIX = "${ROOT}apk/"

    fun apk(operationId: String): String {
        require(WearIds.isValid(operationId))
        return APK_PREFIX + operationId
    }

    fun apkOperationId(path: String): String? =
        if (path.startsWith(APK_PREFIX)) path.substring(APK_PREFIX.length).takeIf(WearIds::isValid) else null
}

object WearIds {
    private val uuid = Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
    fun isValid(id: String): Boolean = uuid.matches(id)

    fun newOperationId(): String = UUID.randomUUID().toString()

    /** Chiamare su un thread di I/O con la cartella privata esclusa dai backup dello Store sul polso. */
    @Synchronized
    fun watchInstallId(directory: File): String {
        val file = File(directory, "watch-install-id")
        if (file.isFile) file.readText().takeIf(::isValid)?.let { return it }

        val id = UUID.randomUUID().toString()
        val tmp = File.createTempFile("watch-install-", ".tmp", directory)
        try {
            tmp.writeText(id)
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally {
            tmp.delete()
        }
        return id
    }
}
