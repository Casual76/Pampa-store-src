package com.pampa.store.ui

import com.pampa.store.R
import com.pampa.store.watch.Step
import com.pampa.store.watch.WatchOp
import com.pampa.store.wear.protocol.Phase
import com.pampa.store.wear.protocol.Reason

internal fun Reason.text() = when (this) {
    Reason.BUSY -> R.string.wrist_busy
    Reason.EXPIRED -> R.string.wrist_expired
    Reason.PERMISSION -> R.string.wrist_permission
    Reason.AUTO_UPDATE_OFF -> R.string.wrist_auto_update_off
    Reason.ALREADY_INSTALLED -> R.string.wrist_already_installed
    Reason.DOWNGRADE -> R.string.wrist_downgrade
    Reason.SPACE -> R.string.wrist_space
    Reason.BATTERY -> R.string.wrist_battery
    Reason.NETWORK -> R.string.wrist_network
    Reason.STALLED -> R.string.wrist_stalled
    Reason.PACKAGE -> R.string.wrist_package
    Reason.SIGNERS -> R.string.wrist_signers
    Reason.SHA256 -> R.string.wrist_sha256
    Reason.SIZE -> R.string.wrist_size
    Reason.VERSION -> R.string.wrist_version
    Reason.SDK -> R.string.wrist_sdk
    Reason.ABI -> R.string.wrist_abi
    Reason.NOT_WEAR -> R.string.wrist_not_wear
    Reason.POLICY -> R.string.wrist_policy
    Reason.USER_DECLINED -> R.string.wrist_user_declined
    Reason.INSTALLER -> R.string.wrist_installer
    Reason.UNAVAILABLE -> R.string.wrist_unavailable
}

internal fun Phase.text() = when (this) {
    Phase.ACCEPT -> R.string.wrist_accept
    Phase.DECLINE -> R.string.wrist_decline
    Phase.RECEIVING -> R.string.wrist_receiving
    Phase.VERIFYING -> R.string.wrist_verifying
    Phase.INSTALLING -> R.string.wrist_installing
    Phase.AWAITING_CONFIRMATION -> R.string.wrist_awaiting_confirmation
    Phase.INSTALLED -> R.string.wrist_done
    Phase.FAILED -> R.string.wrist_failed
    Phase.CANCELLED -> R.string.wrist_cancelled
}

internal fun WatchOp.watchMessage(): Int = if (timeLimit) R.string.wrist_time_limit else reason?.text() ?: when (step) {
    Step.QUEUED -> R.string.wrist_queued
    Step.DOWNLOAD -> R.string.wrist_download
    Step.OFFER -> R.string.wrist_offer
    Step.SENDING -> if (phase == Phase.RECEIVING) R.string.wrist_receiving else R.string.wrist_sending
    Step.WAITING -> if (phase == Phase.ACCEPT || phase == Phase.RECEIVING) R.string.wrist_waiting
        else phase?.text() ?: R.string.wrist_waiting
    Step.CANCELLING -> R.string.wrist_cancelling
    Step.DONE -> phase?.text() ?: R.string.wrist_failed
}
