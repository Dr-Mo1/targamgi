// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile.core

/**
 * Phone-side subtitle box shaping for the TV `subtitle` SSE frame (A2).
 *
 * ML Kit line boxes hug the glyphs and exclude outlines, shadows, and the game's backdrop, while TV builds from
 * `0.9.90+` add a `0.024` (`26 px` at 1080p) gap in Above/Below mode. Shaping the box right before sending to the TV
 * improves Cover coverage and tightens Above/Below spacing without touching TV packages. The phone's own screen
 * always keeps the raw box, and a settings kill switch ([enabled]) can disable shaping at any time.
 */
object PlacementBox {
    /** Extra vertical padding added to each side in Cover mode (screen height fraction). */
    const val COVER_PAD_Y = 0.010

    /** Extra vertical padding proportional to the box's own height in Cover mode. */
    const val COVER_PAD_Y_RATIO = 0.15

    /** Extra horizontal padding added to each side in Cover mode (screen width fraction). */
    const val COVER_PAD_X = 0.008

    /** `PLACE_GAP` on modern TV builds (0.9.90+, e.g. LG/Android TV 0.9.134). */
    const val TV_WIDE_GAP = 0.024

    /** Desired visual gap (~9 px at 1080p) in Above/Below mode on modern TV builds. */
    const val TARGET_GAP = 0.008

    /** Edge pull-in applied on wide-gap TV builds (`0.024 - 0.008 = 0.016`, ~17 px at 1080p). */
    const val GAP_PULL_IN = TV_WIDE_GAP - TARGET_GAP

    /** First TV version known to use `PLACE_GAP = 0.024` (earlier builds such as 0.9.64 use `0.012`). */
    const val WIDE_GAP_MIN_VERSION = "0.9.90"

    /** TV flip thresholds from `app.js` (`above` flips below `< 0.12`; `below` flips above `> 0.88`). */
    const val TV_FLIP_TOP = 0.12
    const val TV_FLIP_BOTTOM = 0.88

    /** Minimum vertical span kept so TV `validBox` (`bottom > top`) never rejects a pulled-in box. */
    const val MIN_SPAN = 0.001

    /** Parses a dot-separated numeric version (`"0.9.134"` -> `[0, 9, 134]`); returns null if malformed. */
    fun parseVersion(version: String?): List<Int>? {
        val raw = version?.trim() ?: return null
        if (raw.isEmpty() || raw.length > 24) return null
        val parts = raw.split('.')
        val numbers = ArrayList<Int>(parts.size)
        for (part in parts) {
            if (part.isEmpty() || !part.all { it in '0'..'9' }) return null
            val parsed = part.toIntOrNull() ?: return null
            numbers.add(parsed)
        }
        return numbers
    }

    /** Compares two numeric dot-separated versions; malformed strings sort before valid ones. */
    fun compareVersions(a: String, b: String): Int {
        val pa = parseVersion(a)
        val pb = parseVersion(b)
        if (pa == null && pb == null) return a.compareTo(b)
        if (pa == null) return -1
        if (pb == null) return 1
        val size = maxOf(pa.size, pb.size)
        for (i in 0 until size) {
            val va = if (i < pa.size) pa[i] else 0
            val vb = if (i < pb.size) pb[i] else 0
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }

    /** True only when [tvVersion] is known to be `>= 0.9.90` (where TV uses `PLACE_GAP = 0.024`). */
    fun hasWideGap(tvVersion: String?): Boolean {
        if (parseVersion(tvVersion) == null) return false
        return compareVersions(tvVersion!!, WIDE_GAP_MIN_VERSION) >= 0
    }

    /**
     * Shapes [box] for the TV according to [placement] and [tvVersion].
     * Always clamps output coordinates to `[0, 1]` with `right > left` and `bottom > top` so the TV's
     * `validBox` never drops the whole box.
     */
    fun forTv(
        box: TextBox?,
        placement: SubtitlePlacement,
        tvVersion: String? = null,
        enabled: Boolean = true,
    ): TextBox? {
        if (box == null) return null
        if (!box.left.isFinite() || !box.top.isFinite() || !box.right.isFinite() || !box.bottom.isFinite()) return null
        val raw = clamp(box)
        if (raw.right <= raw.left || raw.bottom <= raw.top) return null
        if (!enabled) return raw

        return when (placement) {
            SubtitlePlacement.FIXED -> raw
            SubtitlePlacement.COVER -> shapeCover(raw)
            SubtitlePlacement.ABOVE -> shapeAbove(raw, tvVersion)
            SubtitlePlacement.BELOW -> shapeBelow(raw, tvVersion)
        }
    }

    private fun clamp(box: TextBox) = TextBox(
        left = box.left.coerceIn(0.0, 1.0),
        top = box.top.coerceIn(0.0, 1.0),
        right = box.right.coerceIn(0.0, 1.0),
        bottom = box.bottom.coerceIn(0.0, 1.0),
    )

    private fun inflate(raw: TextBox, padX: Double, padY: Double) = TextBox(
        left = (raw.left - padX).coerceIn(0.0, 1.0),
        top = (raw.top - padY).coerceIn(0.0, 1.0),
        right = (raw.right + padX).coerceIn(0.0, 1.0),
        bottom = (raw.bottom + padY).coerceIn(0.0, 1.0),
    )

    private fun shapeCover(raw: TextBox): TextBox {
        if (SubtitleServer.area(raw) >= SubtitleServer.MAX_BOX_AREA) return raw
        val height = raw.bottom - raw.top
        val padY = COVER_PAD_Y + COVER_PAD_Y_RATIO * height
        val padX = COVER_PAD_X
        val full = inflate(raw, padX, padY)
        if (SubtitleServer.area(full) <= SubtitleServer.MAX_BOX_AREA) return full
        var lo = 0.0
        var hi = 1.0
        repeat(24) {
            val mid = (lo + hi) / 2.0
            if (SubtitleServer.area(inflate(raw, padX * mid, padY * mid)) <= SubtitleServer.MAX_BOX_AREA) lo = mid
            else hi = mid
        }
        return inflate(raw, padX * lo, padY * lo)
    }

    private fun shapeAbove(raw: TextBox, tvVersion: String?): TextBox {
        if (!hasWideGap(tvVersion) || raw.top < TV_FLIP_TOP) return raw
        val maxTop = (raw.bottom - MIN_SPAN).coerceAtLeast(raw.top)
        val pulledTop = (raw.top + GAP_PULL_IN).coerceIn(raw.top, maxTop).coerceIn(0.0, 1.0)
        return raw.copy(top = pulledTop)
    }

    private fun shapeBelow(raw: TextBox, tvVersion: String?): TextBox {
        if (!hasWideGap(tvVersion) || raw.bottom > TV_FLIP_BOTTOM) return raw
        val minBottom = (raw.top + MIN_SPAN).coerceAtMost(raw.bottom)
        val pulledBottom = (raw.bottom - GAP_PULL_IN).coerceIn(minBottom, raw.bottom).coerceIn(0.0, 1.0)
        return raw.copy(bottom = pulledBottom)
    }
}
