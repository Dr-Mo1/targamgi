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
}
