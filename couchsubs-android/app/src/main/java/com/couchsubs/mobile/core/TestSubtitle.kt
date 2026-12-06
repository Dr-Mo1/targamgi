// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile.core

/**
 * Synthetic English subtitle box for "Test on TV" and the phone remote's preview (A1).
 *
 * Without a box, the TV falls back to the fixed bottom height (or reuses a stale `lastCoverBox`), so testing
 * Cover / Above / Below outside a game could never show those modes. [SAMPLE_BOX] sits in the lower subtitle zone
 * with `bottom = 0.84` (above the TV's `0.88` below-to-above flip threshold), so Cover, Above, Below and Fixed
 * each land at a visibly distinct position on the TV.
 */
object TestSubtitle {
    /** How long a single test subtitle stays on screen (ms). */
    const val DURATION_MS = 8000

    /** Delay after which the phone sends a `clear` event if no newer subtitle arrived (ms). */
    const val CLEAR_DELAY_MS = 8100L

    /** Representative lower-screen single-line subtitle box (whole-screen fractions). */
    val SAMPLE_BOX = TextBox(left = 0.30, top = 0.78, right = 0.70, bottom = 0.84)

    /** Box to attach for [placement]; fixed mode uses `bottomPercent` and needs no box. */
    fun boxFor(placement: SubtitlePlacement): TextBox? =
        if (placement == SubtitlePlacement.FIXED) null else SAMPLE_BOX
}
