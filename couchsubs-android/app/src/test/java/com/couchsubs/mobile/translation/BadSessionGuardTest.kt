// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile.translation

import com.couchsubs.mobile.core.GamePackLibrary
import com.couchsubs.mobile.core.GameSense
import com.couchsubs.mobile.core.PackKey
import com.couchsubs.mobile.core.PackLookup
import com.couchsubs.mobile.core.RunningGame
import com.couchsubs.mobile.core.TextTranslator
import com.couchsubs.mobile.settings.EngineChoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.UnknownHostException

/**
 * Regression guards for TASK-docmo-bad-session-20261209:
 * 1. Never silently degrade a session to on-device ML Kit when a BYOK engine (e.g. GEMINI) has no saved key.
 * 2. Always notify and log when falling back to on-device translation, and retry the server promptly (5 s, or immediately after reconnect).
 * 3. Keep GTA VI selected across restarts and surface/log any pack skip caused by a game mismatch.
 */
class BadSessionGuardTest {
    private val okReply = 200 to """{"candidates":[{"content":{"parts":[{"text":"[\"بالتأكيد، في طريقي.\"]"}]}}]}"""

    private val free = object : TextTranslator {
        override val translationLanguage = "ar"
        override fun translate(text: String) = "محلي: $text"
    }

    @Test
    fun missingByokKeyInArabicRedirectsToServerInsteadOfSilentMlKit() {
        for (byok in listOf(EngineChoice.GEMINI, EngineChoice.OPENAI, EngineChoice.CLAUDE, EngineChoice.DEEPL)) {
            val resolved = EngineResolution.resolve(
                chosen = byok,
                target = "ar",
                serverAvailable = true,
                hasKey = { false },
                hasLocalServer = false,
            )
            assertEquals(byok.name, EngineChoice.SERVER, resolved.effective)
            assertEquals(byok.name, byok, resolved.redirectedFrom)
            assertNull(byok.name, resolved.onDeviceReason)
        }
        val missingLocal = EngineResolution.resolve(
            chosen = EngineChoice.LOCAL,
            target = "ar",
            serverAvailable = true,
            hasKey = { false },
            hasLocalServer = false,
        )
        assertEquals(EngineChoice.SERVER, missingLocal.effective)
        assertEquals(EngineChoice.LOCAL, missingLocal.redirectedFrom)
        assertNull(missingLocal.onDeviceReason)
    }

    @Test
    fun savedByokKeyIsHonoredAndExplicitFreeEngineCarriesWarningReason() {
        val withKey = EngineResolution.resolve(
            chosen = EngineChoice.GEMINI,
            target = "ar",
            serverAvailable = true,
            hasKey = { it == EngineChoice.GEMINI },
            hasLocalServer = false,
        )
        assertEquals(EngineChoice.GEMINI, withKey.effective)
        assertNull(withKey.redirectedFrom)
        assertNull(withKey.onDeviceReason)

        val explicitFree = EngineResolution.resolve(
            chosen = EngineChoice.FREE,
            target = "ar",
            serverAvailable = true,
            hasKey = { false },
            hasLocalServer = false,
        )
        assertEquals(EngineChoice.FREE, explicitFree.effective)
        assertEquals("free_engine_selected", explicitFree.onDeviceReason)

        val noServer = EngineResolution.resolve(
            chosen = EngineChoice.GEMINI,
            target = "tr",
            serverAvailable = false,
            hasKey = { false },
            hasLocalServer = false,
        )
        assertEquals(EngineChoice.FREE, noServer.effective)
        assertEquals("missing_api_key:gemini", noServer.onDeviceReason)
    }

    @Test
    fun serverFallbackNotifiesRetriesInFiveSecondsAndClearsOnRecovery() {
        var now = 10_000L
        var calls = 0
        var fail = true
        val http = Http { _, _, _, _, _ ->
            calls++
            if (fail) throw UnknownHostException("wifi hop")
            okReply
        }
        val translator = AiTranslator(
            AiProvider.GEMINI, "", TargamgiProxy.MODEL, free,
            http = http, target = "ar", proxyUrl = TargamgiGate.BASE_URL,
            gate = TargamgiGate.Session("dev-1", { "tok" }, { null }),
            clock = { now },
        )
        val fallbackReasons = mutableListOf<String>()
        val states = mutableListOf<OnlineKeyState?>()
        translator.onFallback = { reason, _ -> fallbackReasons += reason }
        translator.onFailureChanged = { state -> states += state }

        // First call fails -> falls back once, notifies UI + logger.
        assertEquals("محلي: On my way.", translator.translate("On my way."))
        assertEquals(1, calls)
        assertEquals(listOf("service_unreachable"), fallbackReasons)
        assertEquals(listOf<OnlineKeyState?>(OnlineKeyState.UNREACHABLE), states)

        // Within 5 s pause -> uses local fallback with retry_pause reason, no extra HTTP call.
        now += 4_000L
        assertEquals("محلي: Wait here.", translator.translate("Wait here."))
        assertEquals(1, calls)
        assertEquals(listOf("service_unreachable", "retry_pause"), fallbackReasons)

        // At 5 s (TargamgiProxy.RETRY_AFTER_MS) -> retries server immediately and clears warning on success!
        assertEquals(5_000L, TargamgiProxy.RETRY_AFTER_MS)
        fail = false
        now += 1_000L
        assertEquals("بالتأكيد، في طريقي.", translator.translate("Let's go."))
        assertEquals(2, calls)
        assertEquals(listOf(OnlineKeyState.UNREACHABLE, null), states)
    }

    @Test
    fun resetPauseRetriesServerImmediatelyAfterWifiReconnect() {
        var now = 1_000L
        var calls = 0
        var fail = true
        val http = Http { _, _, _, _, _ ->
            calls++
            if (fail) throw UnknownHostException("wifi switched")
            okReply
        }
        val translator = AiTranslator(
            AiProvider.GEMINI, "", TargamgiProxy.MODEL, free,
            http = http, target = "ar", proxyUrl = TargamgiGate.BASE_URL,
            gate = TargamgiGate.Session("dev-1", { "tok" }, { null }),
            clock = { now },
        )
        assertEquals("محلي: Hey.", translator.translate("Hey."))
        assertEquals(1, calls)

        // Wi-Fi reconnects 1 s later: resetPause() lets the very next line reach the server without waiting out the backoff.
        fail = false
        now += 1_000L
        translator.resetPause()
        assertEquals("بالتأكيد، في طريقي.", translator.translate("Ready."))
        assertEquals(2, calls)
    }

    @Test
    fun fallbackTrackerThrottlesAndClearsOnRecovery() {
        var now = 0L
        val tracker = FallbackTracker(clock = { now }, throttleMs = 60_000L)
        assertTrue(tracker.onFallback("server", "service_unreachable"))
        assertEquals("service_unreachable", tracker.currentReason)
        now += 10_000L
        assertFalse(tracker.onFallback("server", "service_unreachable"))
        assertTrue(tracker.onFallback("server", "retry_pause"))
        now += 60_000L
        assertTrue(tracker.onFallback("server", "service_unreachable"))
        assertTrue(tracker.onRecovered())
        assertNull(tracker.currentReason)
        assertFalse(tracker.onRecovered())
    }

    @Test
    fun fallbackPolicyIgnoresBenignPerLineReasonsAndWarnsOnlyForRealFailures() {
        for (reason in listOf("rate_limit", "rate_limit_pause", "budget_limit", "echo_or_empty")) {
            assertFalse(reason, FallbackPolicy.shouldShowNotice(reason, OnlineKeyState.QUOTA_EXCEEDED))
        }
        // Rate-limit pauses send lines to the on-device translator: logged (no banner). An echoed name is not logged.
        assertTrue(FallbackPolicy.shouldLog("rate_limit_pause", null))
        assertFalse(FallbackPolicy.shouldLog("echo_or_empty", null))
        assertTrue(FallbackPolicy.shouldLog("service_unreachable", OnlineKeyState.UNREACHABLE))
        assertTrue(FallbackPolicy.shouldShowNotice("service_unreachable", OnlineKeyState.UNREACHABLE))
    }

    @Test
    fun gameSenseRestoresRememberedGta6AcrossRestartsAndSkipsPrompt() {
        val sense = GameSense()
        sense.startSession()
        sense.restoreRemembered("Grand Theft Auto VI")
        assertEquals("Grand Theft Auto VI", sense.current?.name)
        assertEquals(GameSense.Source.REMEMBERED, sense.source)
        assertEquals("Grand Theft Auto VI", sense.packLimit)
        assertFalse(sense.shouldAsk(GameSense.ASK_AFTER_MS * 2, enabled = true))

        // Active choice is never overwritten by restoreRemembered.
        val active = GameSense()
        active.startSession()
        active.choose("Elden Ring")
        active.restoreRemembered("Grand Theft Auto VI")
        assertEquals("Elden Ring", active.current?.name)
        assertEquals(GameSense.Source.USER, active.source)

        // Console-reported game still takes priority.
        sense.setConsole(RunningGame.create("PPSA01234", "Grand Theft Auto VI"))
        assertEquals(GameSense.Source.CONSOLE, sense.source)
    }

    @Test
    fun packSkipStatusFlagsGtaVMismatchAndRecoversWhenGta6IsSelected() {
        val key = PackKey.key("Sure, okay.")!!
        val json = """{"format":2,"id":"gta-6-ar-clean","title":"Grand Theft Auto VI","entries":{"$key":"بالتأكيد، حسنًا."}}"""
        val library = GamePackLibrary({ listOf("gta-6-ar-clean.json" to { json.toByteArray() }) }, null)

        // With GTA VI selected: pack is active and matches.
        library.limitToGame("Grand Theft Auto VI")
        assertNull(library.skipStatus(packsEnabled = true).reason)
        assertEquals("Jason: بالتأكيد، حسنًا.", PackLookup.match(library, "Jason: Sure, okay.")?.text)

        // With GTA V selected by mistake: skipStatus detects game_mismatch and names the skipped pack.
        library.limitToGame("Grand Theft Auto V")
        val skipped = library.skipStatus(packsEnabled = true)
        assertEquals("game_mismatch", skipped.reason)
        assertEquals(1, skipped.loadedPacks)
        assertEquals("Grand Theft Auto VI", skipped.firstPackTitle)
        assertNull(PackLookup.match(library, "Jason: Sure, okay."))

        // A selected game from another franchise has no relevant pack to suggest and must not emit a skip state.
        library.limitToGame("Elden Ring")
        val unrelated = library.skipStatus(packsEnabled = true)
        assertNull(unrelated.reason)
        assertNull(unrelated.firstPackTitle)

        // PackSkipTracker deduplicates the event per (reason, game).
        val tracker = PackSkipTracker()
        assertTrue(tracker.shouldLog("game_mismatch", "Grand Theft Auto V"))
        assertFalse(tracker.shouldLog("game_mismatch", "Grand Theft Auto V"))

        // Switching back to GTA VI immediately restores pack matching.
        library.limitToGame("Grand Theft Auto VI")
        assertNull(library.skipStatus(packsEnabled = true).reason)
        assertEquals("Jason: بالتأكيد، حسنًا.", PackLookup.match(library, "Jason: Sure, okay.")?.text)

        // Disabled by user is distinguished clearly.
        assertEquals("disabled_by_user", library.skipStatus(packsEnabled = false).reason)
    }
}
