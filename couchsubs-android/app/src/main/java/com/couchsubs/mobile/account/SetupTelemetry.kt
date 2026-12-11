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
            is SamsungRefusal.ReversedHostIp -> "dev_reversed_ip"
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

    /** True when [targetHost] and [phoneIpv4] are both valid IPv4 addresses in the same /[prefixLength] subnet; null if either is missing/non-IPv4. */
    fun sameSubnet(targetHost: String?, phoneIpv4: String?, prefixLength: Int = 24): Boolean? =
        com.couchsubs.mobile.remoteplay.ConsoleDiscovery.sameSubnet(targetHost, phoneIpv4, prefixLength)

    /**
     * Builds the compact `net` telemetry object (never contains SSID, BSSID, IP, MAC, or target host).
     * [includeSameSubnet] is true for `ps5_error`, `pair_result`, and `translate_start` (when a TV host is configured).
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
        prefixLength: Int? = null,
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
        val effectivePrefix = prefixLength?.takeIf { it in 1..32 } ?: 24
        val map = LinkedHashMap<String, Any?>()
        map["active"] = active
        map["wifi_ip"] = hasWifiIp
        map["band"] = band
        map["vpn"] = activeVpn
        if (hasWifiIp && prefixLength != null && prefixLength in 1..32) {
            map["prefix"] = prefixLength
        }
        if (includeSameSubnet) {
            map["same_subnet"] = sameSubnet(targetHost, wifiIpv4, effectivePrefix)
        }
        return map
    }

    /**
     * Builds TV launch/delivery diagnostics. Raw TV and phone addresses are included only when they are RFC1918 values;
     * callers may send this map only with translate-start, TV open/launch, or TV-install-result events.
     */
    fun tvNetworkData(
        brand: String?,
        tvHost: String?,
        phoneIpv4: String?,
        phonePrefix: Int?,
        decision: String,
        relocated: Boolean? = null,
        launchOk: Boolean? = null,
        problem: String? = null,
        connected: Boolean? = null,
        deliveryOk: Int? = null,
        deliveryFail: Int? = null,
    ): Map<String, Any?> {
        val map = LinkedHashMap<String, Any?>()
        if (!brand.isNullOrBlank()) map["brand"] = brand.lowercase().take(16)
        privateLanIp(tvHost)?.let { map["tv_host"] = it }
        privateLanIp(phoneIpv4)?.let { map["phone_ip"] = it }
        phonePrefix?.takeIf { it in 1..32 }?.let { map["phone_prefix"] = it }
        map["decision"] = decision.take(16)
        if (relocated != null) map["relocated"] = relocated
        if (launchOk != null) map["launch_ok"] = launchOk
        if (!problem.isNullOrBlank()) map["problem"] = problem.lowercase().take(32)
        if (connected != null) map["connected"] = connected
        if (deliveryOk != null) map["delivery_ok"] = deliveryOk.coerceAtLeast(0)
        if (deliveryFail != null) map["delivery_fail"] = deliveryFail.coerceAtLeast(0)
        return map
    }

    /**
     * Payload for the PS5 pair-screen scan event (sent under server-accepted `screen` type as `screen = "pair_scan"`
     * even if the user never taps Pair).
     */
    fun pairScanData(found: Boolean, count: Int, net: Map<String, Any?>? = null): Map<String, Any?> {
        val map = LinkedHashMap<String, Any?>()
        map["screen"] = "pair_scan"
        map["found"] = found
        map["count"] = count.coerceAtLeast(0)
        if (net != null) map["net"] = net
        return map
    }

    /**
     * Ensures the PS5 pair screen logs one scan-result event on the first scan (found or not) and at most one
     * follow-up event if a later retry transitions from not-found to found (never spams every 3 s).
     */
    class PairScanLogTracker {
        private var loggedAny = false
        private var loggedFound = false

        @Synchronized
        fun shouldLog(found: Boolean): Boolean {
            if (!loggedAny) {
                loggedAny = true
                if (found) loggedFound = true
                return true
            }
            if (found && !loggedFound) {
                loggedFound = true
                return true
            }
            return false
        }
    }

    private fun privateLanIp(address: String?): String? {
        val trimmed = address?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val value = com.couchsubs.mobile.remoteplay.ConsoleDiscovery.ipv4ToLong(trimmed) ?: return null
        val first = ((value ushr 24) and 255).toInt()
        val second = ((value ushr 16) and 255).toInt()
        return if (first == 10 || first == 172 && second in 16..31 || first == 192 && second == 168) trimmed else null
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

    private fun httpReason(detail: String?): String {
        val status = Regex("(?:HTTP\\s*)?(\\d{3})", RegexOption.IGNORE_CASE).find(detail.orEmpty())?.groupValues?.get(1)
        return status?.let { "http_$it" } ?: "http_unknown"
    }
}
