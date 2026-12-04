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

/** Pure, bounded setup-failure codes. No exception detail, address, URL or account data is returned. */
object SetupTelemetry {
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

    fun pairResultData(ok: Boolean, reason: String): Map<String, Any?> =
        mapOf("ok" to ok, "reason" to reason.take(64))

    fun tvInstallResultData(brand: String, ok: Boolean, reason: String): Map<String, Any?> = mapOf(
        "brand" to brand,
        "ok" to ok,
        "reason" to reason.take(64),
    )

    private fun httpReason(detail: String?): String {
        val status = Regex("(?:HTTP\\s*)?(\\d{3})", RegexOption.IGNORE_CASE).find(detail.orEmpty())?.groupValues?.get(1)
        return status?.let { "http_$it" } ?: "http_unknown"
    }
}
