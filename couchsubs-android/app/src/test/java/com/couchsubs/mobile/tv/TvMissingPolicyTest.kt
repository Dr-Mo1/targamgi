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
                savedBrand = TvBrand.ANDROID_TV, samsungAppSeenHost = null,
                knownTvHosts = emptySet(), unaddressedTvConnected = false,
            ),
        )
        assertEquals(
            TvMissingAlert.None,
            TvMissingPolicy.decide(
                showsOnTv = true, demo = true, running = true, elapsedMs = 20_000L,
                connectedTvs = 0, installedTv = tv, tvName = "Android TV",
                savedBrand = TvBrand.ANDROID_TV, samsungAppSeenHost = null,
                knownTvHosts = emptySet(), unaddressedTvConnected = false,
            ),
        )
        assertEquals(
            TvMissingAlert.None,
            TvMissingPolicy.decide(
                showsOnTv = true, demo = false, running = true, elapsedMs = 20_000L,
                connectedTvs = 1, installedTv = tv, tvName = "Android TV",
                savedBrand = TvBrand.ANDROID_TV, samsungAppSeenHost = null,
                knownTvHosts = emptySet(), unaddressedTvConnected = false,
            ),
        )
        assertEquals(
            TvMissingAlert.None,
            TvMissingPolicy.decide(
                showsOnTv = true, demo = false, running = false, elapsedMs = 0L,
                connectedTvs = 1, installedTv = tv, tvName = "Android TV",
                savedBrand = TvBrand.ANDROID_TV, samsungAppSeenHost = null,
                knownTvHosts = emptySet(), unaddressedTvConnected = false,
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
                savedBrand = null, samsungAppSeenHost = null,
                knownTvHosts = emptySet(), unaddressedTvConnected = false,
            ),
        )
        assertEquals(
            TvMissingAlert.None,
            TvMissingPolicy.decide(
                showsOnTv = true, demo = false, running = true, elapsedMs = TvMissingPolicy.RUNNING_WAIT_MS - 1L,
                connectedTvs = 0, installedTv = null, tvName = null,
                savedBrand = null, samsungAppSeenHost = null,
                knownTvHosts = emptySet(), unaddressedTvConnected = false,
            ),
        )
        assertEquals(
            TvMissingAlert.InstallOrSetup(brand = null),
            TvMissingPolicy.decide(
                showsOnTv = true, demo = false, running = true, elapsedMs = TvMissingPolicy.RUNNING_WAIT_MS,
                connectedTvs = 0, installedTv = null, tvName = null,
                savedBrand = null, samsungAppSeenHost = null,
                knownTvHosts = emptySet(), unaddressedTvConnected = false,
            ),
        )
    }

    @Test
    fun neverInstalledAndroidTvAlertsOnIdleAndAfterWaitWhenRunning() {
        // Fresh install already ran upgrade seed with installedTv == null
        val seeded = TvMissingPolicy.seedKnownHostsForUpgrade(
            alreadySeeded = false,
            installedTv = null,
            samsungAppSeenHost = null,
        )
        assertTrue(seeded.isEmpty())

        // Manual Android TV choice (host blank -> installedTv == null, tvName + savedBrand set)
        assertEquals(
            TvMissingAlert.InstallOrSetup(TvBrand.ANDROID_TV),
            TvMissingPolicy.decide(
                showsOnTv = true, demo = false, running = false, elapsedMs = 0L,
                connectedTvs = 0, installedTv = null, tvName = "أندرويد تي في",
                savedBrand = TvBrand.ANDROID_TV, samsungAppSeenHost = null,
                knownTvHosts = seeded, unaddressedTvConnected = false,
            ),
        )
        assertEquals(
            TvMissingAlert.None,
            TvMissingPolicy.decide(
                showsOnTv = true, demo = false, running = true, elapsedMs = 3_000L,
                connectedTvs = 0, installedTv = null, tvName = "أندرويد تي في",
                savedBrand = TvBrand.ANDROID_TV, samsungAppSeenHost = null,
                knownTvHosts = seeded, unaddressedTvConnected = false,
            ),
        )
        assertEquals(
            TvMissingAlert.InstallOrSetup(TvBrand.ANDROID_TV),
            TvMissingPolicy.decide(
                showsOnTv = true, demo = false, running = true, elapsedMs = TvMissingPolicy.RUNNING_WAIT_MS,
                connectedTvs = 0, installedTv = null, tvName = "أندرويد تي في",
                savedBrand = TvBrand.ANDROID_TV, samsungAppSeenHost = null,
                knownTvHosts = seeded, unaddressedTvConnected = false,
            ),
        )

        // Discovered Android TV tapped on TargetScreen without installing (alreadySeeded = true)
        val discoveredAndroid = InstalledTv(TvBrand.ANDROID_TV, "192.168.1.20", version = null)
        val afterSeedAlreadyRan = TvMissingPolicy.seedKnownHostsForUpgrade(
            alreadySeeded = true,
            installedTv = discoveredAndroid,
            samsungAppSeenHost = null,
            existingKnownHosts = seeded,
        )
        assertTrue(afterSeedAlreadyRan.isEmpty())
        assertEquals(
            TvMissingAlert.InstallOrSetup(TvBrand.ANDROID_TV),
            TvMissingPolicy.decide(
                showsOnTv = true, demo = false, running = false, elapsedMs = 0L,
                connectedTvs = 0, installedTv = discoveredAndroid, tvName = "Living Room",
                savedBrand = TvBrand.ANDROID_TV, samsungAppSeenHost = null,
                knownTvHosts = afterSeedAlreadyRan, unaddressedTvConnected = false,
            ),
        )
        assertEquals(
            TvMissingAlert.InstallOrSetup(TvBrand.ANDROID_TV),
            TvMissingPolicy.decide(
                showsOnTv = true, demo = false, running = true, elapsedMs = TvMissingPolicy.RUNNING_WAIT_MS,
                connectedTvs = 0, installedTv = discoveredAndroid, tvName = "Living Room",
                savedBrand = TvBrand.ANDROID_TV, samsungAppSeenHost = null,
                knownTvHosts = afterSeedAlreadyRan, unaddressedTvConnected = false,
            ),
        )
    }

    @Test
    fun neverInstalledLgAndSamsungAlertWithBrandOnIdleAndRunningAfterWait() {
        for (brand in listOf(TvBrand.LG, TvBrand.SAMSUNG)) {
            val tv = InstalledTv(brand, "192.168.1.30", version = null)
            assertEquals(
                TvMissingAlert.InstallOrSetup(brand),
                TvMissingPolicy.decide(
                    showsOnTv = true, demo = false, running = false, elapsedMs = 0L,
                    connectedTvs = 0, installedTv = tv, tvName = brand.name,
                    savedBrand = brand, samsungAppSeenHost = null,
                    knownTvHosts = emptySet(), unaddressedTvConnected = false,
                ),
            )
            assertEquals(
                TvMissingAlert.None,
                TvMissingPolicy.decide(
                    showsOnTv = true, demo = false, running = true, elapsedMs = TvMissingPolicy.RUNNING_WAIT_MS - 500L,
                    connectedTvs = 0, installedTv = tv, tvName = brand.name,
                    savedBrand = brand, samsungAppSeenHost = null,
                    knownTvHosts = emptySet(), unaddressedTvConnected = false,
                ),
            )
            assertEquals(
                TvMissingAlert.InstallOrSetup(brand),
                TvMissingPolicy.decide(
                    showsOnTv = true, demo = false, running = true, elapsedMs = TvMissingPolicy.RUNNING_WAIT_MS,
                    connectedTvs = 0, installedTv = tv, tvName = brand.name,
                    savedBrand = brand, samsungAppSeenHost = null,
                    knownTvHosts = emptySet(), unaddressedTvConnected = false,
                ),
            )
        }
    }

    @Test
    fun upgraderWithLgConfiguredAndMissingPrefGetsSeededNoIdleCardAndOpenInstalledWhenRunning() {
        val lgTv = InstalledTv(TvBrand.LG, "192.168.1.30", version = null)
        // Upgrader from <= 1.0.65: installedTv is non-null, version is blank, knownHosts pref is missing
        val seededHosts = TvMissingPolicy.seedKnownHostsForUpgrade(
            alreadySeeded = false,
            installedTv = lgTv,
            samsungAppSeenHost = null,
            existingKnownHosts = emptySet(),
        )
        assertEquals(setOf("192.168.1.30"), seededHosts)

        // Idle home screen BEFORE pressing Start -> no install / developer-code card
        assertEquals(
            TvMissingAlert.None,
            TvMissingPolicy.decide(
                showsOnTv = true, demo = false, running = false, elapsedMs = 0L,
                connectedTvs = 0, installedTv = lgTv, tvName = "LG WebOS",
                savedBrand = TvBrand.LG, samsungAppSeenHost = null,
                knownTvHosts = seededHosts, unaddressedTvConnected = false,
            ),
        )
        // Running after wait when TV app is closed / not yet connected -> OpenInstalled (not InstallOrSetup)
        assertEquals(
            TvMissingAlert.OpenInstalled(lgTv),
            TvMissingPolicy.decide(
                showsOnTv = true, demo = false, running = true, elapsedMs = TvMissingPolicy.RUNNING_WAIT_MS,
                connectedTvs = 0, installedTv = lgTv, tvName = "LG WebOS",
                savedBrand = TvBrand.LG, samsungAppSeenHost = null,
                knownTvHosts = seededHosts, unaddressedTvConnected = false,
            ),
        )
    }

    @Test
    fun perHostPersistenceRemembersKnownTvAndStillAlertsWhenSwitchingToNewTv() {
        val lgTv = InstalledTv(TvBrand.LG, "192.168.1.30", version = null)
        val newSamsung = InstalledTv(TvBrand.SAMSUNG, "192.168.1.99", version = null)

        // LG connected once -> host is remembered (normalized)
        val knownHosts = TvMissingPolicy.recordKnownHost(emptySet(), " 192.168.1.30 ")
        assertTrue(TvMissingPolicy.isAppKnownInstalled(lgTv, null, knownHosts, unaddressedTvConnected = false))
        // Switching to a different TV host must NOT inherit LG's known status
        assertFalse(TvMissingPolicy.isAppKnownInstalled(newSamsung, null, knownHosts, unaddressedTvConnected = true))

        assertEquals(
            TvMissingAlert.InstallOrSetup(TvBrand.SAMSUNG),
            TvMissingPolicy.decide(
                showsOnTv = true, demo = false, running = false, elapsedMs = 0L,
                connectedTvs = 0, installedTv = newSamsung, tvName = "Bedroom Samsung",
                savedBrand = TvBrand.SAMSUNG, samsungAppSeenHost = null,
                knownTvHosts = knownHosts, unaddressedTvConnected = true,
            ),
        )
        assertEquals(
            TvMissingAlert.InstallOrSetup(TvBrand.SAMSUNG),
            TvMissingPolicy.decide(
                showsOnTv = true, demo = false, running = true, elapsedMs = TvMissingPolicy.RUNNING_WAIT_MS,
                connectedTvs = 0, installedTv = newSamsung, tvName = "Bedroom Samsung",
                savedBrand = TvBrand.SAMSUNG, samsungAppSeenHost = null,
                knownTvHosts = knownHosts, unaddressedTvConnected = true,
            ),
        )

        // Switching back to the previously working LG still requires no reinstall card
        assertEquals(
            TvMissingAlert.None,
            TvMissingPolicy.decide(
                showsOnTv = true, demo = false, running = false, elapsedMs = 0L,
                connectedTvs = 0, installedTv = lgTv, tvName = "Living Room LG",
                savedBrand = TvBrand.LG, samsungAppSeenHost = null,
                knownTvHosts = knownHosts, unaddressedTvConnected = false,
            ),
        )
        assertEquals(
            TvMissingAlert.OpenInstalled(lgTv),
            TvMissingPolicy.decide(
                showsOnTv = true, demo = false, running = true, elapsedMs = TvMissingPolicy.RUNNING_WAIT_MS,
                connectedTvs = 0, installedTv = lgTv, tvName = "Living Room LG",
                savedBrand = TvBrand.LG, samsungAppSeenHost = null,
                knownTvHosts = knownHosts, unaddressedTvConnected = false,
            ),
        )
    }

    @Test
    fun knownInstalledTvShowsNothingWhenIdleAndOpenInstalledAfterWaitWhenRunning() {
        val versionedLg = InstalledTv(TvBrand.LG, "192.168.1.40", version = "1.0.5")
        val seenSamsung = InstalledTv(TvBrand.SAMSUNG, "192.168.1.41", version = null)
        val connectedAndroid = InstalledTv(TvBrand.ANDROID_TV, "192.168.1.42", version = null)

        assertTrue(TvMissingPolicy.isAppKnownInstalled(versionedLg, null, emptySet(), false))
        assertTrue(TvMissingPolicy.isAppKnownInstalled(seenSamsung, "192.168.1.41", emptySet(), false))
        assertFalse(TvMissingPolicy.isAppKnownInstalled(seenSamsung, "192.168.1.99", emptySet(), false))
        assertTrue(TvMissingPolicy.isAppKnownInstalled(connectedAndroid, null, setOf("192.168.1.42"), false))
        assertFalse(TvMissingPolicy.isAppKnownInstalled(connectedAndroid, null, setOf("192.168.1.99"), false))
        // Manual Android TV without saved host uses unaddressedTvConnected fallback
        assertTrue(TvMissingPolicy.isAppKnownInstalled(null, null, emptySet(), true))
        assertFalse(TvMissingPolicy.isAppKnownInstalled(null, null, setOf("192.168.1.42"), false))

        // Idle: app already known installed -> no nag card
        assertEquals(
            TvMissingAlert.None,
            TvMissingPolicy.decide(
                showsOnTv = true, demo = false, running = false, elapsedMs = 0L,
                connectedTvs = 0, installedTv = versionedLg, tvName = "LG",
                savedBrand = TvBrand.LG, samsungAppSeenHost = null,
                knownTvHosts = emptySet(), unaddressedTvConnected = false,
            ),
        )
        assertEquals(
            TvMissingAlert.None,
            TvMissingPolicy.decide(
                showsOnTv = true, demo = false, running = false, elapsedMs = 0L,
                connectedTvs = 0, installedTv = null, tvName = "أندرويد تي في",
                savedBrand = TvBrand.ANDROID_TV, samsungAppSeenHost = null,
                knownTvHosts = emptySet(), unaddressedTvConnected = true,
            ),
        )
        // Running before short wait -> no flash while auto-launch connects
        assertEquals(
            TvMissingAlert.None,
            TvMissingPolicy.decide(
                showsOnTv = true, demo = false, running = true, elapsedMs = TvMissingPolicy.RUNNING_WAIT_MS - 1L,
                connectedTvs = 0, installedTv = versionedLg, tvName = "LG",
                savedBrand = TvBrand.LG, samsungAppSeenHost = null,
                knownTvHosts = emptySet(), unaddressedTvConnected = false,
            ),
        )
        // Running after short wait -> OpenInstalled for each known-installed signal
        assertEquals(
            TvMissingAlert.OpenInstalled(versionedLg),
            TvMissingPolicy.decide(
                showsOnTv = true, demo = false, running = true, elapsedMs = TvMissingPolicy.RUNNING_WAIT_MS,
                connectedTvs = 0, installedTv = versionedLg, tvName = "LG",
                savedBrand = TvBrand.LG, samsungAppSeenHost = null,
                knownTvHosts = emptySet(), unaddressedTvConnected = false,
            ),
        )
        assertEquals(
            TvMissingAlert.OpenInstalled(seenSamsung),
            TvMissingPolicy.decide(
                showsOnTv = true, demo = false, running = true, elapsedMs = TvMissingPolicy.RUNNING_WAIT_MS,
                connectedTvs = 0, installedTv = seenSamsung, tvName = "Samsung",
                savedBrand = TvBrand.SAMSUNG, samsungAppSeenHost = "192.168.1.41",
                knownTvHosts = emptySet(), unaddressedTvConnected = false,
            ),
        )
        assertEquals(
            TvMissingAlert.OpenInstalled(connectedAndroid),
            TvMissingPolicy.decide(
                showsOnTv = true, demo = false, running = true, elapsedMs = TvMissingPolicy.RUNNING_WAIT_MS,
                connectedTvs = 0, installedTv = connectedAndroid, tvName = "Android TV",
                savedBrand = TvBrand.ANDROID_TV, samsungAppSeenHost = null,
                knownTvHosts = setOf("192.168.1.42"), unaddressedTvConnected = false,
            ),
        )
    }
}
