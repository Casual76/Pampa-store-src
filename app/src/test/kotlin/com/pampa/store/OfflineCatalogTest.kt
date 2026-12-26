package com.pampa.store

import android.app.Application
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import com.pampa.store.data.CachedCatalog
import com.pampa.store.data.StorePersistence
import com.pampa.store.data.storeDataStore
import java.net.SocketTimeoutException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], qualifiers = "it", application = Application::class)
class OfflineCatalogTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val persistence = StorePersistence(app)

    @Before
    fun setup() {
        runBlocking { app.storeDataStore.edit { it.clear() } }
    }

    private fun offline(duringRequest: suspend () -> Unit = {}) =
        StoreEngineFixture(app, emptyList(), beforeCatalog = {
            duringRequest()
            throw SocketTimeoutException("Connect timeout has expired [url=https://example.invalid/]")
        })

    @Test
    fun senzaCopiaSpiegaComeRiprovare() = runBlocking {
        offline().use {
            it.catalogReady()
            val state = it.engine.uiState.value
            assertEquals("Il catalogo non risponde. Riprova quando c’è rete.", state.error)
            assertFalse(state.isUsingCache)
            assertNull(state.warning)
        }
    }

    @Test
    @Config(qualifiers = "en")
    fun ancheInIngleseNascondeIlMessaggioTecnico() = runBlocking {
        offline().use {
            it.catalogReady()
            assertEquals("The catalog isn’t responding. Check your connection and try again.", it.engine.uiState.value.error)
        }
    }

    @Test
    fun trovaLaCopiaSalvataDuranteIlPrimoTentativo() = runBlocking {
        val saved = CachedCatalog(listOf(fixtureApp("arrivata")), savedAt = 42L)
        offline { persistence.writeCachedCatalog(saved, accountOpen = false) }.use {
            it.catalogReady()
            val state = it.engine.uiState.value
            assertNull(state.error)
            assertEquals("arrivata", state.apps.single().entry.id)
            assertTrue(state.isUsingCache)
            assertEquals(42L, checkNotNull(state.lastUpdatedAt))
            assertTrue(state.warning.orEmpty().contains("Riprova"))
        }
    }

    @Test
    fun unaCopiaPiuVecchiaNonSostituisceQuellaVisibile() = runBlocking {
        persistence.writeCachedCatalog(CachedCatalog(listOf(fixtureApp("nuova")), savedAt = 2L), accountOpen = false)
        offline {
            persistence.writeCachedCatalog(CachedCatalog(listOf(fixtureApp("vecchia")), savedAt = 1L), accountOpen = false)
        }.use {
            it.catalogReady()
            assertEquals("nuova", it.engine.uiState.value.apps.single().entry.id)
        }
    }
}
