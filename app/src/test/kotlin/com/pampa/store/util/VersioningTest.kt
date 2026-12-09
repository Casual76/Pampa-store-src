package com.pampa.store.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VersioningTest {
    @Test
    fun comparesSemanticVersions() {
        assertTrue(isVersionNewer("2.0.0", "1.9.9"))
        assertTrue(isVersionNewer("1.4.1", "1.4.0"))
        assertFalse(isVersionNewer("1.4.0", "1.4.0"))
        assertFalse(isVersionNewer("1.3.9", "1.4.0"))
    }

    @Test
    fun stableWinsOverPreviewAtSameNumbers() {
        assertTrue(isVersionNewer("1.4.0", "1.4.0-beta.2"))
        assertFalse(isVersionNewer("1.4.0-beta.2", "1.4.0"))
    }

    @Test
    fun comparesPreviewNumbersAndRanks() {
        val ordered = listOf("1.4.0-alpha.3", "1.4.0-beta.1", "1.4.0-beta.2", "1.4.0-beta.9",
            "1.4.0-beta.10", "1.4.0-rc.1", "1.4.0")
        for ((older, newer) in ordered.zipWithNext()) {
            assertTrue(isVersionNewer(newer, older))
            assertFalse(isVersionNewer(older, newer))
        }
        assertTrue(isVersionNewer("1.4.0-beta2", "1.4.0-beta1"))
        assertTrue(isVersionNewer("1.4.0-rc.1", "1.4.0-beta.9"))
        assertFalse(isVersionNewer("1.4.0-beta.1", "1.4.0"))
        assertFalse(isVersionNewer("1.4.0-beta.1", "1.4.0-beta.1"))
        assertTrue(isVersionNewer("1.4.1-alpha.1", "1.4.0"))
    }

    @Test
    fun ignoresBuildMetadataAndRecognizesPreviewSuffixes() {
        assertTrue(isVersionNewer("v1.4.0-BETA.2+build.1", "1.4.0-beta.1+build.999"))
        assertFalse(isVersionNewer("1.4.0+build.99", "1.4.0+build.1"))
        assertFalse(isVersionNewer("1.4.0-rc1+new", "1.4.0-rc.1+old"))
        listOf("1.4.0-alpha", "v1.4.0-BETA2+x", "1.4.0rc.1").forEach { assertTrue(isPreviewVersion(it)) }
        listOf("1.4.0", "1.4.0-debug", "1.4.0+beta.1", "1.4.0-march").forEach { assertFalse(isPreviewVersion(it)) }
    }
}
