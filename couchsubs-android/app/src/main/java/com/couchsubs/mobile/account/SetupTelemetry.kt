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

/** Pure, bounded setup-failure codes and privacy-safe network telemetry builders. */
object SetupTelemetry {
    const val MAX_PAIR_DETAIL_CHARS = 80

    private val IPV6_OR_MAC = Regex(
        "\\[?(?:[0-9a-fA-F]{0,4}:){2,7}(?:\\d{1,3}(?:\\.\\d{1,3}){3}|[0-9a-fA-F]{0,4})(?:%[A-Za-z0-9_.-]+)?\\]?",
    )
    private val IPV4_WITH_OPT_PORT = Regex("\\b\\d{1,3}(?:\\.\\d{1,3}){3}(?::\\d{1,5})?\\b")
    private val LONG_DIGIT_RUN = Regex("\\d{4,}")
    private val WHITESPACE = Regex("\\s+")
    fun psnPageReason(problem: PsnPageProblem, detail: String?): String = when (problem) {
        PsnPageProblem.OFFLINE -> "offline"
        PsnPageProblem.TIMEOUT -> "timeout"
        PsnPageProblem.SSL -> "ssl"
        PsnPageProblem.HTTP -> httpReason(detail)
        PsnPageProblem.BLANK -> "blank"
        PsnPageProblem.CRASHED -> "crashed"
        PsnPageProblem.OUT_OF_MEMORY -> "out_of_memory"
        PsnPageProblem.OTHER -> "other"
    }

    fun psnLoginReason(failure: PsnLoginFailure, status: Int?): String = when (failure) {
        PsnLoginFailure.NO_CODE -> "no_code"
        PsnLoginFailure.REFUSED -> "refused"
        PsnLoginFailure.RATE_LIMITED -> "rate_limited"
        PsnLoginFailure.HTTP -> status?.let { "http_$it" } ?: "http_unknown"
        PsnLoginFailure.NETWORK -> "offline"
        PsnLoginFailure.BAD_RESPONSE -> "bad_response"
    }

    fun pairReason(failure: RegistrationFailure?): String = failure?.name ?: "ok"

    fun samsungReason(error: SamsungInstallError?, refusal: SamsungRefusal = SamsungRefusal.Unknown): String = when (error) {
        SamsungInstallError.UNREACHABLE -> when (refusal) {
            SamsungRefusal.DeveloperModeOff -> "dev_off"
            is SamsungRefusal.OtherHostIp -> "dev_other_ip"
            else -> "unreachable"
        }
        SamsungInstallError.LOGIN_FAILED -> "signin"
        SamsungInstallError.CERTIFICATE_FAILED,
        SamsungInstallError.CERTIFICATE_MISMATCH,
        SamsungInstallError.CERTIFICATE_REJECTED,
        SamsungInstallError.TV_CLOCK_WRONG -> "cert"
        SamsungInstallError.CONNECTION_LOST -> "unreachable"
        else -> "install"
    }

    fun lgReason(error: LgInstallError?, unreachable: LgUnreachableReason? = null): String = when (error) {
        LgInstallError.UNREACHABLE -> if (unreachable == LgUnreachableReason.DEV_MODE_OFF) "dev_off" else "unreachable"
        LgInstallError.CONNECTION_LOST -> "unreachable"
        LgInstallError.KEY_SERVER_OFF -> "key_server_off"
        LgInstallError.WRONG_PASSPHRASE -> "wrong_passphrase"
        LgInstallError.KEY_REFUSED -> "key_refused"
        else -> "install"
    }

    fun androidTvReason(error: AndroidInstallError?): String = when (error) {
        AndroidInstallError.UNREACHABLE, AndroidInstallError.CONNECTION_LOST -> "unreachable"
        AndroidInstallError.NOT_APPROVED -> "not_approved"
        AndroidInstallError.NOT_PAIRED -> "not_paired"
        AndroidInstallError.PAIRING_FAILED -> "pairing_failed"
        AndroidInstallError.REPLACE_NEEDED -> "cert"
        else -> "install"
    }

    fun psnResultData(ok: Boolean, mode: String, reason: String): Map<String, Any?> = mapOf(
        "ok" to ok,
        "mode" to if (mode == "browser") "browser" else "webview",
        "reason" to reason.take(64),
    )

    fun pairResultData(
        ok: Boolean,
        reason: String,
        detail: String? = null,
        net: Map<String, Any?>? = null,
    ): Map<String, Any?> {
        val map = LinkedHashMap<String, Any?>()
        map["ok"] = ok
        map["reason"] = reason.take(64)
        if (!ok) sanitizePairDetail(detail)?.let { map["detail"] = it }
        if (net != null) map["net"] = net
        return map
    }

    fun tvInstallResultData(
        brand: String,
        ok: Boolean,
        reason: String,
        net: Map<String, Any?>? = null,
    ): Map<String, Any?> {
        val map = LinkedHashMap<String, Any?>()
        map["brand"] = brand
        map["ok"] = ok
        map["reason"] = reason.take(64)
        if (net != null) map["net"] = net
        return map
    }

    /** Maps Wi-Fi frequency in MHz (from wifiFrequencyMhz) to 2.4, 5, 6, or null. */
    fun wifiBand(frequencyMhz: Int?): Number? = when (frequencyMhz) {
        null -> null
        in 2400..2500 -> 2.4
        in 4900..5900 -> 5
        in 5925..7125 -> 6
        else -> null
    }

    /** True when [targetHost] and [phoneIpv4] are both valid IPv4 addresses in the same /24 subnet; null if either is missing/non-IPv4. */
    fun sameSubnet(targetHost: String?, phoneIpv4: String?): Boolean? {
        val target = ipv4Octets(targetHost) ?: return null
        val phone = ipv4Octets(phoneIpv4) ?: return null
        return target[0] == phone[0] && target[1] == phone[1] && target[2] == phone[2]
    }

    /**
     * Builds the compact `net` telemetry object (never contains SSID, BSSID, IP, MAC, or target host).
     * [includeSameSubnet] is true only for `ps5_error` and `pair_result`.
     */
    fun netData(
        activeWifi: Boolean,
        activeCellular: Boolean,
        activeEthernet: Boolean,
        activeVpn: Boolean,
        wifiIpv4: String?,
        wifiFrequencyMhz: Int? = null,
        targetHost: String? = null,
        includeSameSubnet: Boolean = false,
    ): Map<String, Any?> {
        val active = when {
            activeEthernet -> "ethernet"
            activeWifi -> "wifi"
            activeCellular -> "cellular"
            activeVpn -> "vpn"
            else -> "none"
        }
        val hasWifiIp = !wifiIpv4.isNullOrBlank()
        val band = if (activeWifi || hasWifiIp) wifiBand(wifiFrequencyMhz) else null
        val map = LinkedHashMap<String, Any?>()
        map["active"] = active
        map["wifi_ip"] = hasWifiIp
        map["band"] = band
        map["vpn"] = activeVpn
        if (includeSameSubnet) {
            map["same_subnet"] = sameSubnet(targetHost, wifiIpv4)
        }
        return map
    }

    /**
     * Strips every IPv4/IPv6 (and MAC) address and any digit run longer than 3 from libchiaki's pairing error detail,
     * then caps to [MAX_PAIR_DETAIL_CHARS] characters. Returns null if nothing remains.
     */
    fun sanitizePairDetail(detail: String?): String? {
        if (detail.isNullOrBlank()) return null
        val cleaned = detail
            .replace(IPV6_OR_MAC, " ")
            .replace(IPV4_WITH_OPT_PORT, " ")
            .replace(LONG_DIGIT_RUN, " ")
            .replace(WHITESPACE, " ")
            .trim()
            .take(MAX_PAIR_DETAIL_CHARS)
            .trimEnd()
        return cleaned.ifEmpty { null }
    }

    private fun ipv4Octets(address: String?): List<Int>? {
        if (address.isNullOrBlank()) return null
        val parts = address.trim().split('.')
        if (parts.size != 4) return null
        val octets = parts.map { it.toIntOrNull() ?: return null }
        return if (octets.all { it in 0..255 }) octets else null
    }

    private fun httpReason(detail: String?): String {
        val status = Regex("(?:HTTP\\s*)?(\\d{3})", RegexOption.IGNORE_CASE).find(detail.orEmpty())?.groupValues?.get(1)
        return status?.let { "http_$it" } ?: "http_unknown"
    }
}
