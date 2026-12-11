// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile.translation

import com.couchsubs.mobile.settings.EngineChoice

/**
 * Pure resolution and guard rules preventing silent session-long degradation to the weak on-device translator
 * (ML Kit) or silent skipping of installed game packs.
 */
object EngineResolution {
    /**
     * Effective engine choice for a translation session.
     * - [effective]: the engine actually constructed.
     * - [redirectedFrom]: non-null when [chosen] could not be used (e.g. BYOK engine with no saved key) and was
     *   redirected to [effective].
     * - [onDeviceReason]: non-null when the session starts directly on the weak on-device translator instead of
     *   an online AI engine (so the UI warns the user and telemetry logs the reason).
     */
    data class ResolvedEngine(
        val effective: EngineChoice,
        val redirectedFrom: EngineChoice? = null,
        val onDeviceReason: String? = null,
    )

    private val KEY_REQUIRED = setOf(
        EngineChoice.GEMINI,
        EngineChoice.OPENAI,
        EngineChoice.CLAUDE,
        EngineChoice.DEEPL,
    )

    fun requiresApiKey(choice: EngineChoice): Boolean = choice in KEY_REQUIRED

    fun resolve(
        chosen: EngineChoice,
        target: String,
        serverAvailable: Boolean,
        hasKey: (EngineChoice) -> Boolean,
        hasLocalServer: Boolean,
    ): ResolvedEngine {
        val canUseServer = target == "ar" && serverAvailable
        return when (chosen) {
            EngineChoice.SERVER -> {
                if (serverAvailable) ResolvedEngine(EngineChoice.SERVER)
                else ResolvedEngine(EngineChoice.FREE, redirectedFrom = EngineChoice.SERVER, onDeviceReason = "server_unavailable")
            }
            EngineChoice.FREE -> {
                ResolvedEngine(
                    effective = EngineChoice.FREE,
                    onDeviceReason = if (canUseServer) "free_engine_selected" else null,
                )
            }
            EngineChoice.LOCAL -> {
                when {
                    hasLocalServer -> ResolvedEngine(EngineChoice.LOCAL)
                    canUseServer -> ResolvedEngine(EngineChoice.SERVER, redirectedFrom = EngineChoice.LOCAL)
                    else -> ResolvedEngine(EngineChoice.FREE, redirectedFrom = EngineChoice.LOCAL, onDeviceReason = "missing_local_server")
                }
            }
            EngineChoice.GEMINI, EngineChoice.OPENAI, EngineChoice.CLAUDE, EngineChoice.DEEPL -> {
                when {
                    hasKey(chosen) -> ResolvedEngine(chosen)
                    canUseServer -> ResolvedEngine(EngineChoice.SERVER, redirectedFrom = chosen)
                    else -> ResolvedEngine(
                        effective = EngineChoice.FREE,
                        redirectedFrom = chosen,
                        onDeviceReason = "missing_api_key:${chosen.name.lowercase()}",
                    )
                }
            }
        }
    }
}

/**
 * Tracks runtime fallbacks from an online engine to the weak on-device translator and deduplicates telemetry
 * logging so the first occurrence logs immediately and repeats at most once per [throttleMs].
 */
class FallbackTracker(
    private val clock: () -> Long = System::currentTimeMillis,
    private val throttleMs: Long = DEFAULT_THROTTLE_MS,
) {
    companion object {
        const val DEFAULT_THROTTLE_MS = 60_000L
    }

    private val lock = Any()
    private val lastLoggedByKey = HashMap<String, Long>()
    private var activeReason: String? = null
    private var fallbackEvents = 0

    val currentReason: String? get() = synchronized(lock) { activeReason }
    val count: Int get() = synchronized(lock) { fallbackEvents }

    /** Records a fallback; returns true when callers should emit a telemetry event. */
    fun onFallback(engine: String, reason: String): Boolean = synchronized(lock) {
        fallbackEvents++
        activeReason = reason
        val key = "$engine|$reason"
        val now = clock()
        val previous = lastLoggedByKey[key]
        if (previous != null && now - previous < throttleMs) return false
        lastLoggedByKey[key] = now
        true
    }

    /** Clears the active fallback state when the online engine succeeds again; returns true if it was active. */
    fun onRecovered(): Boolean = synchronized(lock) {
        val wasActive = activeReason != null
        activeReason = null
        wasActive
    }

    fun reset() = synchronized(lock) {
        lastLoggedByKey.clear()
        activeReason = null
        fallbackEvents = 0
    }
}

/** Distinguishes expected per-line fallbacks from an actual online-engine failure. */
object FallbackPolicy {
    private val BENIGN_REASONS = setOf("rate_limit", "rate_limit_pause", "budget_limit", "echo_or_empty")

    /** Logged whenever lines really went to the on-device translator (rate limits included); an echoed name is not that. */
    fun shouldLog(reason: String, state: OnlineKeyState?): Boolean = reason != "echo_or_empty"
    fun shouldShowNotice(reason: String, state: OnlineKeyState?): Boolean = state != null && reason !in BENIGN_REASONS
}

/** Deduplicates pack-skip telemetry events within one translation session. */
class PackSkipTracker {
    private val lock = Any()
    private val logged = HashSet<String>()

    /** Returns true the first time this (reason, game) pair is seen in the current session. */
    fun shouldLog(reason: String, game: String?): Boolean = synchronized(lock) {
        logged.add("$reason|${game.orEmpty()}")
    }

    fun reset() = synchronized(lock) {
        logged.clear()
    }
}
