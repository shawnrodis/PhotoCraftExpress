package com.shawnrodis.photocraftexpress

import com.shawnrodis.photocraftexpress.ui.UpdateChecker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UpdatingBannerTest {
    @Test fun bannerShowsWhileUpdating() {
        assertEquals("Updating to 0.2.11 — downloading…",
            UpdateChecker.updatingBannerText("0.2.11", "downloading"))
        assertEquals("Update 0.2.11 ready — confirm in the system installer",
            UpdateChecker.updatingBannerText("0.2.11", "ready"))
        assertNull(UpdateChecker.updatingBannerText("0.2.11", "idle"))
    }
}
