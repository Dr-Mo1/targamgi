// SPDX-License-Identifier: AGPL-3.0-only
// Phone remote screen for TV subtitle position, size, placement, test and preview (B2).
package com.couchsubs.mobile.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.couchsubs.mobile.R
import com.couchsubs.mobile.Services
import com.couchsubs.mobile.core.SubtitlePlacement
import com.couchsubs.mobile.core.SubtitleTextColor
import com.couchsubs.mobile.service.LiveState
import com.couchsubs.mobile.service.TranslationService
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@Composable
fun TvRemoteScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val settings = Services.settings
    val status by LiveState.status.collectAsState()

    var placement by remember { mutableStateOf(settings.tvPlacement) }
    var bottomPercent by remember { mutableIntStateOf(TvRemoteControl.clampPosition(settings.tvBottomPercent)) }
    var scale by remember { mutableIntStateOf(TvRemoteControl.clampScale(settings.subtitleScale)) }
    var background by remember { mutableIntStateOf(TvRemoteControl.clampBackground(settings.tvBackground)) }
    var textColor by remember { mutableStateOf(settings.textColor) }
    var bold by remember { mutableStateOf(settings.tvBold) }
    var previewing by remember { mutableStateOf(false) }
    var pendingFixedDelta by remember { mutableStateOf<Int?>(null) }
    var lastAutoSampleAt by remember { mutableLongStateOf(0L) }
    var note by remember { mutableStateOf<String?>(null) }

    // Ensure either the live translation server or the standby server is open so the TV receives live changes.
    LaunchedEffect(Unit) {
        TranslationService.ensureServer(context)
        TranslationService.pushStyle()
    }

    // Continuous preview loop: cycles sample lines and clears the TV on stop or screen exit.
    LaunchedEffect(previewing) {
        if (!previewing) return@LaunchedEffect
        val lines = listOf(
            context.getString(R.string.remote_preview_line_1),
            context.getString(R.string.remote_preview_line_2),
            context.getString(R.string.remote_preview_line_3),
            context.getString(R.string.remote_preview_line_4),
            context.getString(R.string.remote_preview_line_5),
        )
        var idx = 0
        try {
            while (isActive) {
                val step = TvRemoteControl.PREVIEW_STEPS[idx]
                TranslationService.sendPreviewSubtitle(context, lines[step.index], step.durationMs)
                delay(step.nextDelayMs)
                idx = TvRemoteControl.nextPreviewIndex(idx, TvRemoteControl.PREVIEW_STEPS.size)
            }
        } finally {
            TranslationService.clearSubtitles()
        }
    }

    fun maybeShowIdleSample() {
        val now = System.currentTimeMillis()
        if (status.connectedTvs > 0 && TvRemoteControl.shouldShowPositionSample(status.running, previewing, now, lastAutoSampleAt)) {
            lastAutoSampleAt = now
            TranslationService.testSubtitle(context, context.getString(R.string.test_subtitle_text))
        }
    }

    fun applyPosition(next: Int, forcePush: Boolean = false) {
        val clamped = TvRemoteControl.clampPosition(next)
        val changed = clamped != bottomPercent || settings.tvBottomPercent != clamped
        bottomPercent = clamped
        settings.tvBottomPercent = clamped
        if (forcePush || !changed) TranslationService.pushStyle()
        maybeShowIdleSample()
    }

    fun nudgePosition(deltaSteps: Int) {
        if (!TvRemoteControl.canMovePosition(placement)) {
            pendingFixedDelta = deltaSteps
            return
        }
        applyPosition(TvRemoteControl.nudgePosition(bottomPercent, deltaSteps))
    }

    fun applyScale(next: Int, forcePush: Boolean = false) {
        val clamped = TvRemoteControl.clampScale(next)
        val changed = clamped != scale || settings.subtitleScale != clamped
        scale = clamped
        settings.subtitleScale = clamped
        if (forcePush || !changed) TranslationService.pushStyle()
        maybeShowIdleSample()
    }

    fun applyBackground(next: Int, forcePush: Boolean = false) {
        val clamped = TvRemoteControl.clampBackground(next)
        val changed = clamped != background || settings.tvBackground != clamped
        background = clamped
        settings.tvBackground = clamped
        if (forcePush || !changed) TranslationService.pushStyle()
        maybeShowIdleSample()
    }

    fun applyTextColor(next: SubtitleTextColor) {
        val changed = next != textColor || settings.textColor != next
        textColor = next
        settings.textColor = next
        if (!changed) TranslationService.pushStyle()
        maybeShowIdleSample()
    }

    fun applyBold(next: Boolean) {
        val changed = next != bold || settings.tvBold != next
        bold = next
        settings.tvBold = next
        if (!changed) TranslationService.pushStyle()
        maybeShowIdleSample()
    }

    val placements = listOf(SubtitlePlacement.COVER, SubtitlePlacement.ABOVE, SubtitlePlacement.BELOW, SubtitlePlacement.FIXED)
    val isFixed = TvRemoteControl.canMovePosition(placement)

    ScreenScaffold(top = { TopBar(stringResource(R.string.remote_title), onBack = onBack) }) {
        Tile(Modifier.fillMaxWidth()) {
            val connected = status.connectedTvs > 0
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Tokens.Space.inline)) {
                StatusLabel(
                    stringResource(if (connected) R.string.remote_tv_connected else R.string.remote_tv_disconnected),
                    ok = connected,
                    live = connected,
                )
                Spacer(Modifier.weight(1f))
                settings.tvName?.takeIf { it.isNotBlank() }?.let { name ->
                    Text(name, style = Tokens.Type.caption, color = Tokens.Color.secondary)
                }
            }
            if (!connected) {
                Text(stringResource(R.string.remote_tv_disconnected_note), style = Tokens.Type.caption, color = Tokens.Color.secondary)
            }
        }

        // Placement selector
        Tile(Modifier.fillMaxWidth()) {
            SectionTitle(stringResource(R.string.settings_placement))
            Segmented(
                listOf(
                    stringResource(R.string.settings_placement_cover),
                    stringResource(R.string.settings_placement_above),
                    stringResource(R.string.settings_placement_below),
                    stringResource(R.string.settings_placement_fixed),
                ),
                placements.indexOf(placement).coerceAtLeast(0),
            ) { index ->
                val chosen = placements[index]
                val changed = chosen != placement
                placement = chosen
                settings.tvPlacement = chosen
                if (!changed) TranslationService.pushStyle()
            }
            Text(stringResource(R.string.settings_placement_note), style = Tokens.Type.caption, color = Tokens.Color.secondary)
        }

        // Position up / down / reset
        Tile(Modifier.fillMaxWidth()) {
            SliderHeader(stringResource(R.string.remote_position_section), "%$bottomPercent")
            if (!isFixed) {
                Text(stringResource(R.string.remote_fixed_only_hint), style = Tokens.Type.caption, color = Tokens.Color.warning)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Tokens.Space.gap)) {
                RepeatableRemoteButton(
                    icon = CouchIcons.ArrowUp,
                    label = stringResource(R.string.remote_move_up),
                    modifier = Modifier.weight(1f),
                    enabled = !isFixed || bottomPercent < TvRemoteControl.POSITION_MAX,
                    repeatable = isFixed,
                ) { nudgePosition(+1) }
                RepeatableRemoteButton(
                    icon = CouchIcons.ArrowDown,
                    label = stringResource(R.string.remote_move_down),
                    modifier = Modifier.weight(1f),
                    enabled = !isFixed || bottomPercent > TvRemoteControl.POSITION_MIN,
                    repeatable = isFixed,
                ) { nudgePosition(-1) }
            }
            GhostButton(stringResource(R.string.remote_reset_position)) {
                applyPosition(TvRemoteControl.POSITION_DEFAULT, forcePush = true)
            }
            Text(stringResource(R.string.remote_position_limits_note), style = Tokens.Type.caption, color = Tokens.Color.secondary)
        }

        // Font size smaller / larger / reset
        Tile(Modifier.fillMaxWidth()) {
            SliderHeader(stringResource(R.string.settings_size), "%$scale")
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Tokens.Space.gap)) {
                RepeatableRemoteButton(
                    icon = CouchIcons.Minus,
                    label = stringResource(R.string.remote_size_smaller),
                    modifier = Modifier.weight(1f),
                    enabled = scale > TvRemoteControl.SCALE_MIN,
                    repeatable = true,
                ) { applyScale(TvRemoteControl.stepScale(scale, -1)) }
                RepeatableRemoteButton(
                    icon = CouchIcons.Plus,
                    label = stringResource(R.string.remote_size_larger),
                    modifier = Modifier.weight(1f),
                    enabled = scale < TvRemoteControl.SCALE_MAX,
                    repeatable = true,
                ) { applyScale(TvRemoteControl.stepScale(scale, +1)) }
            }
            GhostButton(stringResource(R.string.remote_reset_size)) {
                applyScale(TvRemoteControl.SCALE_DEFAULT, forcePush = true)
            }
        }

        // Background darkness slider + -/+ buttons + reset
        Tile(Modifier.fillMaxWidth()) {
            SliderHeader(stringResource(R.string.settings_background), "%$background")
            Slider(
                value = background.toFloat(),
                onValueChange = { applyBackground(Math.round(it)) },
                valueRange = TvRemoteControl.BACKGROUND_MIN.toFloat()..TvRemoteControl.BACKGROUND_MAX.toFloat(),
                steps = 19,
                colors = couchSliderColors(),
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Tokens.Space.gap)) {
                RepeatableRemoteButton(
                    icon = CouchIcons.Minus,
                    label = stringResource(R.string.remote_background_lighter),
                    modifier = Modifier.weight(1f),
                    enabled = background > TvRemoteControl.BACKGROUND_MIN,
                    repeatable = true,
                ) { applyBackground(TvRemoteControl.stepBackground(background, -1)) }
                RepeatableRemoteButton(
                    icon = CouchIcons.Plus,
                    label = stringResource(R.string.remote_background_darker),
                    modifier = Modifier.weight(1f),
                    enabled = background < TvRemoteControl.BACKGROUND_MAX,
                    repeatable = true,
                ) { applyBackground(TvRemoteControl.stepBackground(background, +1)) }
            }
            GhostButton(stringResource(R.string.remote_reset_background)) {
                applyBackground(TvRemoteControl.BACKGROUND_DEFAULT, forcePush = true)
            }
            Text(stringResource(R.string.remote_background_note), style = Tokens.Type.caption, color = Tokens.Color.secondary)
        }

        // Text color chips + bold switch
        Tile(Modifier.fillMaxWidth()) {
            SectionTitle(stringResource(R.string.remote_look_section))
            TileLabel(stringResource(R.string.remote_text_color))
            val colors = SubtitleTextColor.entries
            Segmented(
                colors.map { option ->
                    stringResource(if (option == SubtitleTextColor.YELLOW) R.string.settings_color_yellow else R.string.settings_color_white)
                },
                colors.indexOf(textColor).coerceAtLeast(0),
            ) { index ->
                applyTextColor(colors[index])
            }
            RowItem(stringResource(R.string.remote_bold)) {
                Switch(checked = bold, onCheckedChange = { applyBold(it) })
            }
        }

        // Test subtitle & continuous preview
        Tile(Modifier.fillMaxWidth()) {
            SectionTitle(stringResource(R.string.remote_test_section))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Tokens.Space.gap)) {
                SecondaryButton(stringResource(R.string.remote_test_button), Modifier.weight(1f)) {
                    previewing = false
                    val waiting = TranslationService.connectedTvs() == 0
                    val ok = TranslationService.testSubtitle(context, context.getString(R.string.test_subtitle_text))
                    note = when {
                        !ok -> context.getString(R.string.settings_test_needs_start)
                        waiting -> context.getString(R.string.settings_test_tv_not_connected)
                        else -> null
                    }
                }
                if (previewing) {
                    PrimaryButton(stringResource(R.string.remote_preview_stop), Modifier.weight(1f)) {
                        previewing = false
                    }
                } else {
                    SecondaryButton(stringResource(R.string.remote_preview_start), Modifier.weight(1f)) {
                        note = if (TranslationService.connectedTvs() == 0) context.getString(R.string.settings_test_tv_not_connected) else null
                        previewing = true
                    }
                }
            }
            Text(stringResource(R.string.remote_test_note), style = Tokens.Type.caption, color = Tokens.Color.secondary)
        }

        AnimatedNote(note, Tokens.Color.secondary)
    }

    pendingFixedDelta?.let { delta ->
        AlertDialog(
            onDismissRequest = { pendingFixedDelta = null },
            title = { Text(stringResource(R.string.remote_switch_fixed_title)) },
            text = { Text(stringResource(R.string.remote_switch_fixed_body)) },
            confirmButton = {
                TextButton(onClick = {
                    pendingFixedDelta = null
                    placement = SubtitlePlacement.FIXED
                    settings.tvPlacement = SubtitlePlacement.FIXED
                    applyPosition(TvRemoteControl.nudgePosition(bottomPercent, delta), forcePush = true)
                }) { Text(stringResource(R.string.remote_switch_fixed_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingFixedDelta = null }) { Text(stringResource(R.string.cancel)) }
            },
            containerColor = Tokens.Color.surface2,
        )
    }
}

@Composable
private fun RepeatableRemoteButton(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    repeatable: Boolean = true,
    onStep: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val currentOnStep by rememberUpdatedState(onStep)
    val currentEnabled by rememberUpdatedState(enabled)
    val currentRepeatable by rememberUpdatedState(repeatable)
    var pressed by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(Tokens.Radius.control)

    Box(
        modifier
            .heightIn(min = 64.dp)
            .scale(if (pressed) 0.96f else 1f)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(shape)
            .background(if (pressed) Tokens.Color.raised else Tokens.Color.surface2)
            .border(1.dp, if (pressed) Tokens.Color.accent else Tokens.Color.borderStrong, shape)
            .semantics {
                contentDescription = label
                role = Role.Button
                onClick {
                    if (currentEnabled) {
                        currentOnStep()
                        true
                    } else false
                }
            }
            .pointerInput(enabled, repeatable) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    if (!currentEnabled) return@awaitEachGesture
                    pressed = true
                    currentOnStep()
                    val job = if (currentRepeatable) {
                        scope.launch {
                            delay(TvRemoteControl.REPEAT_INITIAL_DELAY_MS)
                            while (isActive && currentEnabled) {
                                currentOnStep()
                                delay(TvRemoteControl.REPEAT_INTERVAL_MS)
                            }
                        }
                    } else null
                    try {
                        waitForUpOrCancellation()
                    } finally {
                        job?.cancel()
                        pressed = false
                    }
                }
            }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(Tokens.Space.hair)) {
            Icon(icon, null, tint = Tokens.Color.text, modifier = Modifier.size(22.dp))
            Text(label, style = Tokens.Type.caption, color = Tokens.Color.text, textAlign = TextAlign.Center)
        }
    }
}
