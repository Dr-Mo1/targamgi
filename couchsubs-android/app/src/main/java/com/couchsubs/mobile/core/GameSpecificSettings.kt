// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile.core

/**
 * Visibility and runtime gating for settings that apply only to Grand Theft Auto VI
 * (player character Jason/Lucia, GTA VI in-game phone reader, GTA VI subtitle background watch).
 * Saved preferences are never deleted when hidden for another game.
 */
object GameSpecificSettings {
    const val GTA6_KEY = "gta 6"

    /** Live game when available; otherwise the console's last remembered game. */
    fun effectiveGame(liveGame: String?, rememberedGame: String?): String? =
        liveGame?.trim()?.takeIf { it.isNotEmpty() } ?: rememberedGame?.trim()?.takeIf { it.isNotEmpty() }

    /** True only when the chosen/active game is Grand Theft Auto VI. */
    fun showGta6Settings(liveGame: String?, rememberedGame: String?): Boolean {
        val game = effectiveGame(liveGame, rememberedGame) ?: return false
        return GameName.key(game) == GTA6_KEY
    }

    /** Uses [savedValue] only for GTA VI; non-GTA-6 games always receive "auto" while keeping [savedValue] intact. */
    fun effectivePlayerCharacter(savedValue: String, liveGame: String?, rememberedGame: String?): String =
        if (showGta6Settings(liveGame, rememberedGame)) savedValue else "auto"
}
