package com.pampa.store.wear.protocol

import com.pampa.store.wear.protocol.Evento.*
import com.pampa.store.wear.protocol.Phase.*

// A è la richiesta del polso, B l'altra app già in coda. Solo A2 ha un ID nuovo.
enum class Evento {
    TELEFONO_ACCODA_B, POLSO_CHIEDE_A, POLSO_CHIEDE_BETA,
    DOWNLOAD_FALLITO, RETE_ASSENTE, TELEFONO_ANNULLA_A, POLSO_ANNULLA_A,
    OFFERTA_B, OFFERTA_A, OFFERTA_BETA, OFFERTA_A2, ACCETTA, CANALE_INTERROTTO,
    INVIO, INVIO_205_SECONDI, INSTALLAZIONE, ANNULLATA, INSTALLATA,
}

data class Copione(
    val nome: String,
    val eventi: List<Evento>,
    val telefono: Phase,
    val polso: Phase,
)

val copioniConsegna = listOf(
    Copione("invio oltre la scadenza",
        listOf(POLSO_CHIEDE_A, OFFERTA_A, ACCETTA, INVIO_205_SECONDI, INSTALLATA), INSTALLED, INSTALLED),
    Copione("download fallito prima dell’offerta",
        listOf(POLSO_CHIEDE_A, DOWNLOAD_FALLITO, TELEFONO_ANNULLA_A), FAILED, CANCELLED),
    Copione("rete prima dell’offerta",
        listOf(POLSO_CHIEDE_A, RETE_ASSENTE, OFFERTA_A, ACCETTA, INVIO, INSTALLATA), INSTALLED, INSTALLED),
    Copione("rete dopo l’accettazione",
        listOf(POLSO_CHIEDE_A, OFFERTA_A, ACCETTA, CANALE_INTERROTTO, TELEFONO_ANNULLA_A,
            OFFERTA_A2, ACCETTA, INVIO, INSTALLATA), INSTALLED, INSTALLED),
    Copione("annullamento durante il secondo download",
        listOf(POLSO_CHIEDE_A, RETE_ASSENTE, POLSO_ANNULLA_A, ANNULLATA), CANCELLED, CANCELLED),
    Copione("prima installazione beta",
        listOf(POLSO_CHIEDE_BETA, OFFERTA_BETA, ACCETTA, INVIO, INSTALLATA), INSTALLED, INSTALLED),
    Copione("richiesta durante la coda",
        listOf(TELEFONO_ACCODA_B, POLSO_CHIEDE_A, OFFERTA_B, ACCETTA, INVIO, INSTALLATA,
            OFFERTA_A, ACCETTA, INVIO, INSTALLATA), INSTALLED, INSTALLED),
    Copione("annullamento incrociato col commit",
        listOf(POLSO_CHIEDE_A, OFFERTA_A, ACCETTA, INVIO, INSTALLAZIONE, TELEFONO_ANNULLA_A,
            ANNULLATA, INSTALLATA), INSTALLED, INSTALLED),
)
