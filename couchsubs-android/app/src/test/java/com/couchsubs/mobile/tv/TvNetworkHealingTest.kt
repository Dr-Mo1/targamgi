// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile.tv

import com.couchsubs.mobile.account.ActivityEvent
import com.couchsubs.mobile.account.ActivityQueue
import com.couchsubs.mobile.account.SetupTelemetry
import com.couchsubs.mobile.remoteplay.ConsoleDiscovery
import com.couchsubs.mobile.remoteplay.LocalIpv4
import com.couchsubs.mobile.service.WifiChangeTracker
import com.couchsubs.mobile.ui.NetworkAddressCandidate
import com.couchsubs.mobile.ui.phoneLocalNetwork
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class TvNetworkHealingTest {
    @Test
    fun rejectsMediaTekCellularAndNonLanInterfaces() {
        for (bad in listOf("ccmni0", "ccmni2", "rmnet_data0", "r_rmnet0", "tun0", "wg0", "p2p-wlan0-0", "swlan0", "ap0", "dummy0", "lo", "clat4", "v4-rmnet_data1", "pdp0", "ims0")) {
            assertFalse("expected $bad to be rejected", ConsoleDiscovery.isLanInterfaceName(bad))
        }
        for (good in listOf("wlan0", "wlan1", "eth0", "en0")) {
            assertTrue("expected $good to be allowed", ConsoleDiscovery.isLanInterfaceName(good))
        }

        // Regression for Xiaomi 23078PND5G (MediaTek): ccmni2 10.128.48.29/8 must never be picked as LAN Wi-Fi IP.
        val cellularOnly = listOf(LocalIpv4("10.128.48.29", 8, "ccmni2"))
        assertNull(ConsoleDiscovery.pickLocalNetwork(cellularOnly))

        val hotspotOnly = listOf(LocalIpv4("192.168.43.1", 24, "ap0"))
        assertEquals(hotspotOnly.first(), ConsoleDiscovery.pickLocalNetwork(hotspotOnly))

        val mixed = listOf(
            LocalIpv4("10.128.48.29", 8, "ccmni2"),
            LocalIpv4("192.168.49.1", 24, "p2p-wlan0-0"),
            LocalIpv4("192.168.1.50", 24, "eth0"),
            LocalIpv4("192.168.1.12", 24, "wlan0"),
        )
        assertEquals(LocalIpv4("192.168.1.12", 24, "wlan0"), ConsoleDiscovery.pickLocalNetwork(mixed))
    }

    @Test
    fun phoneLocalNetworkCarriesRealPrefixLengthAndSkipsVpnAndCellular() {
        val wifiAddr = InetAddress.getByName("192.168.0.102")
        val vpnAddr = InetAddress.getByName("10.8.0.2")
        val cellAddr = InetAddress.getByName("10.128.48.29")
        val networks = listOf(
            NetworkAddressCandidate(isWifi = false, isEthernet = false, isVpn = false, addresses = listOf(cellAddr), prefixLengths = mapOf(cellAddr to 8), interfaceName = "ccmni2"),
            NetworkAddressCandidate(isWifi = true, isEthernet = false, isVpn = true, addresses = listOf(vpnAddr), prefixLengths = mapOf(vpnAddr to 32), interfaceName = "tun0"),
            NetworkAddressCandidate(isWifi = true, isEthernet = false, isVpn = false, addresses = listOf(wifiAddr), prefixLengths = mapOf(wifiAddr to 23), interfaceName = "wlan0"),
        )
        assertEquals(LocalIpv4("192.168.0.102", 23, "wlan0"), phoneLocalNetwork(networks))
    }

    @Test
    fun subnetDecisionRespectsRealCidrPrefixAndNeverFalseAlarms() {
        // Standard /24: 192.168.0.x vs 192.168.1.x are different subnets.
        assertEquals(TvNetworkDecision.OTHER, TvOpenProblem.networkDecision("192.168.1.20", LocalIpv4("192.168.0.102", 24)))
        assertTrue(TvOpenProblem.otherNetwork("192.168.1.20", LocalIpv4("192.168.0.102", 24)))
        assertEquals(TvNetworkDecision.SAME, TvOpenProblem.networkDecision("192.168.1.20", LocalIpv4("192.168.1.12", 24)))
        assertFalse(TvOpenProblem.otherNetwork("192.168.1.20", LocalIpv4("192.168.1.12", 24)))

        // Real /23 router (192.168.0.0 - 192.168.1.255): MUST NOT falsely warn "other network".
        assertEquals(TvNetworkDecision.SAME, TvOpenProblem.networkDecision("192.168.1.20", LocalIpv4("192.168.0.102", 23)))
        assertFalse(TvOpenProblem.otherNetwork("192.168.1.20", LocalIpv4("192.168.0.102", 23)))
        assertEquals(TvNetworkDecision.OTHER, TvOpenProblem.networkDecision("192.168.2.20", LocalIpv4("192.168.0.102", 23)))

        // Real /22 and /16 LANs.
        assertEquals(TvNetworkDecision.SAME, TvOpenProblem.networkDecision("192.168.3.50", LocalIpv4("192.168.0.102", 22)))
        assertEquals(TvNetworkDecision.SAME, TvOpenProblem.networkDecision("10.0.5.10", LocalIpv4("10.0.1.20", 16)))

        // Missing phone IP, non-IP hostname, public IP, or /32 point-to-point tunnel -> UNKNOWN (never false warning).
        assertEquals(TvNetworkDecision.UNKNOWN, TvOpenProblem.networkDecisionFor("192.168.1.20", null))
        assertEquals(TvNetworkDecision.UNKNOWN, TvOpenProblem.networkDecision("lgwebostv.local", LocalIpv4("192.168.1.12", 24)))
        assertEquals(TvNetworkDecision.UNKNOWN, TvOpenProblem.networkDecision("192.168.1.20", LocalIpv4("192.168.1.12", 32)))
        assertEquals(TvNetworkDecision.UNKNOWN, TvOpenProblem.networkDecision("8.8.8.8", LocalIpv4("192.168.1.12", 24)))
        assertFalse(TvOpenProblem.otherNetwork("192.168.1.20", LocalIpv4("192.168.1.12", 32)))
        assertFalse(TvOpenProblem.isOtherNetwork("192.168.1.20", null))
    }

    @Test
    fun wifiChangeTrackerTriggersReconnectWhenIpv4SubnetChangesOnSameHandle() {
        val tracker = WifiChangeTracker(hadWifiAtStart = true, initialIpv4 = "192.168.0.102")
        assertFalse(tracker.onAvailable(100L))
        assertFalse(tracker.onLinkAddressChanged("192.168.0.102"))
        // Router handoff or DHCP lease change on same handle -> must re-check and reconnect.
        assertTrue(tracker.onLinkAddressChanged("192.168.1.12"))
        assertFalse(tracker.onLinkAddressChanged("192.168.1.12"))
        assertFalse(tracker.onLinkAddressChanged(null))
    }

    @Test
    fun tvRelocationHealsStaleHostAcrossSubnetOrDhcpChangeWithoutGuessing() {
        val savedLg = InstalledTv(TvBrand.LG, "192.168.1.20")
        val phoneOn0 = LocalIpv4("192.168.0.102", 24, "wlan0")
        val phoneOn1 = LocalIpv4("192.168.1.12", 24, "wlan0")

        assertTrue(TvRelocation.shouldRediscover(savedLg, phoneOn0, null))
        assertTrue(TvRelocation.shouldRediscover(savedLg, phoneOn1, TvOpenProblem.UNREACHABLE))
        assertTrue(TvRelocation.shouldRediscover(savedLg, phoneOn1, TvOpenProblem.DEBUG_OFF))
        assertFalse(TvRelocation.shouldRediscover(savedLg, phoneOn1, null))
        assertFalse(TvRelocation.shouldRediscover(savedLg, phoneOn1, TvOpenProblem.NOT_PAIRED))

        // TV moved to 192.168.0.45 on phone's current Wi-Fi -> auto-relocates.
        val movedLg = FoundTv("[LG] webOS TV", "192.168.0.45", TvBrand.LG)
        val otherBrand = FoundTv("Samsung QLED", "192.168.0.46", TvBrand.SAMSUNG)
        assertEquals(movedLg, TvRelocation.pickReplacement(savedLg, "[LG] webOS TV", listOf(otherBrand, movedLg), phoneOn0))

        // If saved host itself still answered discovery, do not relocate.
        assertNull(TvRelocation.pickReplacement(savedLg, "[LG] webOS TV", listOf(FoundTv("[LG] webOS TV", "192.168.1.20", TvBrand.LG)), phoneOn1))

        // Two LGs on the subnet: match unique saved name; otherwise refuse to guess.
        val secondLg = FoundTv("[LG] Bedroom TV", "192.168.0.47", TvBrand.LG)
        assertEquals(movedLg, TvRelocation.pickReplacement(savedLg, "[LG] webOS TV", listOf(movedLg, secondLg), phoneOn0))
        assertNull(TvRelocation.pickReplacement(savedLg, "Unknown TV", listOf(movedLg, secondLg), phoneOn0))

        // Never relocate to a TV on a different subnet than the phone's Wi-Fi.
        assertNull(TvRelocation.pickReplacement(savedLg, "[LG] webOS TV", listOf(FoundTv("[LG] webOS TV", "192.168.2.45", TvBrand.LG)), phoneOn0))

        // Inbound SSE peer host healing.
        assertTrue(TvRelocation.shouldAcceptPeerHost(savedLg, "192.168.0.45", phoneOn0,
            savedHostReachable = false, peerProbe = movedLg))
        assertFalse(TvRelocation.shouldAcceptPeerHost(savedLg, "192.168.0.45", phoneOn0,
            savedHostReachable = true, peerProbe = movedLg))
        assertFalse(TvRelocation.shouldAcceptPeerHost(savedLg, "192.168.1.20", phoneOn1,
            savedHostReachable = false, peerProbe = FoundTv("LG TV", "192.168.1.20", TvBrand.LG)))
        assertFalse(TvRelocation.shouldAcceptPeerHost(savedLg, "192.168.0.45", phoneOn1,
            savedHostReachable = false, peerProbe = movedLg))
        assertFalse(TvRelocation.shouldAcceptPeerHost(savedLg, "8.8.8.8", phoneOn0,
            savedHostReachable = false, peerProbe = FoundTv("LG TV", "8.8.8.8", TvBrand.LG)))

        // A saved name must match even when only one same-brand TV was found.
        assertNull(TvRelocation.pickReplacement(savedLg, "Living Room", listOf(movedLg), phoneOn0))
        // An unnamed unicast probe (generic "LG TV") replaces a named TV only on the saved host's subnet, and only alone.
        val probedLg = FoundTv(TvDiscovery.defaultName(TvBrand.LG), "192.168.1.60", TvBrand.LG)
        assertEquals(probedLg, TvRelocation.pickReplacement(savedLg, "Living Room", listOf(probedLg), phoneOn1))
        assertNull(TvRelocation.pickReplacement(savedLg, "Living Room",
            listOf(probedLg, FoundTv(TvDiscovery.defaultName(TvBrand.LG), "192.168.1.61", TvBrand.LG)), phoneOn1))
        assertNull(TvRelocation.pickReplacement(savedLg, "Living Room",
            listOf(FoundTv(TvDiscovery.defaultName(TvBrand.LG), "192.168.0.60", TvBrand.LG)), phoneOn0))
        // Crossing from the saved /24 to the phone's new /24 also requires that name match.
        assertNull(TvRelocation.pickReplacement(savedLg, null, listOf(movedLg), phoneOn0))
    }

    @Test
    fun widenedTelemetryAndPairScanTrackerProduceValidServerAcceptedEvents() {
        val net23 = SetupTelemetry.netData(
            activeWifi = true, activeCellular = false, activeEthernet = false, activeVpn = false,
            wifiIpv4 = "192.168.0.102", wifiFrequencyMhz = 5180, targetHost = "192.168.1.20",
            includeSameSubnet = true, prefixLength = 23,
        )
        assertEquals(23, net23["prefix"])
        assertEquals(true, net23["same_subnet"])
        assertFalse(net23.values.any { it?.toString()?.contains("192.168") == true })

        val tvDiag = SetupTelemetry.tvNetworkData(
            brand = "LG",
            tvHost = "192.168.1.20",
            phoneIpv4 = "192.168.0.102",
            phonePrefix = 24,
            decision = TvNetworkDecision.OTHER.label,
            relocated = true,
            launchOk = true,
            connected = true,
            deliveryOk = 12,
            deliveryFail = 0,
        )
        assertEquals("lg", tvDiag["brand"])
        assertEquals("192.168.1.20", tvDiag["tv_host"])
        assertEquals("192.168.0.102", tvDiag["phone_ip"])
        assertEquals(24, tvDiag["phone_prefix"])
        assertEquals("other", tvDiag["decision"])
        assertEquals(true, tvDiag["relocated"])
        assertEquals(12, tvDiag["delivery_ok"])
        assertEquals(0, tvDiag["delivery_fail"])

        // Public IPs are never included in tvNetworkData.
        val publicBlocked = SetupTelemetry.tvNetworkData(
            brand = "LG", tvHost = "203.0.113.5", phoneIpv4 = "198.51.100.7",
            phonePrefix = 24, decision = "unknown",
        )
        assertFalse("tv_host" in publicBlocked)
        assertFalse("phone_ip" in publicBlocked)
        val nonRfc1918Blocked = SetupTelemetry.tvNetworkData(
            brand = "LG", tvHost = "100.64.1.5", phoneIpv4 = "169.254.1.7",
            phonePrefix = 24, decision = "unknown",
        )
        assertFalse("tv_host" in nonRfc1918Blocked)
        assertFalse("phone_ip" in nonRfc1918Blocked)

        // Job 5: PS5 pair scan event uses server-accepted "screen" type and logs once per state transition.
        val scanData = SetupTelemetry.pairScanData(found = false, count = 0, net = net23)
        assertEquals("pair_scan", scanData["screen"])
        assertEquals(false, scanData["found"])
        assertEquals(0, scanData["count"])
        val queue = ActivityQueue(null)
        assertTrue(queue.enqueue(ActivityEvent("screen", "2026-12-09T17:30:00Z", scanData)))

        val tracker1 = SetupTelemetry.PairScanLogTracker()
        assertTrue(tracker1.shouldLog(found = false))  // first scan (not found) -> log
        assertFalse(tracker1.shouldLog(found = false)) // repeated empty scan -> do not spam
        assertTrue(tracker1.shouldLog(found = true))   // later found -> log once
        assertFalse(tracker1.shouldLog(found = true))  // duplicate found -> do not spam

        val tracker2 = SetupTelemetry.PairScanLogTracker()
        assertTrue(tracker2.shouldLog(found = true))   // first scan found -> log once
        assertFalse(tracker2.shouldLog(found = true))
    }

    @Test
    fun unicastDiscoveryFingerprintsIdentifyWiredLgAndSamsungTvs() {
        val samsungJson = """{"device":{"name":"[TV] Samsung 65 QLED","type":"Samsung SmartTV"}}"""
        val parsed = TvDiscovery.parseSamsungInfoJson("192.168.100.163", samsungJson)
        assertEquals(FoundTv("[TV] Samsung 65 QLED", "192.168.100.163", TvBrand.SAMSUNG), parsed)
        assertNull(TvDiscovery.parseSamsungInfoJson("192.168.100.1", """{"status":"ok"}"""))

        assertTrue(TvDiscovery.isLgWebOsProbe(port3000Open = true, port3001Open = true))
        assertTrue(TvDiscovery.isLgWebOsProbe(port3000Open = false, port3001Open = true, httpReply = "HTTP/1.1 200 OK\nhello world"))
        assertFalse(TvDiscovery.isLgWebOsProbe(port3000Open = false, port3001Open = true, httpReply = "HTTP/1.1 200 OK\ngeneric"))
        assertTrue(TvDiscovery.isLgWebOsProbe(port3000Open = true, port3001Open = false, httpReply = "HTTP/1.1 200 OK\nHello world"))
        assertFalse(TvDiscovery.isLgWebOsProbe(port3000Open = true, port3001Open = false, httpReply = "HTTP/1.1 200 OK\nReact App"))
        assertFalse(TvDiscovery.isLgWebOsProbe(port3000Open = false, port3001Open = false))

        val ordered = TvDiscovery.orderedSubnetHosts("192.168.1.12", "192.168.1.100")
        assertEquals(listOf("192.168.1.100", "192.168.1.99", "192.168.1.101", "192.168.1.98"), ordered.take(4))
        assertFalse(ordered.contains("192.168.1.12"))
        assertEquals(253, ordered.size)
    }

    @Test
    fun tvRelocationAdoptsUnaddressedOrInboundWiredTv() {
        val phone = LocalIpv4("192.168.1.12", 24, "wlan0")
        val lgEth = FoundTv("LG TV", "192.168.1.55", TvBrand.LG)
        val samEth = FoundTv("Samsung TV", "192.168.1.60", TvBrand.SAMSUNG)

        // When installedTv is null and savedBrand is LG -> adopts the wired LG TV on the phone's subnet.
        assertEquals(lgEth, TvRelocation.pickAdoptableTv(TvBrand.LG, null, listOf(lgEth, samEth), phone))
        // When savedBrand is null and two TVs exist -> does not guess unless savedName matches uniquely.
        assertNull(TvRelocation.pickAdoptableTv(null, null, listOf(lgEth, samEth), phone))
        assertEquals(lgEth, TvRelocation.pickAdoptableTv(null, "LG TV", listOf(lgEth, samEth), phone))
        // Never adopts a TV on another subnet.
        assertNull(TvRelocation.pickAdoptableTv(TvBrand.LG, null, listOf(FoundTv("LG TV", "192.168.2.55", TvBrand.LG)), phone))
        assertNull(TvRelocation.pickAdoptableTv(TvBrand.ANDROID_TV, null,
            listOf(FoundTv("Bedroom Android", "192.168.1.70", TvBrand.ANDROID_TV)), phone))

        // Inbound SSE adoption when installedTv is null.
        assertTrue(TvRelocation.shouldAdoptInboundPeer(null, "192.168.1.55", phone))
        assertFalse(TvRelocation.shouldAdoptInboundPeer(InstalledTv(TvBrand.LG, "192.168.1.20"), "192.168.1.55", phone))
        assertFalse(TvRelocation.shouldAdoptInboundPeer(null, "192.168.2.55", phone))
        assertFalse(TvRelocation.shouldAdoptInboundPeer(null, "8.8.8.8", phone))
    }

    @Test
    fun gta6OnlySettingsAppearOnlyForGta6AndPreserveSavedValue() {
        // Shown for GTA VI (whether active live or remembered from last session).
        assertTrue(com.couchsubs.mobile.core.GameSpecificSettings.showGta6Settings("Grand Theft Auto VI", null))
        assertTrue(com.couchsubs.mobile.core.GameSpecificSettings.showGta6Settings("GTA 6", null))
        assertTrue(com.couchsubs.mobile.core.GameSpecificSettings.showGta6Settings(null, "Grand Theft Auto VI"))

        // Hidden for any other game or unknown game.
        assertFalse(com.couchsubs.mobile.core.GameSpecificSettings.showGta6Settings("Grand Theft Auto V", "Grand Theft Auto VI"))
        assertFalse(com.couchsubs.mobile.core.GameSpecificSettings.showGta6Settings("Red Dead Redemption 2", null))
        assertFalse(com.couchsubs.mobile.core.GameSpecificSettings.showGta6Settings(null, "Elden Ring"))
        assertFalse(com.couchsubs.mobile.core.GameSpecificSettings.showGta6Settings(null, null))

        // Effective playerCharacter applies saved value ("lucia") only for GTA VI; non-GTA-6 games use "auto" without erasing saved preference.
        assertEquals("lucia", com.couchsubs.mobile.core.GameSpecificSettings.effectivePlayerCharacter("lucia", "Grand Theft Auto VI", null))
        assertEquals("auto", com.couchsubs.mobile.core.GameSpecificSettings.effectivePlayerCharacter("lucia", "Red Dead Redemption 2", "Grand Theft Auto VI"))
        assertEquals("jason", com.couchsubs.mobile.core.GameSpecificSettings.effectivePlayerCharacter("jason", null, "GTA 6"))
    }
}
