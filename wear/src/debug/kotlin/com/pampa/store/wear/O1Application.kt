package com.pampa.store.wear

import android.os.Build
import android.provider.Settings
import android.util.AtomicFile
import android.util.Log
import androidx.core.util.writeBytes
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

internal data class ProbeState(
    val files: List<ProbeFile> = emptyList(),
    val allowed: Boolean = false,
    val installed: Long? = null,
    val active: InstallSession? = null,
    val results: Map<String, String> = emptyMap(),
    val error: String? = null,
)

internal class O1Application : WearApplication() {
    val state = MutableStateFlow(ProbeState())
    private val directory get() = checkNotNull(getExternalFilesDir("prova")) { "Memoria esterna non disponibile" }

    fun refresh() = enqueue {
        val previous = buildMap {
            for (i in 0 until history.length()) {
                val entry = history.getJSONObject(i)
                if (entry.has("file") && entry.has("result")) put(entry.getString("file"), entry.getString("result"))
            }
        }
        state.value = state.value.copy(results = previous, error = null)
        val files = checkNotNull(directory.listFiles()) { "Cartella illeggibile" }
            .filter { it.isFile && it.extension.equals("apk", ignoreCase = true) }
            .sortedBy { it.name }
            .map { file ->
                try {
                    ProbeFile(file.name, readProbe(file, file.name).versionCode)
                } catch (error: Exception) {
                    ProbeFile(file.name, error = error.message ?: "APK illeggibile")
                }
            }
        val session = installer.reconcile()
        val installed = installer.installed(PROBE)
        state.value = state.value.copy(
            files = files, allowed = installer.allowed, installed = installed?.versionCode,
            active = session?.takeIf { it.phase.active },
        )
        val summary = files.joinToString { file -> file.name + " " + (file.error ?: "v${file.versionCode}") }
        onEvent(InstallEvent("lettura", installed = installed, message = summary))
    }

    fun install(file: ProbeFile) = enqueue {
        val snapshot = File(cacheDir, "prova.apk")
        try {
            onEvent(InstallEvent("selezione", file = file.name))
            // ADB può ancora sostituire il file esterno. Alla sessione passano solo i byte verificati qui.
            File(directory, file.name).copyTo(snapshot, overwrite = true)
            val apk = readProbe(snapshot, file.name)
            check(apk.versionCode == file.versionCode) { "APK cambiato, rileggi" }
            onEvent(InstallEvent("verifica", file = file.name))
            installer.install(snapshot, apk)
        } catch (error: Exception) {
            onEvent(InstallEvent("errore", file = file.name, message = error.message ?: error.toString()))
        } finally {
            snapshot.delete()
        }
    }

    override fun onEvent(event: InstallEvent) {
        val session = event.session
        val current = state.value
        val result = when (session?.phase) {
            Phase.WRITING -> "Scrittura"
            Phase.COMMITTED -> "In attesa di Android"
            Phase.RESUMABLE -> "Sessione da riprendere"
            Phase.CONFIRM -> "Conferma richiesta"
            Phase.INSTALLED -> "Installata"
            Phase.ABORTED -> "Operazione interrotta da Android o dall’utente"
            Phase.FAILED -> "Errore ${event.status ?: ""} ${event.message.orEmpty()}"
            Phase.INTERRUPTED -> "Sessione interrotta. Riprova"
            Phase.SUPERSEDED -> "Versione superata"
            null -> if (event.step == "errore") event.message else null
        }
        state.value = current.copy(
            active = if (session != null) session.takeIf { it.phase.active } else current.active,
            installed = event.installed?.versionCode ?: current.installed,
            results = if (event.file != null && result != null) current.results + (event.file to result) else current.results,
            error = if (event.step == "errore" && event.file == null) event.message else current.error,
        )
        runCatching { record(event, result) }.onFailure {
            Log.e(TAG, "Scrittura di esito.json fallita", it)
            state.value = state.value.copy(error = "Scrittura di esito.json fallita")
        }
    }

    // Il rapporto è solo per il runner. Lo stato della sessione è sempre quello del registro privato.
    private val history by lazy {
        val file = File(noBackupFilesDir, "o1.json")
        if (file.exists()) JSONArray(AtomicFile(file).readFully().decodeToString()) else JSONArray()
    }

    private fun record(event: InstallEvent, result: String?) {
        val session = event.session
        val source = event.installed
        val line = JSONObject()
            .put("timeMs", System.currentTimeMillis())
            .put("bootCount", Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, -1))
            .put("sdk", Build.VERSION.SDK_INT)
            .put("canRequestPackageInstalls", installer.allowed)
            .put("step", event.step)
            .put("file", event.file)
            .put("packageName", PROBE)
            .put("sessionId", session?.sessionId)
            .put("targetVersion", session?.apk?.versionCode)
            .put("requestUpdateOwnership", session?.flags?.requestOwnership)
            .put("userActionNotRequired", session?.flags?.noUserAction)
            .put("phase", session?.phase?.name)
            .put("status", event.status)
            .put("result", result)
            .put("message", event.message)
            .put("installedVersion", source?.versionCode ?: JSONObject.NULL)
            .put("initiatingPackageName", source?.initiatingPackageName ?: JSONObject.NULL)
            .put("installingPackageName", source?.installingPackageName ?: JSONObject.NULL)
            .put("updateOwnerPackageName", source?.updateOwnerPackageName ?: JSONObject.NULL)
            .put("sourceError", source?.sourceError)
        Log.i(TAG, line.toString())
        history.put(line)
        AtomicFile(File(noBackupFilesDir, "o1.json")).writeBytes(history.toString().encodeToByteArray())
        val report = JSONObject().put("events", history)
        AtomicFile(File(directory, "esito.json")).writeBytes(report.toString().encodeToByteArray())
    }

    private companion object {
        const val TAG = "PampaStoreWearO1"
    }
}
