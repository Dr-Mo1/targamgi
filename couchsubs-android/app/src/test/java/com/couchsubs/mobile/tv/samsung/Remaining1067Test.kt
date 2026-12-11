// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile.tv.samsung

import com.couchsubs.mobile.account.ActivityEvent
import com.couchsubs.mobile.account.ActivityRules
import com.couchsubs.mobile.account.SetupTelemetry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.file.Files
import kotlin.concurrent.thread

/** Unit tests for the remaining 1.0.67 items: heartbeat install_id, Samsung reversed IP + 4 boxes, Google/404 sign-in, Arabic install logs. */
class Remaining1067Test {

    @Test
    fun heartbeatAndAppOpenCarryInstallIdForAccountDeletionOwnership() {
        val data = ActivityRules.heartbeatData(
            style = "clean",
            game = "Grand Theft Auto VI",
            net = mapOf("active" to "wifi"),
            tv = mapOf("brand" to "samsung", "tv_host" to "192.168.1.3", "phone_ip" to "192.168.1.12"),
            installId = "  inst-uuid-1234  ",
        )
        assertEquals("inst-uuid-1234", data["install_id"])
        assertEquals("clean", data["style"])
        @Suppress("UNCHECKED_CAST")
        val heartbeatTv = data["tv"] as Map<String, Any?>
        assertEquals("samsung", heartbeatTv["brand"])
        assertFalse(heartbeatTv.containsKey("tv_host"))
        assertFalse(heartbeatTv.containsKey("phone_ip"))
        val json = ActivityEvent("heartbeat", "2026-12-09T22:00:00Z", data).toJson()
        assertEquals("inst-uuid-1234", json.getJSONObject("data").getString("install_id"))

        val withoutId = ActivityRules.heartbeatData(style = "street", game = null, installId = "   ")
        assertFalse(withoutId.containsKey("install_id"))

        assertEquals(mapOf("install_id" to "inst-uuid-1234"), ActivityRules.appOpenData("inst-uuid-1234"))
        assertTrue(ActivityRules.appOpenData(null).isEmpty())
    }

    @Test
    fun samsungReversedHostIpIsDetectedAndMappedInTelemetry() {
        // Real customer incident 0C14AE67: phone 192.168.100.5 typed backwards as 5.100.168.192
        assertTrue(SamsungTvInfo.isReversedIpv4("5.100.168.192", "192.168.100.5"))
        assertFalse(SamsungTvInfo.isReversedIpv4("192.168.100.5", "192.168.100.5"))
        assertFalse(SamsungTvInfo.isReversedIpv4("10.1.1.10", "10.1.1.10"))
        assertFalse(SamsungTvInfo.isReversedIpv4("192.168.100.9", "192.168.100.5"))
        assertFalse(SamsungTvInfo.isReversedIpv4("not-an-ip", "192.168.100.5"))

        val info = SamsungTvInfo(name = "Samsung QLED", model = "Q60", developerMode = true, developerIp = "5.100.168.192")
        val refusal = info.refusal(phoneIp = "192.168.100.5", tvIp = "192.168.100.163")
        assertEquals(SamsungRefusal.ReversedHostIp("5.100.168.192", "192.168.100.5"), refusal)
        assertEquals("dev_reversed_ip", SetupTelemetry.samsungReason(SamsungInstallError.UNREACHABLE, refusal))
    }

    @Test
    fun samsungPhoneIpBoxesMatchArabicRtlAndEnglishLtrOrder() {
        val rtl = SamsungTvInfo.displayBoxes("192.168.100.5", isRtl = true)
        assertEquals(listOf(4 to "5", 3 to "100", 2 to "168", 1 to "192"), rtl)

        val ltr = SamsungTvInfo.displayBoxes("192.168.100.5", isRtl = false)
        assertEquals(listOf(1 to "192", 2 to "168", 3 to "100", 4 to "5"), ltr)

        assertNull(SamsungTvInfo.displayBoxes("invalid", isRtl = true))
    }

    @Test
    fun samsungGoogleSignInAnd404Detection() {
        assertTrue(SamsungLogin.isGoogleSignInUrl("https://accounts.google.com/o/oauth2/v2/auth?client_id=123"))
        assertTrue(SamsungLogin.isGoogleSignInUrl("https://apis.google.com/js/platform.js"))
        assertTrue(SamsungLogin.isGoogleSignInUrl("https://account.samsung.com/accounts/v1/signInWithGoogleID"))
        assertFalse(SamsungLogin.isGoogleSignInUrl(SamsungLogin.authorizeUrl))

        assertTrue(SamsungLogin.isSamsungNotFoundError("https://account.samsung.com/accounts/be1dce/callback", 404))
        assertFalse(SamsungLogin.isSamsungNotFoundError("https://account.samsung.com/accounts/be1dce/callback", 200))
        assertFalse(SamsungLogin.isSamsungNotFoundError("https://example.com/404", 404))
    }

    @Test
    fun samsungLoginListenerHandlesGetCancelGracefullyWithout404AndStillAcceptsCallback() {
        val listener = SamsungLogin.Listener()
        var getStatus = 0
        var getBody = ""
        var postStatus = 0
        val state = "accountcheckdogeneratedstatetext"
        val browser = thread {
            val driveByJson = """{"access_token":"drive-by","userId":"attacker","inputEmailID":"bad@example.com"}"""
            val cancel = URL("http://127.0.0.1:${SamsungLogin.CALLBACK_PORT}${SamsungLogin.CALLBACK_PATH}?code=${URLEncoder.encode(driveByJson, "UTF-8")}&state=$state")
                .openConnection() as HttpURLConnection
            getStatus = cancel.responseCode
            getBody = cancel.inputStream.bufferedReader().readText()

            val post = URL("http://127.0.0.1:${SamsungLogin.CALLBACK_PORT}${SamsungLogin.CALLBACK_PATH}")
                .openConnection() as HttpURLConnection
            post.requestMethod = "POST"
            post.doOutput = true
            val json = """{"access_token":"tok2","userId":"u2","inputEmailID":"user@example.com"}"""
            post.outputStream.use { it.write("code=${URLEncoder.encode(json, "UTF-8")}&state=$state".toByteArray()) }
            postStatus = post.responseCode
        }
        val account = listener.await(10_000)
        browser.join(5_000)
        assertEquals(200, getStatus)
        assertTrue(getBody.contains("SubTV"))
        assertTrue(getBody.contains("404"))
        assertEquals(200, postStatus)
        assertEquals(SamsungAccount("tok2", "u2", "user@example.com"), account)
    }

    @Test
    fun installLogsUseArabicInsteadOfTurkish() {
        val logFile = File(Files.createTempDirectory("ar-log").toFile(), "tvinstall.log")
        val log = InstallLog(logFile)
        val tv = object : SamsungTvShell {
            var attempt = 0
            override fun install(): String = if (attempt++ == 0) {
                "app_id[CouchSubsT.CouchSubs] install failed[118, -12]\nAuthor certificate not match"
            } else {
                "Push complete.\napp_id[CouchSubsT.CouchSubs] installing[100]\ncmd_ret:0"
            }
            override fun shell(command: String): String = "ok"
        }
        SamsungInstaller.installWithRecovery(tv, {}, log)
        val text = logFile.readText()
        assertTrue(text.contains("مخرجات التثبيت"))
        assertTrue(text.contains("فشل التثبيت"))
        assertTrue(text.contains("محاولة إزالة النسخة القديمة"))
        for (turkish in listOf("çıktısı", "Kurulum başarısız", "Eski kopya", "İkinci deneme", "başlıyor", "yanıt vermedi")) {
            assertFalse("Unexpected Turkish token '$turkish' in install log: $text", text.contains(turkish))
        }
    }
}
