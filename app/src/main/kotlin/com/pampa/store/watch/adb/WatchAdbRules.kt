package com.pampa.store.watch.adb

import java.io.EOFException
import java.net.Inet6Address
import java.net.InetAddress
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeoutException

internal data class WatchAddress(val host: String, val port: Int) {
    override fun toString() = if (':' in host) "[$host]:$port" else "$host:$port"
}

internal enum class WatchAdbFailure {
    WrongCode, Network, Timeout, NotFound, PairingFailed, NoRelease, Download, InvalidApk,
    SignatureConflict, Downgrade, UnknownInstaller, InstallFailed, Permission, Sdk, NotWatch,
    Abi, Identity, AppOps, Launch, InputTimeout, PhoneSdk,
}

/** Il GUID è pubblico. Solo una proprietà non leggibile ammette il ripiego su mDNS. */
internal fun checkWatchIdentity(guid: String, property: String, serviceName: String?) {
    val value = property.trim()
    val actual = if (value.isEmpty() || value.equals("Permission denied", ignoreCase = true)) serviceName else value
    if (guid.isBlank() || actual != guid) throw WatchFailure(WatchAdbFailure.Identity)
}

/** Regole di ClasseViva, con indirizzi solo numerici e comandi limitati allo Store. */
internal object WatchAdbRules {
    private val ipv4 = Regex("""(?:0|[1-9][0-9]{0,2})(?:\.(?:0|[1-9][0-9]{0,2})){3}""")
    private val ipv6 = Regex("""[a-fA-F0-9:]+(?:%[a-zA-Z0-9_.-]{1,32})?""")
    private val decimal = Regex("[0-9]{1,5}")
    private val code = Regex("[0-9]{6}")

    fun port(text: String) = text.takeIf(decimal::matches)?.toIntOrNull()?.takeIf { it in 1..65535 }

    fun parseAddress(text: String?): WatchAddress? {
        val value = text?.trim().orEmpty()
        val port = port(value.substringAfterLast(':', "")) ?: return null
        val raw = value.substringBeforeLast(':')
        val host = if (raw.startsWith('[') && raw.endsWith(']')) {
            raw.drop(1).dropLast(1).takeIf { ':' in it && ipv6.matches(it) }
        } else raw.takeIf { ipv4.matches(it) && it.split('.').all { part -> part.toInt() <= 255 } }
        if (host == null || host.length > 80) return null
        // Solo letterali già riconosciuti. La zona di un IPv6 link-local conta nel confronto.
        val ip = runCatching { InetAddress.getByName(host.substringBefore('%')) }.getOrNull() ?: return null
        if (ip.isLoopbackAddress || ip.isAnyLocalAddress || ip.isMulticastAddress) return null
        if (':' in host && ip !is Inet6Address) return null
        return WatchAddress(host, port)
    }

    fun connectPortFor(found: WatchAdbFound, host: String): Int? {
        val other = found.connectHost ?: return null
        val value = found.connectPort?.takeIf { it in 1..65535 } ?: return null
        if (host == other) return value
        if (':' !in host || ':' !in other || host.substringAfter('%', "") != other.substringAfter('%', "")) return null
        if (parseAddress("[$other]:$value") == null || parseAddress("[$host]:$value") == null) return null
        return value.takeIf {
            InetAddress.getByName(host.substringBefore('%')) == InetAddress.getByName(other.substringBefore('%'))
        }
    }

    fun discoveredPort(services: List<WatchAdbFound>, address: WatchAddress, guid: String): Int? =
        services.filter { it.serviceName == guid }.mapNotNull { connectPortFor(it, address.host) }
            .filter { it != address.port }.distinct().singleOrNull()

    fun isPairingCode(text: String) = code.matches(text.trim())

    fun pairingFailure(error: Throwable): WatchAdbFailure =
        generateSequence(error) { it.cause }.take(6).firstNotNullOfOrNull { cause ->
            when (cause) {
                is SocketTimeoutException, is TimeoutException -> WatchAdbFailure.Timeout
                is SocketException, is UnknownHostException, is EOFException -> WatchAdbFailure.Network
                is SecurityException -> WatchAdbFailure.Permission
                else -> null
            }
        } ?: WatchAdbFailure.PairingFailed

    fun installFailure(text: String): WatchAdbFailure? = when {
        text.trim() == "Success" -> null
        "INSTALL_FAILED_UPDATE_INCOMPATIBLE" in text || text.contains("signatures do not match", true) ->
            WatchAdbFailure.SignatureConflict
        "INSTALL_FAILED_VERSION_DOWNGRADE" in text -> WatchAdbFailure.Downgrade
        "INSTALL_FAILED_OLDER_SDK" in text -> WatchAdbFailure.Sdk
        "INSTALL_FAILED_NO_MATCHING_ABIS" in text -> WatchAdbFailure.Abi
        "INSTALL_FAILED_INVALID_APK" in text || "INSTALL_PARSE_FAILED" in text -> WatchAdbFailure.InvalidApk
        text.contains("Unknown installer package", true) -> WatchAdbFailure.UnknownInstaller
        denied(text) || "INSTALL_FAILED_USER_RESTRICTED" in text -> WatchAdbFailure.Permission
        else -> WatchAdbFailure.InstallFailed
    }

    fun denied(output: String) = listOf("permission deni", "securityexception", "security exception").any {
        output.contains(it, true)
    }

    fun shellOk(output: String) = !denied(output) &&
        listOf("error", "exception", "unknown operation", "failure").none { output.contains(it, true) }
}
