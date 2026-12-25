package com.pampa.store.account

import java.io.File
import java.util.Calendar
import java.util.concurrent.TimeUnit

/**
 * L'età per creare un account si chiede con l'anno di nascita: una casella suggerirebbe la risposta giusta. Il conto si fa qui,
 * l'anno non si salva e non parte. Di un «no» resta solo il momento, per sette giorni: tornare indietro e riscrivere non basta.
 */
internal class AgeGate(private val file: File, private val now: () -> Long = System::currentTimeMillis) {
    @Volatile private var refusedAt: Long? = runCatching { file.readText().trim().toLong() }.getOrNull()

    /** Un orologio riportato indietro non riapre niente. */
    val closed: Boolean get() = refusedAt?.let { now() - it < Memory } == true

    /** Da quando si può riprovare, se adesso è chiuso. */
    val reopensAt: Long? get() = refusedAt?.takeIf { closed }?.plus(Memory)

    fun plausible(birthYear: Int): Boolean = birthYear in thisYear() - 120..thisYear()

    /** Col solo anno, chi compie l'età minima quest'anno è un forse: vale «non ancora». */
    fun allows(birthYear: Int): Boolean {
        if (closed) return false
        if (thisYear() - birthYear > MinimumAge) return true
        val at = now()
        refusedAt = at
        runCatching {
            file.parentFile?.mkdirs()
            file.writeText(at.toString())
        }
        return false
    }

    private fun thisYear(): Int = Calendar.getInstance().apply { timeInMillis = now() }.get(Calendar.YEAR)

    private companion object {
        const val MinimumAge = 14
        val Memory = TimeUnit.DAYS.toMillis(7)
    }
}
