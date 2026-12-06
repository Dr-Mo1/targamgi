// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile.tv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TvMissingPolicyTest {

    @Test
    fun noAlertWhenPhoneOnlyOrDemoOrTvConnected() {
        val tv = InstalledTv(TvBrand.ANDROID_TV, "192.168.1.50", version = null)

        assertEquals(
            TvMissingAlert.None,
            TvMissingPolicy.decide(
                showsOnTv = false, demo = false, running = true, elapsedMs = 20_000L,
                connectedTvs = 0, installedTv = tv, tvName = "Android TV",
                savedBrand = TvBrand.ANDROID_TV, samsungAppSeenHost = null, tvAppEverConnected = false,
            ),
        )
        assertEquals(
            TvMissingAlert.None,
            TvMissingPolicy.decide(
                showsOnTv = true, demo = true, running = true, elapsedMs = 20_000L,
                connectedTvs = 0, installedTv = tv, tvName = "Android TV",
                savedBrand = TvBrand.ANDROID_TV, samsungAppSeenHost = null, tvAppEverConnected = false,
            ),
        )
        assertEquals(
            TvMissingAlert.None,
            TvMissingPolicy.decide(
                showsOnTv = true, demo = false, running = true, elapsedMs = 20_000L,
                connectedTvs = 1, installedTv = tv, tvName = "Android TV",
                savedBrand = TvBrand.ANDROID_TV, samsungAppSeenHost = null, tvAppEverConnected = false,
            ),
        )
        assertEquals(
            TvMissingAlert.None,
            TvMissingPolicy.decide(
                showsOnTv = true, demo = false, running = false, elapsedMs = 0L,
                connectedTvs = 1, installedTv = tv, tvName = "Android TV",
                savedBrand = TvBrand.ANDROID_TV, samsungAppSeenHost = null, tvAppEverConnected = false,
            ),
        )
    }

    @Test
    fun noTvConfiguredDefersToSubtitlePlaceTileWhenIdleAndAlertsAfterWaitWhenRunning() {
        assertEquals(
            TvMissingAlert.None,
            TvMissingPolicy.decide(
                showsOnTv = true, demo = false, running = false, elapsedMs = 0L,
                connectedTvs = 0, installedTv = null, tvName = null,
                savedBrand = null, samsungAppSeenHost = null, tvAppEverConnected = false,
            ),
        )
        assertEquals(
            TvMissingAlert.None,
            TvMissingPolicy.decide(
                showsOnTv = true, demo = false, running = true, elapsedMs = TvMissingPolicy.RUNNING_WAIT_MS - 1L,
                connectedTvs = 0, installedTv = null, tvName = null,
                savedBrand = null, samsungAppSeenHost = null, tvAppEverConnected = false,
            ),
        )
        assertEquals(
            TvMissingAlert.InstallOrSetup(brand = null),
            TvMissingPolicy.decide(
                showsOnTv = true, demo = false, running = true, elapsedMs = TvMissingPolicy.RUNNING_WAIT_MS,
                connectedTvs = 0, installedTv = null, tvName = null,
                savedBrand = null, samsungAppSeenHost = null, tvAppEverConnected = false,
            ),
        )
    }

    @Test
    fun androidTvWithoutInstalledAppAlertsOnIdleAndAfterWaitWhenRunning() {
        // Manual Android TV choice (host blank -> installedTv == null, tvName + savedBrand set)
        assertEquals(
            TvMissingAlert.InstallOrSetup(TvBrand.ANDROID_TV),
            TvMissingPolicy.decide(
                showsOnTv = true, demo = false, running = false, elapsedMs = 0L,
                connectedTvs = 0, installedTv = null, tvName = "أندرويد تي في",
                savedBrand = TvBrand.ANDROID_TV, samsungAppSeenHost = null, tvAppEverConnected = false,
            ),
        )
        assertEquals(
            TvMissingAlert.None,
            TvMissingPolicy.decide(
                showsOnTv = true, demo = false, running = true, elapsedMs = 3_000L,
                connectedTvs = 0, installedTv = null, tvName = "أندرويد تي في",
                savedBrand = TvBrand.ANDROID_TV, samsungAppSeenHost = null, tvAppEverConnected = false,
            ),
        )
        assertEquals(
            TvMissingAlert.InstallOrSetup(TvBrand.ANDROID_TV),
            TvMissingPolicy.decide(
                showsOnTv = true, demo = false, running = true, elapsedMs = TvMissingPolicy.RUNNING_WAIT_MS,
                connectedTvs = 0, installedTv = null, tvName = "أندرويد تي في",
                savedBrand = TvBrand.ANDROID_TV, samsungAppSeenHost = null, tvAppEverConnected = false,
            ),
        )

        // Discovered Android TV tapped on TargetScreen (installedTv.version == null)
        val discoveredAndroid = InstalledTv(TvBrand.ANDROID_TV, "192.168.1.20", version = null)
        assertEquals(
            TvMissingAlert.InstallOrSetup(TvBrand.ANDROID_TV),
            TvMissingPolicy.decide(
                showsOnTv = true, demo = false, running = false, elapsedMs = 0L,
                connectedTvs = 0, installedTv = discoveredAndroid, tvName = "Living Room",
                savedBrand = TvBrand.ANDROID_TV, samsungAppSeenHost = null, tvAppEverConnected = false,
            ),
        )
        assertEquals(
            TvMissingAlert.InstallOrSetup(TvBrand.ANDROID_TV),
            TvMissingPolicy.decide(
                showsOnTv = true, demo = false, running = true, elapsedMs = TvMissingPolicy.RUNNING_WAIT_MS,
                connectedTvs = 0, installedTv = discoveredAndroid, tvName = "Living Room",
                savedBrand = TvBrand.ANDROID_TV, samsungAppSeenHost = null, tvAppEverConnected = false,
            ),
        )
    }

    @Test
    fun lgAndSamsungWithoutInstalledAppAlertWithBrandOnIdleAndRunningAfterWait() {
        for (brand in listOf(TvBrand.LG, TvBrand.SAMSUNG)) {
            val tv = InstalledTv(brand, "192.168.1.30", version = null)
            assertEquals(
                TvMissingAlert.InstallOrSetup(brand),
                TvMissingPolicy.decide(
                    showsOnTv = true, demo = false, running = false, elapsedMs = 0L,
                    connectedTvs = 0, installedTv = tv, tvName = brand.name,
                    savedBrand = brand, samsungAppSeenHost = null, tvAppEverConnected = false,
                ),
            )
            assertEquals(
                TvMissingAlert.None,
                TvMissingPolicy.decide(
                    showsOnTv = true, demo = false, running = true, elapsedMs = TvMissingPolicy.RUNNING_WAIT_MS - 500L,
                    connectedTvs = 0, installedTv = tv, tvName = brand.name,
                    savedBrand = brand, samsungAppSeenHost = null, tvAppEverConnected = false,
                ),
            )
            assertEquals(
                TvMissingAlert.InstallOrSetup(brand),
                TvMissingPolicy.decide(
                    showsOnTv = true, demo = false, running = true, elapsedMs = TvMissingPolicy.RUNNING_WAIT_MS,
                    connectedTvs = 0, installedTv = tv, tvName = brand.name,
                    savedBrand = brand, samsungAppSeenHost = null, tvAppEverConnected = false,
                ),
            )
        }
    }

    @Test
    fun knownInstalledTvShowsNothingWhenIdleAndOpenInstalledAfterWaitWhenRunning() {
        val versionedLg = InstalledTv(TvBrand.LG, "192.168.1.40", version = "1.0.5")
        val seenSamsung = InstalledTv(TvBrand.SAMSUNG, "192.168.1.41", version = null)
        val connectedAndroid = InstalledTv(TvBrand.ANDROID_TV, "192.168.1.42", version = null)

        assertTrue(TvMissingPolicy.isAppKnownInstalled(versionedLg, null, false))
        assertTrue(TvMissingPolicy.isAppKnownInstalled(seenSamsung, "192.168.1.41", false))
        assertFalse(TvMissingPolicy.isAppKnownInstalled(seenSamsung, "192.168.1.99", false))
        assertTrue(TvMissingPolicy.isAppKnownInstalled(connectedAndroid, null, true))

        // Idle: app already known installed -> no nag card
        assertEquals(
            TvMissingAlert.None,
            TvMissingPolicy.decide(
                showsOnTv = true, demo = false, running = false, elapsedMs = 0L,
                connectedTvs = 0, installedTv = versionedLg, tvName = "LG",
                savedBrand = TvBrand.LG, samsungAppSeenHost = null, tvAppEverConnected = false,
            ),
        )
        // Running before short wait -> no flash while auto-launch connects
        assertEquals(
            TvMissingAlert.None,
            TvMissingPolicy.decide(
                showsOnTv = true, demo = false, running = true, elapsedMs = TvMissingPolicy.RUNNING_WAIT_MS - 1L,
                connectedTvs = 0, installedTv = versionedLg, tvName = "LG",
                savedBrand = TvBrand.LG, samsungAppSeenHost = null, tvAppEverConnected = false,
            ),
        )
        // Running after short wait -> OpenInstalled for each known-installed signal
        assertEquals(
            TvMissingAlert.OpenInstalled(versionedLg),
            TvMissingPolicy.decide(
                showsOnTv = true, demo = false, running = true, elapsedMs = TvMissingPolicy.RUNNING_WAIT_MS,
                connectedTvs = 0, installedTv = versionedLg, tvName = "LG",
                savedBrand = TvBrand.LG, samsungAppSeenHost = null, tvAppEverConnected = false,
            ),
        )
        assertEquals(
            TvMissingAlert.OpenInstalled(seenSamsung),
            TvMissingPolicy.decide(
                showsOnTv = true, demo = false, running = true, elapsedMs = TvMissingPolicy.RUNNING_WAIT_MS,
                connectedTvs = 0, installedTv = seenSamsung, tvName = "Samsung",
                savedBrand = TvBrand.SAMSUNG, samsungAppSeenHost = "192.168.1.41", tvAppEverConnected = false,
            ),
        )
        assertEquals(
            TvMissingAlert.OpenInstalled(connectedAndroid),
            TvMissingPolicy.decide(
                showsOnTv = true, demo = false, running = true, elapsedMs = TvMissingPolicy.RUNNING_WAIT_MS,
                connectedTvs = 0, installedTv = connectedAndroid, tvName = "Android TV",
                savedBrand = TvBrand.ANDROID_TV, samsungAppSeenHost = null, tvAppEverConnected = true,
            ),
        )
    }
}
