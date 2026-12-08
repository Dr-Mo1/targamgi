// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile.ui

import com.couchsubs.mobile.core.SubtitlePlacement

/**
 * Pure state/math rules for the phone TV remote screen (B2).
 * Keeps step sizes, clamps, hold-to-repeat rate limiting, and preview cadence identical to the TV app.
 */
object TvRemoteControl {
    /** Vertical step in percent; matches TV `nudgeSubtitle(+/-3)`. */
    const val POSITION_STEP = 3

    /** TV clamps fixed bottom height to `3..85` (`BOTTOM_MIN_PERCENT = 3`, `setBottom` top `85`). */
    const val POSITION_MIN = 3
    const val POSITION_MAX = 85
    const val POSITION_DEFAULT = 7

    /** Font scale steps in percent; matches Settings slider (`40..160`, step `10`). */
    const val SCALE_STEP = 10
    const val SCALE_MIN = 40
    const val SCALE_MAX = 160
    const val SCALE_DEFAULT = 100

    /** Subtitle box background darkness in percent (`0..100`, default `90`, button step `10`). */
    const val BACKGROUND_STEP = 10
    const val BACKGROUND_MIN = 0
    const val BACKGROUND_MAX = 100
    const val BACKGROUND_DEFAULT = 90

    /** Hold-to-repeat timing: 170 ms interval (~5.9/s, <= 6/s) so slow TVs are not flooded with `applyStyle`. */
    const val REPEAT_INITIAL_DELAY_MS = 350L
    const val REPEAT_INTERVAL_MS = 170L

    /** Minimum gap between automatic sample subtitles triggered by nudging while idle (ms). */
    const val AUTO_TEST_THROTTLE_MS = 6000L

    /** Matches TV `DEMO_LINE_MS`, `DEMO_GAP_MS`, and `DEMO_FAST_MS` rhythm. */
    const val PREVIEW_LINE_MS = 3200
    const val PREVIEW_NORMAL_DELAY_MS = 3900L
    const val PREVIEW_FAST_DELAY_MS = 1200L

    data class PreviewStep(val index: Int, val durationMs: Int, val nextDelayMs: Long)

    val PREVIEW_STEPS: List<PreviewStep> = listOf(
        PreviewStep(0, PREVIEW_LINE_MS, PREVIEW_NORMAL_DELAY_MS),
        PreviewStep(1, PREVIEW_LINE_MS, PREVIEW_NORMAL_DELAY_MS),
        PreviewStep(2, PREVIEW_LINE_MS, PREVIEW_FAST_DELAY_MS),
        PreviewStep(3, PREVIEW_LINE_MS, PREVIEW_NORMAL_DELAY_MS),
        PreviewStep(4, PREVIEW_LINE_MS, PREVIEW_NORMAL_DELAY_MS),
    )

    fun clampPosition(percent: Int): Int = percent.coerceIn(POSITION_MIN, POSITION_MAX)

    fun nudgePosition(current: Int, steps: Int): Int = clampPosition(current + steps * POSITION_STEP)

    fun clampScale(percent: Int): Int = percent.coerceIn(SCALE_MIN, SCALE_MAX)

    fun stepScale(current: Int, steps: Int): Int = clampScale(current + steps * SCALE_STEP)

    fun clampBackground(percent: Int): Int = percent.coerceIn(BACKGROUND_MIN, BACKGROUND_MAX)

    fun stepBackground(current: Int, steps: Int): Int = clampBackground(current + steps * BACKGROUND_STEP)

    /** Up/down position arrows only take effect on the TV when placement is [SubtitlePlacement.FIXED]. */
    fun canMovePosition(placement: SubtitlePlacement): Boolean = placement == SubtitlePlacement.FIXED

    /** Show one sample subtitle when adjusting while idle so the user sees the change on TV without flooding. */
    fun shouldShowPositionSample(running: Boolean, previewing: Boolean, nowMs: Long, lastSampleMs: Long): Boolean =
        !running && !previewing && (lastSampleMs == 0L || nowMs - lastSampleMs >= AUTO_TEST_THROTTLE_MS)

    fun nextPreviewIndex(current: Int, count: Int): Int = if (count <= 0) 0 else (current + 1) % count
}
