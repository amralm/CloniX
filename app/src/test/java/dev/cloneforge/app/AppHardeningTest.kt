package dev.cloneforge.app

import dev.cloneforge.app.security.ClonerUpdater
import dev.cloneforge.app.security.LicenseManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppHardeningTest {

    @Test
    fun cloneBus_jobRefCounting_handlesConcurrentJobsSafely() {
        // Ensure clean baseline
        while (CloneBus.activeJobRunning) {
            CloneBus.endJob()
        }
        assertFalse(CloneBus.activeJobRunning)

        assertEquals(1, CloneBus.beginJob())
        assertTrue(CloneBus.activeJobRunning)

        assertEquals(2, CloneBus.beginJob())
        assertTrue(CloneBus.activeJobRunning)

        // Ending job 1 must NOT mark activeJobRunning false while job 2 still runs
        assertEquals(1, CloneBus.endJob())
        assertTrue(CloneBus.activeJobRunning)

        assertEquals(0, CloneBus.endJob())
        assertFalse(CloneBus.activeJobRunning)

        // Extra endJob calls must never underflow below 0
        assertEquals(0, CloneBus.endJob())
        assertFalse(CloneBus.activeJobRunning)
    }

    @Test
    fun cloneBus_progressEvent_separatesStepIndexFromCloneIndex() {
        val ev = CloneBus.CloneProgressEvent(
            targetPackage = "com.microsoft.bing",
            labelPrefix = "Bing",
            cloneIndex = 6,
            totalClones = 2,
            percent = 50,
            message = "building",
            finished = false,
            success = false,
            mutatedPackage = null,
            sessionId = -1,
            stepIndex = 1
        )
        assertEquals(6, ev.cloneIndex)
        assertEquals(1, ev.stepIndex)
        assertEquals(2, ev.totalClones)
    }

    @Test
    fun cloneService_defaultMutated_formatsZeroPaddedSuffix() {
        assertEquals("com.microsoft.bing.cf001", CloneService.defaultMutated("com.microsoft.bing", 1))
        assertEquals("com.microsoft.bing.cf012", CloneService.defaultMutated("com.microsoft.bing", 12))
        assertEquals("com.microsoft.bing.cf123", CloneService.defaultMutated("com.microsoft.bing", 123))
    }

    @Test
    fun serverEndpoints_useCanonicalEbotplusApiOrigin() {
        assertEquals("https://api.ebotplus.online", LicenseManager.SERVER_URL)
        assertEquals("https://api.ebotplus.online/api/public/cloner/manifest", ClonerUpdater.MANIFEST_URL)
        assertFalse(LicenseManager.SERVER_URL.contains("onrender.com", ignoreCase = true))
        assertFalse(ClonerUpdater.MANIFEST_URL.contains("onrender.com", ignoreCase = true))
    }
}
