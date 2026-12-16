package com.pampa.store.wear

import org.junit.Assert.*
import org.junit.Test

class CatalogIconTest {
    @Test fun ogniPassaggioDiUnIconaRichiedeHttpsEOrigineAmmessa() {
        assertTrue(iconAllowed("https://raw.githubusercontent.com/a/b"))
        assertTrue(iconAllowed("https://github.com:443/a"))
        for (url in listOf("https://altro.test/a", "https://github.com.evil.test", "https://user@github.com/",
            "http://github.com", "https://github.com:444", "https://github.com\\@altro.test")) {
            assertFalse(url, iconAllowed(url))
        }
    }
}
