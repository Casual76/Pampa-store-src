package com.pampa.store.wear

import kotlinx.serialization.Serializable

@Serializable
internal data class InstallFlags(val requestOwnership: Boolean, val noUserAction: Boolean)

@Serializable
internal enum class Phase(val active: Boolean = false) {
    WRITING(true), COMMITTED(true), CONFIRM(true), RESUMABLE(true),
    INSTALLED, ABORTED, FAILED, INTERRUPTED, SUPERSEDED,
}

internal object InstallRules {
    // Alcuni dispositivi non espongono BOOT_COUNT. Tolleriamo piccoli riallineamenti dell'orologio.
    fun rebooted(previous: Int, current: Int, previousEpoch: Long?, currentEpoch: Long): Boolean =
        (previous >= 0 && current >= 0 && previous != current) ||
            (previousEpoch != null && kotlin.math.abs(currentEpoch - previousEpoch) > 60_000L)

    fun flags(sdk: Int, update: Boolean) = InstallFlags(
        requestOwnership = sdk >= 34 && !update,
        noUserAction = update,
    )

    /** Codici di PackageInstaller.EXTRA_STATUS. Anche il sistema può interrompere l'operazione. */
    fun outcome(status: Int, hasIntent: Boolean = false): Phase = when (status) {
        -1 -> if (hasIntent) Phase.CONFIRM else Phase.FAILED
        0 -> Phase.INSTALLED
        3 -> Phase.ABORTED
        else -> Phase.FAILED
    }

    /** sealed è nullo se la sessione non esiste più. Si ripete il commit solo dopo un riavvio. */
    fun restore(
        phase: Phase,
        target: Long,
        installed: Long?,
        sealed: Boolean?,
        confirmation: Boolean,
        rebooted: Boolean,
    ): Phase = when {
        !phase.active -> phase
        installed == target -> Phase.INSTALLED
        installed != null && installed > target -> Phase.SUPERSEDED
        sealed != true -> Phase.INTERRUPTED
        confirmation -> Phase.CONFIRM
        rebooted -> Phase.RESUMABLE
        phase == Phase.CONFIRM -> Phase.INTERRUPTED
        else -> Phase.COMMITTED
    }
}
