// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WebsiteFlavorConfigTest {
    @Test
    fun websiteFlavorKeepsSelfUpdaterAndNonPlayFlag() {
        assertFalse(BuildConfig.IS_PLAY_BUILD)
        assertTrue(BuildConfig.UPDATE_URL.isNotBlank())
        assertTrue(BuildConfig.UPDATE_FALLBACK_URL.isNotBlank())
    }
}
