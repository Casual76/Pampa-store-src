package com.pampa.store.account

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.pampa.store.PampaStoreApplication
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException

/**
 * Il controllo di ripiego del campanello (F10.7) e il recupero durevole di un campanello FCM interrotto (A6):
 * - Suona il campanello delle persone (`PeopleBell`) e controlla lo stato/revoca dell'account in due blocchi separati,
 *   così un errore di rete sulle persone non salta mai il controllo di revoca dell'account.
 * - Pianificato periodicamente (ogni 15 minuti) quando FCM non è disponibile; cancellato all'uscita.
 * - Accodato come recupero one-shot ([enqueueRecovery]) se un campanello FCM non completa entro il budget Android (~9 s).
 */
class PeoplePollWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? PampaStoreApplication ?: return Result.success()
        val host = app.accountHost
        // «Non si legge» non è «nessuno dentro»: il controllo resta in calendario, e un recupero riprova.
        if (!host.rereadSession()) return if (inputData.getBoolean(KEY_RECOVERY, false)) Result.retry() else Result.success()
        if (host.signedIn() == null) {
            cancel(applicationContext)
            return Result.success()
        }
        val kind = inputData.getString(KEY_KIND)
        var peopleFailed = false
        if (kind == null || kind == POSTA) {
            try {
                host.people.ring(mapOf(KIND to POSTA))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                peopleFailed = true
            }
        }
        var accountFailed = false
        try {
            host.controller.checkRevocationOrRefresh()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            accountFailed = true
        }
        val isRecovery = inputData.getBoolean(KEY_RECOVERY, false)
        return if (isRecovery && (peopleFailed || accountFailed)) Result.retry() else Result.success()
    }

    companion object {
        const val UNIQUE = "pampa-persone-controllo"
        const val UNIQUE_RECOVERY = "pampa-persone-recupero"
        const val INTERVAL_MINUTES = 15L
        private const val KIND = "k"
        private const val POSTA = "posta"
        private const val KEY_KIND = "kind"
        private const val KEY_RECOVERY = "recovery"

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<PeoplePollWorker>(INTERVAL_MINUTES, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniquePeriodicWork(UNIQUE, ExistingPeriodicWorkPolicy.KEEP, request)
        }

        /** Recupero durevole dopo un campanello FCM interrotto o bloccato (anche con FCM attivo e periodico spento). */
        fun enqueueRecovery(context: Context, kind: String? = null) {
            val data = androidx.work.Data.Builder()
                .putBoolean(KEY_RECOVERY, true)
                .apply { if (kind != null) putString(KEY_KIND, kind) }
                .build()
            val request = OneTimeWorkRequestBuilder<PeoplePollWorker>()
                .setInputData(data)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context.applicationContext)
                .enqueueUniqueWork(UNIQUE_RECOVERY, ExistingWorkPolicy.REPLACE, request)
        }

        fun cancel(context: Context) {
            val wm = WorkManager.getInstance(context.applicationContext)
            wm.cancelUniqueWork(UNIQUE)
            wm.cancelUniqueWork(UNIQUE_RECOVERY)
        }
    }
}
