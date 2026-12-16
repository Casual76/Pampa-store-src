package com.pampa.store.watch.adb

import android.content.Intent
import android.net.Uri
import com.pampa.store.BuildConfig
import com.pampa.store.StoreDeepLinks
import com.pampa.store.StoreDestination
import com.pampa.store.data.StoreApp
import com.pampa.store.data.StoreUiState
import com.pampa.store.data.watchFixture
import com.pampa.store.ui.Routes
import com.pampa.store.ui.watchRoute
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class WatchAdbLinkTest {
    @Test fun `il link a freddo aspetta il catalogo e apre la voce sul polso`() = runTest {
        val app = watchFixture()
        val pkg = if (BuildConfig.DEBUG) "${app.packageName}.e4" else app.packageName
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("pampastore://watch/$pkg"))
        val target = StoreDeepLinks.destination(intent) as StoreDestination.App
        val catalog = MutableStateFlow(StoreUiState())
        val route = async(start = CoroutineStart.UNDISPATCHED) { catalog.watchRoute(target) }
        assertFalse(route.isCompleted)
        catalog.value = StoreUiState(apps = listOf(StoreApp(app)), isLoading = false)
        assertEquals("watch?pkg=$pkg", route.await())
        catalog.value = StoreUiState(isLoading = false)
        assertEquals(Routes.watch("unknown"), catalog.watchRoute(target))
    }

    @Test fun `link a freddo di un pacchetto ignoto ha una destinazione esplicita`() {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("pampastore://watch/com.esempio.assente"))
        assertNotNull(StoreDeepLinks.destination(intent))
        assertNull(StoreDeepLinks.destination(intent.setData(Uri.parse("pampastore://watch/com.esempio.assente?apk=x"))))
    }

    @Test fun `link senza pacchetto navigabile e reversibile senza parametri esterni`() {
        fun read(link: String) = StoreDeepLinks.destination(Intent(Intent.ACTION_VIEW, Uri.parse(link)))
        val target = read("pampastore://watch")
        assertNotNull(target)
        assertEquals("pampastore://watch", StoreDeepLinks.uri(requireNotNull(target)).toString())
        assertNull(read("pampastore://watch?apk=test"))
        assertNull(read("pampastore://watch:4321"))
        assertNull(read("pampastore://watch/x/y"))
    }
}
