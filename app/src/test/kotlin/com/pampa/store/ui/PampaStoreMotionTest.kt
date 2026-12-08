package com.pampa.store.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * L'ordine delle schede, che e' il `peer` di `FluidNavHost`: il verso del passo laterale fra due schede.
 * Il resto del movimento (il dettaglio da destra, il back sotto il dito) e' dell'engine e non si prova qui.
 */
class PampaStoreMotionTest {
    @Test
    fun topLevelRoutesMoveInTabOrder() {
        assertEquals(1, tabStep("home", "catalog"))
        assertEquals(-1, tabStep("account", "home"))
    }

    /**
     * La scheda Aggiornamenti sta fra Catalogo e Account, e il verso deve saperlo: una pagina che
     * entra dal lato sbagliato dice che sei tornato indietro quando stai andando avanti.
     */
    @Test
    fun updatesSitsBetweenCatalogAndAccount() {
        assertEquals(1, tabStep("catalog", "updates"))
        assertEquals(1, tabStep("updates", "account"))
        assertEquals(-1, tabStep("updates", "home"))
    }

    /** Le schede sono quattro, nell'ordine della pillola, e «Altro» non c'è più (D1). */
    @Test
    fun theFourTabsAreHomeCatalogUpdatesAccount() {
        assertEquals(listOf("home", "catalog", "updates", "account"), topLevelRouteOrder)
        assertEquals(0, tabStep("updates", "more"))
    }

    @Test
    fun theDetailIsNotATabSoNoSideStep() {
        assertEquals(0, tabStep("catalog", "detail/{appId}"))
        assertEquals(0, tabStep("detail/{appId}", "catalog"))
    }

    /** Le pagine spinte da destra (dettaglio, trasferimenti, notifiche) non sono schede: nessun passo laterale. */
    @Test
    fun pushedPagesAreNotTabsEither() {
        for (pushed in listOf(Routes.Transfers, Routes.Notifications, Routes.NotificationHealth)) {
            assertEquals(pushed, 0, tabStep("account", pushed))
            assertEquals(pushed, 0, tabStep(pushed, "updates"))
        }
    }

    /** La pillola esce sotto ogni pagina spinta, e resta sotto le quattro schede (e prima che ci sia una rotta). */
    @Test
    fun theTabBarHidesUnderEveryPushedPage() {
        for (tab in topLevelRouteOrder) assertFalse(tab, tab.hidesTabBar())
        assertFalse(null.hidesTabBar())
        for (pushed in listOf(Routes.Detail, Routes.Transfers, Routes.Notifications, Routes.NotificationHealth)) {
            assertTrue(pushed, pushed.hidesTabBar())
        }
    }

    @Test
    fun aTabWithItselfOrAnUnknownRouteDoesNotStep() {
        assertEquals(0, tabStep("home", "home"))
        assertEquals(0, tabStep(null, "home"))
        assertEquals(0, tabStep("home", "boh"))
    }
}
