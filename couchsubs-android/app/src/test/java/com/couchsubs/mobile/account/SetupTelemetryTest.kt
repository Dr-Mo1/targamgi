// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile.account

import com.couchsubs.mobile.remoteplay.PsnLoginFailure
import com.couchsubs.mobile.remoteplay.PsnPageProblem
import com.couchsubs.mobile.remoteplay.RegistrationFailure
import com.couchsubs.mobile.tv.android.AndroidInstallError
import com.couchsubs.mobile.tv.lg.LgInstallError
import com.couchsubs.mobile.tv.lg.LgUnreachableReason
import com.couchsubs.mobile.tv.samsung.SamsungInstallError
import com.couchsubs.mobile.tv.samsung.SamsungRefusal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupTelemetryTest {
    @Test
    fun setupPayloadsContainOnlyBoundedFields() {
        assertTrue(setOf("psn_result", "psn_skip", "pair_result", "tv_install_result").all { it in ActivityRules.ALLOWED_TYPES })
        assertEquals(mapOf("ok" to false, "mode" to "browser", "reason" to "timeout"),
            SetupTelemetry.psnResultData(false, "browser", "timeout"))
        assertEquals(mapOf("ok" to true, "reason" to "ok"), SetupTelemetry.pairResultData(true, "ok"))
        assertEquals(mapOf("brand" to "lg", "ok" to false, "reason" to "dev_off"),
            SetupTelemetry.tvInstallResultData("lg", false, "dev_off"))
    }

    @Test
    fun psnReasonsUseExistingClassifications() {
        assertEquals("http_503", SetupTelemetry.psnPageReason(PsnPageProblem.HTTP, "HTTP 503"))
        assertEquals("blank", SetupTelemetry.psnPageReason(PsnPageProblem.BLANK, "ignored"))
        assertEquals("rate_limited", SetupTelemetry.psnLoginReason(PsnLoginFailure.RATE_LIMITED, 429))
        assertEquals("http_403", SetupTelemetry.psnLoginReason(PsnLoginFailure.HTTP, 403))
    }

    @Test
    fun pairingUsesRegistrationFailureNames() {
        assertEquals("ok", SetupTelemetry.pairReason(null))
        assertEquals("PAIRING_CLOSED", SetupTelemetry.pairReason(RegistrationFailure.PAIRING_CLOSED))
    }

    @Test
    fun tvReasonsPreserveActionableFailureClasses() {
        assertEquals("dev_off", SetupTelemetry.samsungReason(SamsungInstallError.UNREACHABLE, SamsungRefusal.DeveloperModeOff))
        assertEquals("dev_other_ip", SetupTelemetry.samsungReason(SamsungInstallError.UNREACHABLE, SamsungRefusal.OtherHostIp("private")))
        assertEquals("cert", SetupTelemetry.samsungReason(SamsungInstallError.CERTIFICATE_REJECTED))
        assertEquals("dev_off", SetupTelemetry.lgReason(LgInstallError.UNREACHABLE, LgUnreachableReason.DEV_MODE_OFF))
        assertEquals("wrong_passphrase", SetupTelemetry.lgReason(LgInstallError.WRONG_PASSPHRASE))
        assertEquals("not_paired", SetupTelemetry.androidTvReason(AndroidInstallError.NOT_PAIRED))
        assertEquals("cert", SetupTelemetry.androidTvReason(AndroidInstallError.REPLACE_NEEDED))
    }

    @Test
    fun netDataCapturesActiveTransportBandVpnAndOptionalSameSubnet() {
        val wifi5 = SetupTelemetry.netData(
            activeWifi = true, activeCellular = false, activeEthernet = false, activeVpn = false,
            wifiIpv4 = "192.168.1.5", wifiFrequencyMhz = 5180, targetHost = "192.168.1.20", includeSameSubnet = true,
        )
        assertEquals("wifi", wifi5["active"])
        assertEquals(true, wifi5["wifi_ip"])
        assertEquals(5, wifi5["band"])
        assertEquals(false, wifi5["vpn"])
        assertEquals(true, wifi5["same_subnet"])
        assertFalse(wifi5.values.any { it?.toString()?.contains("192.168") == true })

        val wifi24Diff = SetupTelemetry.netData(
            activeWifi = true, activeCellular = false, activeEthernet = false, activeVpn = true,
            wifiIpv4 = "192.168.0.5", wifiFrequencyMhz = 2437, targetHost = "192.168.1.20", includeSameSubnet = true,
        )
        assertEquals("wifi", wifi24Diff["active"])
        assertEquals(2.4, wifi24Diff["band"])
        assertEquals(true, wifi24Diff["vpn"])
        assertEquals(false, wifi24Diff["same_subnet"])

        val wifi6 = SetupTelemetry.netData(
            activeWifi = true, activeCellular = false, activeEthernet = false, activeVpn = false,
            wifiIpv4 = "10.0.0.5", wifiFrequencyMhz = 6115,
        )
        assertEquals(6, wifi6["band"])
        assertFalse("same_subnet" in wifi6)

        val cellular = SetupTelemetry.netData(
            activeWifi = false, activeCellular = true, activeEthernet = false, activeVpn = false,
            wifiIpv4 = null, wifiFrequencyMhz = 2412, targetHost = "192.168.1.20", includeSameSubnet = true,
        )
        assertEquals("cellular", cellular["active"])
        assertEquals(false, cellular["wifi_ip"])
        assertNull(cellular["band"])
        assertEquals(false, cellular["vpn"])
        assertNull(cellular["same_subnet"])

        val eth = SetupTelemetry.netData(
            activeWifi = false, activeCellular = false, activeEthernet = true, activeVpn = false,
            wifiIpv4 = "192.168.1.9",
        )
        assertEquals("ethernet", eth["active"])
        assertEquals(true, eth["wifi_ip"])

        val vpnOnly = SetupTelemetry.netData(
            activeWifi = false, activeCellular = false, activeEthernet = false, activeVpn = true,
            wifiIpv4 = "192.168.1.9",
        )
        assertEquals("vpn", vpnOnly["active"])
        assertEquals(true, vpnOnly["vpn"])

        val none = SetupTelemetry.netData(
            activeWifi = false, activeCellular = false, activeEthernet = false, activeVpn = false,
            wifiIpv4 = null,
        )
        assertEquals("none", none["active"])
        assertEquals(false, none["wifi_ip"])
        assertNull(none["band"])
    }

    @Test
    fun sameSubnetRejectsNonIpv4AndMissingAddresses() {
        assertEquals(true, SetupTelemetry.sameSubnet("192.168.1.20", "192.168.1.5"))
        assertEquals(false, SetupTelemetry.sameSubnet("192.168.2.20", "192.168.1.5"))
        assertNull(SetupTelemetry.sameSubnet("192.168.1.20", null))
        assertNull(SetupTelemetry.sameSubnet(null, "192.168.1.5"))
        assertNull(SetupTelemetry.sameSubnet("ps5.local", "192.168.1.5"))
        assertNull(SetupTelemetry.sameSubnet("999.168.1.20", "192.168.1.5"))
    }

    @Test
    fun sanitizePairDetailStripsIpsLongDigitsAndCapsTo80Chars() {
        val withIpv4 = SetupTelemetry.sanitizePairDetail(
            "Regist connect failed to 192.168.1.20:9295 (errno 101: Network unreachable)",
        )!!
        assertFalse(withIpv4.contains("192.168"))
        assertFalse(withIpv4.contains("9295"))
        assertTrue(withIpv4.contains("101"))
        assertTrue(withIpv4.contains("Network unreachable"))

        val withIpv6 = SetupTelemetry.sanitizePairDetail(
            "connect [fe80::1a2b:3c4d:5e6f:7890%wlan0] and ::ffff:10.199.44.12 pin 12345678",
        )!!
        assertFalse(withIpv6.contains("fe80"))
        assertFalse(withIpv6.contains("10.199"))
        assertFalse(withIpv6.contains("12345678"))
        assertEquals("connect and pin", withIpv6)

        val withMac = SetupTelemetry.sanitizePairDetail("peer aa:bb:cc:dd:ee:ff refused")!!
        assertFalse(withMac.contains("aa:bb"))
        assertEquals("peer refused", withMac)

        val longText = "error ".repeat(30)
        val capped = SetupTelemetry.sanitizePairDetail(longText)!!
        assertTrue(capped.length <= SetupTelemetry.MAX_PAIR_DETAIL_CHARS)

        assertNull(SetupTelemetry.sanitizePairDetail("192.168.1.20"))
        assertNull(SetupTelemetry.sanitizePairDetail("12345678"))
        assertNull(SetupTelemetry.sanitizePairDetail(null))

        val failedPair = SetupTelemetry.pairResultData(
            ok = false,
            reason = "NO_ANSWER",
            detail = "search 192.168.1.20 failed",
            net = mapOf("active" to "cellular", "wifi_ip" to false, "band" to null, "vpn" to false, "same_subnet" to null),
        )
        assertEquals("search failed", failedPair["detail"])
        assertTrue(failedPair["net"] is Map<*, *>)

        val okPair = SetupTelemetry.pairResultData(ok = true, reason = "ok", detail = "ignored")
        assertFalse("detail" in okPair)
    }
}
