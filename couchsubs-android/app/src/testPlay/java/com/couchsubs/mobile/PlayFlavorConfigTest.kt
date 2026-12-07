// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayFlavorConfigTest {
    @Test
    fun playFlavorDisablesSelfUpdaterAndSetsPlayFlag() {
        assertTrue(BuildConfig.IS_PLAY_BUILD)
        assertEquals("", BuildConfig.UPDATE_URL)
        assertEquals("", BuildConfig.UPDATE_FALLBACK_URL)
    }
}
