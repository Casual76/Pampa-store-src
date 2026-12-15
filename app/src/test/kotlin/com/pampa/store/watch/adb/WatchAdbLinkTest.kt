package com.pampa.store.watch.adb

import android.content.Intent
import android.net.Uri
import com.pampa.store.StoreDeepLinks
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class WatchAdbLinkTest {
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
