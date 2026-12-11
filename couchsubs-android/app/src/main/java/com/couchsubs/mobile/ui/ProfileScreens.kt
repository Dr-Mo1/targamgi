// SPDX-License-Identifier: AGPL-3.0-only
// Profil (cihazlar ve tercihler; hesap yok) ve ayarlar (tuval: Telefon-Profil, -Ayarlar).
package com.couchsubs.mobile.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.couchsubs.mobile.R
import com.couchsubs.mobile.Services
import com.couchsubs.mobile.account.Backend
import com.couchsubs.mobile.core.SubtitleBackgroundShape
import com.couchsubs.mobile.core.SubtitlePlacement
import com.couchsubs.mobile.core.SubtitleTextColor
import com.couchsubs.mobile.core.TvDisplayMode
import com.couchsubs.mobile.remoteplay.LoginPasscode
import com.couchsubs.mobile.service.TranslationService
import com.couchsubs.mobile.settings.AppSettings
import com.couchsubs.mobile.settings.EngineChoice
import com.couchsubs.mobile.settings.SubtitlePlace
import com.couchsubs.mobile.settings.SubtitleTarget
import com.couchsubs.mobile.translation.AiModel
import com.couchsubs.mobile.translation.AiRequest
import com.couchsubs.mobile.translation.AiProvider
import com.couchsubs.mobile.translation.KeyCheck
import com.couchsubs.mobile.translation.OnlineKeyState
import com.couchsubs.mobile.translation.aiProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.couchsubs.mobile.tv.FoundTv
import com.couchsubs.mobile.tv.TvDiscovery


/**
 * Profil (tuval Telefon-Profil, hesapsız): cihazlar (PS5, TV'ler), ikinci PSN hesabı, bildirimler, ortak havuz,
 * kullanım verisi ve gizlilik. Uygulamada hesap ya da giriş yoktur.
 */
@Composable
fun ProfileScreen(onBack: () -> Unit, onSettings: () -> Unit, onPairing: () -> Unit, onTarget: () -> Unit, onPsn: () -> Unit) {
    val context = LocalContext.current
    val settings = Services.settings
    var tvs by remember { mutableStateOf<List<FoundTv>?>(null) }
    var notifyDisconnect by remember { mutableStateOf(settings.notifyDisconnect) }
    var notifyPacks by remember { mutableStateOf(settings.notifyNewPacks) }
    var askGame by remember { mutableStateOf(settings.askGame) }
    var speakerNames by remember { mutableStateOf(settings.showSpeakerNames) }
    var speakerColors by remember { mutableStateOf(settings.speakerColors) }
    var gameAreaPresets by remember { mutableStateOf(settings.gameAreaPresets) }
    var setTextApart by remember { mutableStateOf(settings.setTextApart) }
    var fastReading by remember { mutableStateOf(settings.fastSubtitleDetection) }
    var gamePhone by remember { mutableStateOf(settings.autoReadGamePhone) }
    var subtitleBackground by remember { mutableStateOf(settings.watchSubtitleBackground) }
    var misreadWait by remember { mutableStateOf(settings.misreadWaitMs) }
    var partialWait by remember { mutableStateOf(settings.partialWaitMs) }
    var backgroundPip by remember { mutableStateOf(settings.backgroundPip) }
    val liveStatus by com.couchsubs.mobile.service.LiveState.status.collectAsState()
    val showGta6Settings = com.couchsubs.mobile.core.GameSpecificSettings.showGta6Settings(
        liveGame = liveStatus.game,
        rememberedGame = settings.currentConsoleKey()?.let { settings.lastGame(it) },
    )
    LaunchedEffect(Unit) { tvs = withContext(Dispatchers.IO) { runCatching { TvDiscovery.search() }.getOrDefault(emptyList()) } }
    ScreenScaffold(top = { TopBar(stringResource(R.string.profile), onBack = onBack) { SettingsAction(onSettings) } }) {
        TwoColumns(
            { StatusTile(CouchIcons.Gamepad, stringResource(R.string.platform_ps), settings.console?.name ?: stringResource(R.string.profile_not_paired), it,
                corner = { if (settings.console != null) StatusLabel(stringResource(R.string.main_paired)) }, chevron = true, onClick = onPairing) },
            { StatusTile(Icons.Filled.Person, stringResource(R.string.profile_psn),
                stringResource(if (settings.accountId != null) R.string.profile_psn_linked_short else R.string.profile_psn_missing), it,
                chevron = true, onClick = onPsn) },
        )
        Tile(Modifier.fillMaxWidth(), onClick = onTarget) {
            TileLabel(stringResource(R.string.profile_tvs))
            Text(targetName(settings), style = Tokens.Type.title, color = Tokens.Color.text)
            when (val found = tvs) {
                null -> Text(stringResource(R.string.target_searching), style = Tokens.Type.caption, color = Tokens.Color.secondary)
                else -> Text(if (found.isEmpty()) stringResource(R.string.target_tvs_none) else found.joinToString { it.name },
                    style = Tokens.Type.caption, color = Tokens.Color.secondary)
            }
        }
        TranslationLanguageTile()
        RowList(listOf(
            { RowItem(stringResource(R.string.notify_disconnect)) { Switch(notifyDisconnect, { notifyDisconnect = it; settings.notifyDisconnect = it }) } },
            // iPhone ile aynı ad ve açıklama (orada Resim içinde resim penceresi çeviriyi ayakta tutar).
            { RowItem(stringResource(R.string.settings_background_pip), stringResource(R.string.settings_background_pip_short)) {
                Switch(backgroundPip, { backgroundPip = it; settings.backgroundPip = it })
            } },
            { RowItem(stringResource(R.string.notify_packs)) { Switch(notifyPacks, { notifyPacks = it; settings.notifyNewPacks = it }) } },
        ))
        RowList(listOf<@Composable () -> Unit>(
            { RowItem(stringResource(R.string.settings_ask_game), stringResource(R.string.settings_ask_game_short)) {
                Switch(askGame, { askGame = it; settings.askGame = it })
            } },
            { RowItem(stringResource(R.string.settings_speaker_names), stringResource(R.string.settings_speaker_names_short)) {
                Switch(speakerNames, { speakerNames = it; settings.showSpeakerNames = it })
            } },
            { RowItem(stringResource(R.string.settings_speaker_colors), stringResource(R.string.settings_speaker_colors_short)) {
                Switch(speakerColors, { speakerColors = it; settings.speakerColors = it; TranslationService.setSpeakerColors(it) })
            } },
            { RowItem(stringResource(R.string.settings_game_area_presets), stringResource(R.string.settings_game_area_presets_short)) {
                Switch(gameAreaPresets, { gameAreaPresets = it; settings.gameAreaPresets = it })
            } },
            { TranslationContentTile() },
            { RowItem(stringResource(R.string.settings_set_text_apart), stringResource(R.string.settings_set_text_apart_short)) {
                Switch(setTextApart, { setTextApart = it; settings.setTextApart = it; TranslationService.setTextApart(it) })
            } },
            { RowItem(stringResource(R.string.settings_fast_reading), stringResource(R.string.settings_fast_reading_short)) {
                Switch(fastReading, { fastReading = it; settings.fastSubtitleDetection = it })
            } },
        ) + (if (showGta6Settings) listOf<@Composable () -> Unit>(
            { RowItem(stringResource(R.string.settings_game_phone)) {
                Switch(gamePhone, { gamePhone = it; settings.autoReadGamePhone = it })
            } },
            { RowItem(stringResource(R.string.settings_subtitle_background), stringResource(R.string.settings_subtitle_background_short)) {
                Switch(subtitleBackground, { subtitleBackground = it; settings.watchSubtitleBackground = it })
            } },
        ) else emptyList()) + listOf<@Composable () -> Unit>(
            // Windows, Mac ve iPhone'daki iki bekleme kaydırıcısı: aynı ad ve açıklama, 0–1 sn, 0,1 sn adım.
            { Column {
                WaitSlider(stringResource(R.string.settings_misread_wait), stringResource(R.string.settings_misread_wait_note), misreadWait) {
                    misreadWait = it; settings.misreadWaitMs = it
                }
                WaitSlider(stringResource(R.string.settings_partial_wait), stringResource(R.string.settings_partial_wait_note), partialWait) {
                    partialWait = it; settings.partialWaitMs = it
                }
                Text(stringResource(R.string.settings_waits_note), style = Tokens.Type.caption, color = Tokens.Color.secondary)
                GhostButton(stringResource(R.string.settings_waits_defaults)) {
                    misreadWait = com.couchsubs.mobile.core.SubtitlePipeline.PACK_WAIT_MS
                    partialWait = com.couchsubs.mobile.core.SubtitlePipeline.CLEAN_WAIT_MS
                    settings.misreadWaitMs = misreadWait
                    settings.partialWaitMs = partialWait
                }
            } },
            { RowItem(stringResource(R.string.profile_privacy), onClick = { open(context, context.getString(R.string.url_privacy)) }) },
            { RowItem(stringResource(R.string.profile_help), onClick = { open(context, context.getString(R.string.url_help)) }) },
        ))
        Text(stringResource(R.string.profile_no_account), style = Tokens.Type.caption, color = Tokens.Color.secondary)
    }
}

/** Ayarlar (tuval Telefon-Ayarlar): motor ve anahtar, altyazı görünümü, paketler, hedef, PS5, hakkında. */
@Composable
fun SettingsScreen(onBack: () -> Unit, onPacks: () -> Unit, onTarget: () -> Unit, onPairing: () -> Unit, onTvInstall: () -> Unit = {},
                   onPlatform: () -> Unit = {}, onDemo: () -> Unit = {}, onProfile: () -> Unit = {}, onRemote: () -> Unit = {}) {
    val context = LocalContext.current
    val settings = Services.settings
    var section by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(0) }
    androidx.activity.compose.BackHandler(section != 0) { section = 0 }
    var engine by remember { mutableStateOf(settings.engine) }
    var translationStyle by remember { mutableStateOf(settings.translationStyle) }
    val serverAvailable = com.couchsubs.mobile.translation.TargamgiGate.isAvailable()
    // Anahtar kaydedilmeden önce denenir (iPhone gibi): yalnız kabul edilen anahtar gizli depoya yazılır.
    var key by remember(engine) { mutableStateOf("") }
    var saved by remember(engine) { mutableStateOf(!settings.apiKey(engine).isNullOrBlank()) }
    var checking by remember { mutableStateOf(false) }
    var keyRejected by remember(engine) { mutableStateOf(false) }
    var keyNotStored by remember(engine) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var scale by remember { mutableStateOf(settings.subtitleScale.toFloat()) }
    var color by remember { mutableStateOf(settings.textColor) }
    var background by remember { mutableStateOf(settings.tvBackground.toFloat()) }
    var shape by remember { mutableStateOf(settings.tvBackgroundShape) }
    var screenOn by remember { mutableStateOf(settings.keepScreenOn) }
    var stackPrevious by remember { mutableStateOf(settings.stackPrevious) }
    var displayMode by remember { mutableStateOf(settings.tvDisplayMode) }
    var placement by remember { mutableStateOf(settings.tvPlacement) }
    var bottomPercent by remember { mutableStateOf(settings.tvBottomPercent.toFloat()) }
    var accuratePlacement by remember { mutableStateOf(settings.accuratePlacement) }
    var passcode by remember { mutableStateOf(settings.loginPasscode ?: "") }
    val segment = if (serverAvailable) when (engine) {
        EngineChoice.SERVER -> 0
        EngineChoice.FREE -> 1
        EngineChoice.GEMINI -> 2
        else -> 3
    } else when (engine) {
        EngineChoice.FREE -> 0
        EngineChoice.DEEPL -> 1
        EngineChoice.GEMINI -> 2
        else -> 3
    }
    fun choose(choice: EngineChoice) {
        engine = choice
        settings.engine = choice
    }
    if (section == 5) {
        ProblemReportScreen { section = 0 }
        return
    }
    if (section == 4) {
        OpenSourceScreen { section = 0 }
        return
    }
    androidx.compose.runtime.key(section) {
        ScreenScaffold(top = { TopBar(stringResource(when (section) {
            1 -> R.string.targamgi_appearance
            2 -> R.string.targamgi_content
            3 -> R.string.targamgi_devices
            else -> R.string.settings
        }), onBack = { if (section != 0) section = 0 else onBack() }) }) {
            if (section == 0) {
                    AppLanguageRow(settings)
                    HomeUpdateButton()
                    AccountSettingsTile()
                    PackSummaryTile(onPacks, style = translationStyle)
                    RowList(listOf(
                        { RowItem(stringResource(R.string.targamgi_appearance), onClick = { section = 1 }) },
                        { RowItem(stringResource(R.string.targamgi_content), onClick = { section = 2 }) },
                        { RowItem(stringResource(R.string.targamgi_devices), onClick = { section = 3 }) },
                        { RowItem(stringResource(R.string.profile), onClick = onProfile) },
                    ))
                    SubtitlePlaceTile(
                        settings = settings,
                        connectedTvs = com.couchsubs.mobile.service.LiveState.status.collectAsState().value.connectedTvs,
                        onSetupTv = onTarget,
                    )
                    TranslationLanguageTile(translationStyle)
                    TranslationStyleTile(translationStyle) {
                        translationStyle = it
                        settings.translationStyle = it
                    }
            }
            if (section == 2) {
                    GameSection(com.couchsubs.mobile.service.LiveState.status.collectAsState().value)
                    TranslationContentTile()
                    AreaProfileTile()
                    GameProfilesTile()
                    AreaTile()
                    ExtraAreasTile()
            }
            if (section == 3) {
                // Erişim anahtarı yenilenince ikinci ekran adresi ve QR kodu da yenilenir.
                var keyVersion by remember { mutableStateOf(0) }
                val liveStatus by com.couchsubs.mobile.service.LiveState.status.collectAsState()
                SubtitlePlaceTile(settings = settings, connectedTvs = liveStatus.connectedTvs, onSetupTv = onTarget)
                TvAppUpdateCard { onTvInstall() }
                SecondScreenTile(version = keyVersion)
                Tile(Modifier.fillMaxWidth()) {
                    // "TV'yi eşle" (iPhone ile aynı): çeviri sürmese de iki dakika eşleşme açılır; TV kod gösterirse bu
                    // telefonda açılan "Bu TV eşleşsin mi?" penceresinde onaylanır.
                    var pairingOpened by remember { mutableStateOf(false) }
                    SecondaryButton(stringResource(R.string.settings_pair_tv)) { pairingOpened = TranslationService.openPairing(context) }
                    if (pairingOpened && com.couchsubs.mobile.service.LiveState.status.collectAsState().value.connectedTvs == 0)
                        Text(stringResource(R.string.settings_pair_tv_note), style = Tokens.Type.caption, color = Tokens.Color.secondary)
                    // OBS katmanı adresi (Mac ve Windows'taki gibi adres görünür ve kopyalanır; telefonda ayrıca paylaşılır).
                    var address by remember { mutableStateOf(TranslationService.viewerAddress()) }
                    var addressCopied by remember { mutableStateOf(false) }
                    LaunchedEffect(addressCopied) {
                        if (addressCopied) {
                            kotlinx.coroutines.delay(1500)
                            addressCopied = false
                        }
                    }
                    address?.let { shown ->
                        TileLabel(stringResource(R.string.obs_overlay))
                        androidx.compose.foundation.text.selection.SelectionContainer {
                            Text(shown, style = Tokens.Type.caption, color = Tokens.Color.text)
                        }
                        Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(Tokens.Space.gap)) {
                            SecondaryButton(stringResource(if (addressCopied) R.string.history_copied else R.string.history_copy), Modifier.weight(1f)) {
                                context.getSystemService(android.content.ClipboardManager::class.java)?.setPrimaryClip(android.content.ClipData.newPlainText(context.getString(R.string.app_name), shown))
                                addressCopied = true
                            }
                            SecondaryButton(stringResource(R.string.share), Modifier.weight(1f)) {
                                val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
                                    .putExtra(android.content.Intent.EXTRA_TEXT, shown)
                                runCatching { context.startActivity(android.content.Intent.createChooser(send, null)) }
                            }
                        }
                    }
                    androidx.compose.material3.TextButton(onClick = {
                        TranslationService.renewAccessKey()
                        address = TranslationService.viewerAddress()
                        keyVersion++
                    }){ Text(stringResource(R.string.tv_key_renew)) }
                    if (com.couchsubs.mobile.service.LiveState.status.collectAsState().value.legacyTv) Text(stringResource(R.string.tv_legacy_warning))
                }
            }
            if (section == 0) {
                Tile(Modifier.fillMaxWidth()) {
                    TileLabel(stringResource(R.string.settings_engine))
                    if (serverAvailable) {
                        Segmented(listOf(stringResource(R.string.engine_server_short), stringResource(R.string.engine_free_short),
                            stringResource(R.string.engine_gemini), stringResource(R.string.engine_other)), segment) { index ->
                            choose(when (index) {
                                0 -> EngineChoice.SERVER
                                1 -> EngineChoice.FREE
                                2 -> EngineChoice.GEMINI
                                else -> if (engine == EngineChoice.DEEPL || engine == EngineChoice.OPENAI || engine == EngineChoice.CLAUDE || engine == EngineChoice.LOCAL) engine else EngineChoice.DEEPL
                            })
                        }
                        if (segment == 3) Segmented(listOf(stringResource(R.string.engine_deepl), stringResource(R.string.engine_openai),
                            stringResource(R.string.engine_claude), stringResource(R.string.engine_local)),
                            when (engine) { EngineChoice.OPENAI -> 1; EngineChoice.CLAUDE -> 2; EngineChoice.LOCAL -> 3; else -> 0 }) {
                            choose(when (it) { 1 -> EngineChoice.OPENAI; 2 -> EngineChoice.CLAUDE; 3 -> EngineChoice.LOCAL; else -> EngineChoice.DEEPL })
                        }
                    } else {
                        Segmented(listOf(stringResource(R.string.engine_free_short), stringResource(R.string.engine_deepl), stringResource(R.string.engine_gemini), stringResource(R.string.engine_other)), segment) { index ->
                            choose(when (index) {
                                0 -> EngineChoice.FREE
                                1 -> EngineChoice.DEEPL
                                2 -> EngineChoice.GEMINI
                                else -> if (engine == EngineChoice.CLAUDE || engine == EngineChoice.LOCAL) engine else EngineChoice.OPENAI
                            })
                        }
                        // Diğer: OpenAI, Claude ya da yerel model (aynı ağdaki bilgisayarda Ollama / LM Studio; iPhone ile aynı).
                        if (segment == 3) Segmented(listOf(stringResource(R.string.engine_openai), stringResource(R.string.engine_claude), stringResource(R.string.engine_local)),
                            when (engine) { EngineChoice.CLAUDE -> 1; EngineChoice.LOCAL -> 2; else -> 0 }) {
                            choose(when (it) { 1 -> EngineChoice.CLAUDE; 2 -> EngineChoice.LOCAL; else -> EngineChoice.OPENAI })
                        }
                    }
                    if (engine == EngineChoice.SERVER) {
                        Text(stringResource(R.string.settings_engine_server_note), style = Tokens.Type.caption, color = Tokens.Color.secondary)
                    }
                    if (engine == EngineChoice.FREE && serverAvailable && settings.translationLanguage == "ar") {
                        Text(stringResource(R.string.settings_engine_free_warning), style = Tokens.Type.caption, color = Tokens.Color.danger)
                    }
                    // Model seçimi üç hizmette de var (Mac ve Windows ile aynı liste ve varsayılanlar); yerel modelde ad yazılır.
                    engine.aiProvider?.takeIf { it != AiProvider.LOCAL }?.let { provider -> androidx.compose.runtime.key(provider) { AiModelChoice(settings, provider) } }
                    if (engine == EngineChoice.LOCAL) LocalAiSection(settings)
                    if (engine != EngineChoice.SERVER && engine != EngineChoice.FREE && engine != EngineChoice.LOCAL) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TileLabel(stringResource(R.string.settings_key_for, engineName(context)))
                            Spacer(Modifier.weight(1f))
                            AnimatedVisibility(saved, enter = fadeIn(), exit = fadeOut()) { StatusLabel(stringResource(R.string.settings_key_saved)) }
                        }
                        if (saved) {
                            GhostButton(stringResource(R.string.settings_key_remove)) {
                                settings.setApiKey(engine, null)
                                saved = false
                            }
                            // Mac ve Windows'taki kullanım satırı (#625): kayıtlı DeepL anahtarının bu ayki karakter kullanımı.
                            if (engine == EngineChoice.DEEPL) DeepLUsageNote(settings)
                        } else {
                            if (serverAvailable && settings.translationLanguage == "ar") {
                                Text(stringResource(R.string.settings_key_missing_server_fallback), style = Tokens.Type.caption, color = Tokens.Color.warning)
                            }
                            Field(key, { key = it; keyRejected = false; keyNotStored = false }, stringResource(R.string.settings_key), secret = true)
                            SecondaryButton(stringResource(if (checking) R.string.settings_key_checking else R.string.settings_key_save),
                                enabled = !checking && key.isNotBlank()) {
                                val choice = engine
                                val typed = key.trim()
                                checking = true
                                keyRejected = false
                                keyNotStored = false
                                scope.launch {
                                    val logName = choice.aiProvider?.id ?: "deepl"
                                    Backend.breadcrumb("API anahtarı testi başladı: $logName")
                                    val state = withContext(Dispatchers.IO) {
                                        val provider = choice.aiProvider
                                        if (provider == null) KeyCheck.deepL(typed)
                                        else {
                                            val model = AiModel.selected(AiModel.load(context)[provider.id].orEmpty(), settings.aiModel(provider))
                                            if (model == null) OnlineKeyState.UNREACHABLE else KeyCheck.ai(provider, typed, model, target = settings.translationLanguage)
                                        }
                                    }
                                    if (state != OnlineKeyState.VALID) Backend.breadcrumb("API anahtarı testi sonucu: $logName $state")
                                    // Hizmet kabul etse de Keystore'a yazılamayan anahtar kayıtlı sayılmaz (Mac ile aynı).
                                    val stored = KeyCheck.accepted(state) && withContext(Dispatchers.IO) { settings.storeApiKey(choice, typed) }
                                    if (KeyCheck.accepted(state) && !stored) Backend.breadcrumb("API anahtarı gizli depoya kaydedilemedi: $logName")
                                    checking = false
                                    if (stored) {
                                        if (engine == choice) {
                                            saved = true
                                            key = ""
                                        }
                                    } else if (engine == choice) {
                                        if (KeyCheck.accepted(state)) keyNotStored = true else keyRejected = true
                                    }
                                }
                            }
                            AnimatedNote(when {
                                keyNotStored -> stringResource(R.string.settings_key_not_stored)
                                keyRejected -> stringResource(R.string.settings_key_rejected)
                                else -> null
                            })
                        }
                    }
                    // Ek talimat (#306) yalnız yapay zekâ motorlarında; DeepL'de yoktur (iPhone ile aynı).
                    if (engine.aiProvider != null) AiInstructionField(settings)
                    Text(stringResource(R.string.settings_engine_note), style = Tokens.Type.caption, color = Tokens.Color.secondary)
                }
            }
            if (section == 1) {
                SubtitleSpeakerTile()
                // Altyazı görünümü üç karoya bölünür (yazı, arka plan, TV'de); her karonun headline başlığı var.
                Tile(Modifier.fillMaxWidth()) {
                    SectionTitle(stringResource(R.string.settings_text_size))
                    SliderHeader(stringResource(R.string.settings_size), "%${Math.round(scale)}")
                    // %10 adımlarla %40–160 (iPhone ile aynı): 13 değer, aradaki 11 durak.
                    Slider(scale, { scale = it; settings.subtitleScale = Math.round(it) },
                        valueRange = AppSettings.MIN_SUBTITLE_SCALE.toFloat()..AppSettings.MAX_SUBTITLE_SCALE.toFloat(),
                        steps = (AppSettings.MAX_SUBTITLE_SCALE - AppSettings.MIN_SUBTITLE_SCALE) / 10 - 1, colors = couchSliderColors())
                    // Önizleme altyazı içeriğidir: boyu ölçeğe göre değişir.
                    Box(Modifier.fillMaxWidth().background(Tokens.Color.bg.copy(alpha = background / 100f), RoundedCornerShape(Tokens.Radius.inner)).padding(Tokens.Space.tile),
                        contentAlignment = Alignment.Center) {
                        Text(stringResource(R.string.settings_preview), style = Tokens.Type.subtitleCurrent.copy(fontSize = Tokens.Type.subtitleCurrent.fontSize * (scale / 100f)),
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                            color = if (color == SubtitleTextColor.YELLOW) Tokens.Color.accentText else Tokens.Color.text)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TileLabel(stringResource(R.string.settings_color))
                        Spacer(Modifier.weight(1f))
                        Row(Modifier.selectableGroup()) {
                            SubtitleTextColor.entries.forEach { option ->
                                ColorSwatch(option, selected = color == option) {
                                    color = option
                                    settings.textColor = option
                                }
                            }
                        }
                    }
                    RowItem(stringResource(R.string.settings_stack_previous)) { Switch(stackPrevious, { stackPrevious = it; settings.stackPrevious = it }) }
                    Text(stringResource(R.string.settings_stack_previous_note), style = Tokens.Type.caption, color = Tokens.Color.secondary)
                }
                // TV'deki kutu: %100 tamamen opak olur ve oyundaki İngilizce yazıyı kapatır; bant ekranın iki kenarına uzanır.
                Tile(Modifier.fillMaxWidth()) {
                    SectionTitle(stringResource(R.string.settings_section_background))
                    SliderHeader(stringResource(R.string.settings_background), "%${background.toInt()}")
                    Slider(background, { background = it; settings.tvBackground = it.toInt() }, valueRange = 0f..100f, steps = 19,
                        colors = couchSliderColors())
                    TileLabel(stringResource(R.string.settings_background_area))
                    Segmented(listOf(stringResource(R.string.settings_background_fit), stringResource(R.string.settings_background_band)),
                        if (shape == SubtitleBackgroundShape.BAND) 1 else 0) {
                        shape = if (it == 1) SubtitleBackgroundShape.BAND else SubtitleBackgroundShape.FIT
                        settings.tvBackgroundShape = shape
                    }
                    Text(stringResource(R.string.settings_background_note), style = Tokens.Type.caption, color = Tokens.Color.secondary)
                }
                // Yeri seçimi OBS katmanında da geçerlidir ("Yalnız OBS (yayın)"; iPhone ile aynı). Görüntü modu yalnız TV içindir.
                if (settings.target.showsOnTv || settings.target == SubtitleTarget.OBS) Tile(Modifier.fillMaxWidth()) {
                    SectionTitle(stringResource(R.string.settings_section_tv))
                    // TV'de çevirinin yeri (Mac ve Windows'taki Yeri seçimi, iPhone ile aynı): üstünde/altında seçilince oyundaki
                    // İngilizce altyazı da görünür; sabit yerde yükseklik kaydırıcıyla ayarlanır, bırakınca TV'de örnek altyazı çıkar.
                    val placements = listOf(SubtitlePlacement.COVER, SubtitlePlacement.ABOVE, SubtitlePlacement.BELOW, SubtitlePlacement.FIXED)
                    TileLabel(stringResource(R.string.settings_placement))
                    Segmented(listOf(stringResource(R.string.settings_placement_cover), stringResource(R.string.settings_placement_above),
                        stringResource(R.string.settings_placement_below), stringResource(R.string.settings_placement_fixed)),
                        placements.indexOf(placement).coerceAtLeast(0)) {
                        placement = placements[it]
                        settings.tvPlacement = placement
                    }
                    if (placement == SubtitlePlacement.FIXED) {
                        SliderHeader(stringResource(R.string.settings_position_height), "%${bottomPercent.toInt()}")
                        Slider(bottomPercent, { bottomPercent = it; settings.tvBottomPercent = it.toInt() }, valueRange = 0f..85f,
                            onValueChangeFinished = { TranslationService.testSubtitle(context, context.getString(R.string.test_subtitle_text)) },
                            colors = couchSliderColors())
                        Text(stringResource(R.string.settings_placement_fixed_note), style = Tokens.Type.caption, color = Tokens.Color.secondary)
                    } else {
                        Text(stringResource(R.string.settings_placement_note), style = Tokens.Type.caption, color = Tokens.Color.secondary)
                    }
                    RowItem(stringResource(R.string.settings_accurate_placement), stringResource(R.string.settings_accurate_placement_short)) {
                        Switch(accuratePlacement, {
                            accuratePlacement = it
                            settings.accuratePlacement = it
                            TranslationService.setAccuratePlacement(it)
                        })
                    }
                    // Yalnız Android TV uygulaması kullanır: bazı TV'lerde (ör. TCL) uygulama içindeki PS5 görüntüsü siyah kalıyor.
                    // Katman'da TV, PS5'i kendi HDMI girişinde gösterir (Mac ve Windows'taki Görüntü modu seçimi, iPhone ile aynı).
                    if (settings.target.showsOnTv) {
                        RowItem(stringResource(R.string.remote_open), stringResource(R.string.remote_open_note), onClick = onRemote)
                        TileLabel(stringResource(R.string.settings_display_mode))
                        Segmented(listOf(stringResource(R.string.settings_display_mode_in_app), stringResource(R.string.settings_display_mode_overlay)),
                            if (displayMode == TvDisplayMode.OVERLAY) 1 else 0) {
                            displayMode = if (it == 1) TvDisplayMode.OVERLAY else TvDisplayMode.IN_APP
                            settings.tvDisplayMode = displayMode
                        }
                        Text(stringResource(R.string.settings_display_mode_note), style = Tokens.Type.caption, color = Tokens.Color.secondary)
                    }
                }
            }
            if (section == 3) {
                RowList(listOf({ RowItem(stringResource(R.string.settings_screen_on)) { Switch(screenOn, { screenOn = it; settings.keepScreenOn = it }) } }))
                // Telefon kilitlenince ne olduğu açıkça yazar; pil kısıtlaması açıksa ayara giden düğme de çıkar.
                Text(stringResource(R.string.settings_screen_on_note), style = Tokens.Type.caption, color = Tokens.Color.secondary)
                BackgroundLimitNote()
                // Altyazı alanı ve ek alanlar (iPhone ile aynı sırada: görünümden sonra).
                if (settings.translationLanguage == "tr") DubbingTile()
                // İkinci hesabın PS5 giriş şifresi: yalnız 4 hane gizli depoya (Keystore) yazılır; silinince kaldırılır.
                Tile(Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TileLabel(stringResource(R.string.settings_passcode))
                        Spacer(Modifier.weight(1f))
                        if (LoginPasscode.normalized(passcode) != null) StatusLabel(stringResource(R.string.settings_key_saved))
                    }
                    Field(passcode, { value ->
                        passcode = value.filter { it in '0'..'9' }.take(LoginPasscode.LENGTH)
                        settings.loginPasscode = passcode
                    }, stringResource(R.string.settings_passcode_field), secret = true,
                        keyboard = KeyboardOptions(keyboardType = KeyboardType.NumberPassword))
                    Text(stringResource(R.string.settings_passcode_note), style = Tokens.Type.caption, color = Tokens.Color.secondary)
                }
                var xboxAudio by remember { mutableStateOf(settings.xboxAudioOnDevice) }
                RowList(listOfNotNull<@Composable () -> Unit>(
                    { RowItem(stringResource(R.string.settings_packs), onClick = onPacks) { Pill(stringResource(if (settings.packsEnabled) R.string.main_packs_on else R.string.main_packs_off)) } },
                    { RowItem(stringResource(R.string.settings_target), targetName(settings), onClick = onTarget) },
                    { RowItem(stringResource(R.string.platform_setting), stringResource(if (settings.xbox) R.string.platform_xbox else R.string.platform_ps), onClick = onPlatform) {
                        if (settings.xbox) Pill(stringResource(R.string.beta)) } },
                    if (settings.xbox) ({ RowItem(stringResource(R.string.platform_xbox), settings.xboxConsole?.name ?: stringResource(R.string.profile_not_paired), onClick = onPairing) })
                    else ({ RowItem(stringResource(R.string.settings_ps5), settings.console?.name ?: stringResource(R.string.profile_not_paired), onClick = onPairing) }),
                    // Yalnız Xbox: uzaktan oynatmada Xbox sesi istemciye verip TV'yi susturabilir (PS5'te ses TV'de kalır).
                    if (settings.xbox) ({ RowItem(stringResource(R.string.settings_xbox_audio), stringResource(R.string.settings_xbox_audio_short)) {
                        Switch(xboxAudio, { xboxAudio = it; settings.xboxAudioOnDevice = it })
                    } }) else null,
                    if (!com.couchsubs.mobile.BuildConfig.IS_PLAY_BUILD) ({ UpdateCheckRow() }) else null,

                ))
                XboxSignOutRow()
                PsnSignOutRow()
                // TV uygulamasını bu telefondan kurmak ve güncellemek (bilgisayardaki gibi; Samsung, LG, Android TV).
                Tile(Modifier.fillMaxWidth()) {
                    TileLabel(stringResource(R.string.settings_tv_app))
                    RowItem(stringResource(R.string.tvinstall_entry), tvAppSummary(), onClick = onTvInstall)
                }
                // Deneme modu: konsol olmadan örnek görüntülerle (iPhone ve Mac ile aynı; çeviri sürüyorsa önce durur).
                Tile(Modifier.fillMaxWidth()) {
                    TileLabel(stringResource(R.string.demo_mode))
                    Text(stringResource(R.string.demo_mode_body), style = Tokens.Type.caption, color = Tokens.Color.secondary)
                    // Deneme modu sürerken buradan da çıkılır (iPhone ile aynı).
                    val live by com.couchsubs.mobile.service.LiveState.status.collectAsState()
                    if (live.running && live.demo) SecondaryButton(stringResource(R.string.demo_mode_exit)) { TranslationService.stop(context) }
                    else SecondaryButton(stringResource(R.string.demo_mode_try), onClick = onDemo)
                }
            }
            if (section == 1) {
                // Deneme altyazısı: TV'de (ya da telefon ekranında) yazının nasıl göründüğü; iPhone ile aynı.
                var testNote by remember { mutableStateOf<String?>(null) }
                SecondaryButton(stringResource(R.string.settings_test_subtitle)) {
                    // Çeviri sürmüyorsa bekleme sunucusu açılır, TV uygulaması bağlanınca altyazı gider (iPhone ile aynı).
                    val waiting = TranslationService.connectedTvs() == 0
                    testNote = if (!TranslationService.testSubtitle(context, context.getString(R.string.test_subtitle_text)))
                        context.getString(R.string.settings_test_needs_start)
                    // TV bağlı değilse yazı TV'ye gitmiyordu; TV'deki 6 haneli kodun nereye yazılacağı aranıyordu (kod yazılmaz,
                    // bu telefonda açılan "Bu TV eşleşsin mi?" penceresinde onaylanır).
                    else if (settings.target.showsOnTv && waiting)
                        context.getString(R.string.settings_test_tv_not_connected)
                    else null
                }
                AnimatedNote(testNote, Tokens.Color.secondary)
            }
            if (section == 0) {
                DeveloperSignature()
                SupportSettings { section = 5 }
                RowList(listOf({ RowItem(stringResource(R.string.open_source_licenses), onClick = { section = 4 }) }))
            }
        }
    }
}

/**
 * Yapay zekâ modeli: Gemini, OpenAI ve Claude (Mac ve Windows'taki Model seçimi, iPhone ile aynı). Seçenekler ortak
 * ai-models.json'dan gelir, ilki varsayılandır. Kayıt "geminiModel" / "openAIModel" / "claudeModel" adıyla tutulur;
 * Gemini'de dakikalık istek hakkı seçilen modelin sınırıdır.
 */
@Composable
private fun AiModelChoice(settings: AppSettings, provider: AiProvider) {
    val context = LocalContext.current
    val models = remember(provider) { AiModel.load(context)[provider.id].orEmpty() }
    if (models.isEmpty()) return
    var selected by remember(provider) { mutableStateOf(AiModel.selected(models, settings.aiModel(provider))!!.id) }
    TileLabel(stringResource(R.string.settings_model))
    Segmented(models.map { modelLabel(it) }, models.indexOfFirst { it.id == selected }.coerceAtLeast(0)) { index ->
        selected = models[index].id
        settings.setAiModel(provider, selected)
    }
}

/**
 * Ek talimat (#306; iPhone, Mac ve Windows ile aynı): yapay zekâ çevirmeninin talimatının sonuna eklenir, boşsa hiçbir
 * şey değişmez. Yazıldıkça kaydedilir; çeviri sürerken de sonraki istekten itibaren yeni talimat kullanılır.
 */
@Composable
private fun AiInstructionField(settings: AppSettings) {
    var text by remember { mutableStateOf(settings.aiInstruction) }
    Field(text, { value ->
        text = value.take(AiRequest.MAX_INSTRUCTION_LENGTH)
        settings.aiInstruction = text
    }, stringResource(R.string.settings_instruction), lines = 3, placeholder = stringResource(R.string.settings_instruction_example))
    Text(stringResource(R.string.settings_instruction_note), style = Tokens.Type.caption, color = Tokens.Color.secondary)
}

/** Modelin kısa açıklaması; listedeki açıklama (label) tanınmazsa olduğu gibi gösterilir. */
@Composable
private fun modelLabel(model: AiModel): String = when (model.label) {
    "Fast and cheap (recommended)" -> stringResource(R.string.settings_model_fast)
    "Better quality, a little slower" -> stringResource(R.string.settings_model_quality)
    else -> stringResource(R.string.settings_model_quality)
}


/**
 * PSN'den çıkış (iPhone signOutPSN ile aynı): çeviri durur; ikinci hesabın kimliği, PS5 eşleşmesi (PS5 o hesaba bağlıdır)
 * ve giriş şifresi bu telefondan silinir. TV ve çeviri ayarları kalır. Yanlış hesapla giren kurulumu baştan almak zorundaydı.
 */
@Composable
private fun PsnSignOutRow() {
    val context = LocalContext.current
    val settings = Services.settings
    var linked by remember { mutableStateOf(settings.accountId != null || settings.console != null) }
    var confirm by remember { mutableStateOf(false) }
    if (settings.xbox || !linked) return
    Tile(Modifier.fillMaxWidth()) {
        RowItem(stringResource(R.string.psn_sign_out), onClick = { confirm = true })
    }
    if (confirm) androidx.compose.material3.AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text(stringResource(R.string.psn_sign_out_title)) },
        text = { Text(stringResource(R.string.psn_sign_out_body)) },
        confirmButton = {
            androidx.compose.material3.TextButton({
                confirm = false
                TranslationService.stop(context)
                settings.accountId = null
                settings.console = null
                settings.loginPasscode = null
                linked = false
            }) { Text(stringResource(R.string.psn_sign_out_confirm), color = Tokens.Color.danger) }
        },
        dismissButton = { androidx.compose.material3.TextButton({ confirm = false }) { Text(stringResource(R.string.cancel)) } },
        containerColor = Tokens.Color.surface2,
    )
}

/** Hakkında (iPhone AboutScreen ile aynı): sürüm, lisans, Remote Play teşekkürü ve kaynak kodu bağlantısı. */
@Composable
private fun OpenSourceScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    var versionTaps by remember { mutableStateOf(0) }
    var channel by remember { mutableStateOf(Services.settings.updateChannel) }
    ScreenScaffold(top = { TopBar(stringResource(R.string.open_source_licenses), onBack = onBack) }) {
        BodyText(stringResource(R.string.licenses_intro))
        BodyText(stringResource(R.string.license_couchsubs))
        BodyText(stringResource(R.string.license_chiaki))
        BodyText(stringResource(R.string.licenses_own))
        BodyText(stringResource(R.string.licenses_notice, com.couchsubs.mobile.BuildConfig.BUILD_DATE))
        // 1.0.43: the owner tapped the small caption on a Xiaomi and saw nothing. The target was one caption line,
        // nothing showed that taps counted, and the toast is not reliable on every phone. Now the whole padded row
        // is the target, and the progress and the channel state are written on the page.
        Column(
            Modifier.fillMaxWidth()
                .then(
                    if (com.couchsubs.mobile.BuildConfig.IS_PLAY_BUILD) Modifier
                    else Modifier.clickable(
                        interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                        indication = null,
                    ) {
                        val result = com.couchsubs.mobile.update.BetaChannelToggle.tap(versionTaps, channel)
                        versionTaps = result.count
                        if (result.toggled) {
                            Services.settings.updateChannel = result.channel
                            channel = result.channel
                            // Sent once per version, so the release owner sees at once that this phone is on beta.
                            com.couchsubs.mobile.reporting.ProblemReporter.start(result.channel)
                            val message = if (result.channel == com.couchsubs.mobile.update.UpdateChannel.BETA) R.string.beta_channel_on else R.string.beta_channel_off
                            android.widget.Toast.makeText(context, context.getString(message), android.widget.Toast.LENGTH_SHORT).show()
                        }
                    },
                )
                .padding(vertical = 12.dp),
        ) {
            Text(
                text = stringResource(R.string.update_version, "\u2068${com.couchsubs.mobile.BuildConfig.VERSION_NAME}\u2069"),
                style = Tokens.Type.caption,
                color = Tokens.Color.secondary,
            )
            if (!com.couchsubs.mobile.BuildConfig.IS_PLAY_BUILD) {
                val note = when {
                    versionTaps >= 3 -> R.string.beta_channel_keep_tapping
                    channel == com.couchsubs.mobile.update.UpdateChannel.BETA -> R.string.beta_channel_active
                    else -> null
                }
                if (note != null) Text(stringResource(note), style = Tokens.Type.caption, color = Tokens.Color.accentText)
            }
        }
        SecondaryButton(stringResource(R.string.about_source)) { open(context, context.getString(R.string.url_source)) }
    }
}

@Composable
private fun AppLanguageRow(settings: AppSettings) {
    val context = LocalContext.current
    Tile(Modifier.fillMaxWidth()) {
        TileLabel(stringResource(R.string.app_language))
        Segmented(listOf(stringResource(R.string.language_arabic), stringResource(R.string.language_english)),
            if (settings.uiLanguage == "en") 1 else 0) { index ->
            val language = if (index == 1) "en" else "ar"
            if (settings.uiLanguage != language) {
                settings.uiLanguage = language
                var host: android.content.Context? = context
                while (host is android.content.ContextWrapper && host !is android.app.Activity) host = host.baseContext
                (host as? android.app.Activity)?.recreate()
            }
        }
    }
}

/** Xbox seçiliyken ve giriş yapılmışken Microsoft hesabından çıkış (jeton Keystore'dan silinir). */
@Composable
private fun XboxSignOutRow() {
    val settings = Services.settings
    var signedIn by remember { mutableStateOf(Services.xboxAuth.signedIn) }
    if (!settings.xbox || !signedIn) return
    Tile(Modifier.fillMaxWidth()) {
        RowItem(stringResource(R.string.xbox_sign_out), onClick = {
            Services.xboxAuth.signOut()
            signedIn = false
        })
    }
}

/**
 * Yazı rengi seçeneği: 32 dp renk dairesi, 48 dp dokunma alanı. Seçiliyken daireden 4 dp boşlukla ayrılan 2 dp sarı halka;
 * boşluk sayesinde sarı dairenin çevresinde de görünür. Ekran okuyucu rengin adını seçenek düğmesi olarak okur.
 */
@Composable
private fun ColorSwatch(option: SubtitleTextColor, selected: Boolean, onSelect: () -> Unit) {
    val yellow = option == SubtitleTextColor.YELLOW
    val name = stringResource(if (yellow) R.string.settings_color_yellow else R.string.settings_color_white)
    Box(
        Modifier.size(Tokens.Control.touch).clip(CircleShape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .semantics { contentDescription = name },
        contentAlignment = Alignment.Center,
    ) {
        if (selected) Box(Modifier.size(44.dp).border(2.dp, Tokens.Color.accent, CircleShape))
        Box(Modifier.size(32.dp).background(if (yellow) Tokens.Color.accent else Tokens.Color.text, CircleShape)
            .border(1.dp, Tokens.Color.borderStrong, CircleShape))
    }
}

/**
 * DeepL anahtarının bu ayki kullanımı: "Bu ay: 500.000 karakterin 12.345 kadarı kullanıldı." (Mac, Windows ve iPhone ile
 * aynı metin). Ayarlar açılınca ve anahtar kaydedilince sorulur; sorgu karakter kotasından yemez.
 */
@Composable
private fun DeepLUsageNote(settings: AppSettings) {
    var usage by remember { mutableStateOf<KeyCheck.DeepLUsage?>(null) }
    LaunchedEffect(Unit) {
        val key = settings.apiKey(EngineChoice.DEEPL)
        usage = if (key.isNullOrBlank()) null else withContext(Dispatchers.IO) { KeyCheck.deepLUsage(key) }
    }
    usage?.let { Text(deepLUsageText(it), style = Tokens.Type.caption, color = Tokens.Color.secondary) }
}

@Composable
private fun deepLUsageText(usage: KeyCheck.DeepLUsage): String = when (usage.state) {
    OnlineKeyState.VALID -> stringResource(R.string.deepl_usage, "%,d".format(usage.used), "%,d".format(usage.limit))
    OnlineKeyState.QUOTA_EXCEEDED -> stringResource(R.string.deepl_quota_used_up)
    OnlineKeyState.INVALID -> stringResource(R.string.deepl_key_not_accepted)
    else -> stringResource(R.string.deepl_unreachable)
}

/** Altyazı hedefinin adı: TV'nin adı, "Bu telefon" ya da ikisi birden (iPhone ile aynı). */
/** Bekleme süresi kaydırıcısı: 0–1 sn, 0,1 sn adım; değer milisaniye olarak verilir. */
@Composable
private fun WaitSlider(title: String, note: String, ms: Int, onChange: (Int) -> Unit) {
    val max = com.couchsubs.mobile.core.SubtitlePipeline.WAIT_SLIDER_MAX_MS
    val seconds = ms.coerceIn(0, max) / 1000f
    Column {
        SliderHeader(title, "${String.format(java.util.Locale.getDefault(), "%.1f", seconds)} ${stringResource(R.string.unit_seconds)}")
        Slider(seconds, { onChange(Math.round(it * 10) * 100) }, valueRange = 0f..max / 1000f, steps = max / 100 - 1,
            colors = couchSliderColors())
        Text(note, style = Tokens.Type.caption, color = Tokens.Color.secondary)
    }
}

@Composable
fun targetName(settings: AppSettings): String {
    val tv = settings.tvName
    return when (SubtitlePlace.of(settings.target)) {
        SubtitlePlace.PHONE_ONLY -> stringResource(R.string.subtitle_place_phone_only)
        SubtitlePlace.TV_AND_PHONE -> if (tv != null) stringResource(R.string.main_target_both, tv)
        else stringResource(R.string.subtitle_place_tv_and_phone)
    }
}

/**
 * «مكان الترجمة» setting with two explicit options (phone only vs. TV + phone), shared by the home screen and Settings.
 * Selecting TV + phone when no TV is configured immediately routes into the existing TV setup flow.
 */
@Composable
fun SubtitlePlaceTile(
    settings: AppSettings = Services.settings,
    connectedTvs: Int = 0,
    onSetupTv: () -> Unit,
) {
    var place by remember { mutableStateOf(settings.subtitlePlace) }
    DisposableEffect(settings) {
        place = settings.subtitlePlace
        val listener = settings.onTargetChanged { place = settings.subtitlePlace }
        onDispose { settings.removeListener(listener) }
    }
    val hasTv = SubtitlePlace.hasTvConfigured(settings.installedTv, settings.tvName, connectedTvs)
    val options = listOf(
        Triple(SubtitlePlace.PHONE_ONLY, R.string.subtitle_place_phone_only, R.string.subtitle_place_phone_only_note),
        Triple(SubtitlePlace.TV_AND_PHONE, R.string.subtitle_place_tv_and_phone, R.string.subtitle_place_tv_and_phone_note),
    )
    Tile(Modifier.fillMaxWidth()) {
        TileLabel(stringResource(R.string.subtitle_place_title))
        Column(Modifier.fillMaxWidth().selectableGroup()) {
            options.forEach { (option, titleRes, noteRes) ->
                val isSelected = place == option
                val shape = RoundedCornerShape(Tokens.Radius.inner)
                Row(
                    Modifier.fillMaxWidth()
                        .padding(vertical = 4.dp)
                        .clip(shape)
                        .background(if (isSelected) Tokens.Color.raised else Tokens.Color.surface2)
                        .border(1.dp, if (isSelected) Tokens.Color.accent else Tokens.Color.border, shape)
                        .selectable(selected = isSelected, role = Role.RadioButton) {
                            place = option
                            settings.subtitlePlace = option
                            if (SubtitlePlace.needsTvSetup(option, hasTv)) onSetupTv()
                        }
                        .padding(Tokens.Space.tile),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(titleRes), style = Tokens.Type.body, color = Tokens.Color.text)
                        Text(stringResource(noteRes), style = Tokens.Type.caption, color = Tokens.Color.secondary)
                    }
                    if (isSelected) {
                        Spacer(Modifier.size(Tokens.Space.gap))
                        SelectedCheck()
                    }
                }
            }
        }
        if (place == SubtitlePlace.TV_AND_PHONE) {
            if (!hasTv) {
                NoteTile(stringResource(R.string.subtitle_place_tv_setup_needed), Tokens.Color.accentText)
                SecondaryButton(stringResource(R.string.subtitle_place_tv_setup_button), onClick = onSetupTv)
            } else {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Tokens.Space.inline)) {
                    val tvLabel = settings.tvName ?: stringResource(R.string.main_target_tv)
                    Text(stringResource(R.string.subtitle_place_tv_configured, tvLabel),
                        style = Tokens.Type.caption, color = Tokens.Color.secondary, modifier = Modifier.weight(1f))
                    GhostButton(stringResource(R.string.subtitle_place_tv_change), onClick = onSetupTv)
                }
            }
        }
    }
}

@Composable
private fun TranslationLanguageTile(style: com.couchsubs.mobile.translation.TranslationStyle = Services.settings.translationStyle) {
    Tile(Modifier.fillMaxWidth()) {
        RowItem(
            stringResource(R.string.translation_language),
            stringResource(if (style == com.couchsubs.mobile.translation.TranslationStyle.CLEAN) R.string.targamgi_arabic_clean else R.string.targamgi_arabic),
        )
    }
}

@Composable
private fun TranslationStyleTile(
    selected: com.couchsubs.mobile.translation.TranslationStyle,
    onSelect: (com.couchsubs.mobile.translation.TranslationStyle) -> Unit,
) {
    val options = listOf(
        Triple(com.couchsubs.mobile.translation.TranslationStyle.STREET, R.string.style_street, R.string.style_street_note),
        Triple(com.couchsubs.mobile.translation.TranslationStyle.CLEAN, R.string.style_clean, R.string.style_clean_note),
    )
    Tile(Modifier.fillMaxWidth()) {
        TileLabel(stringResource(R.string.settings_translation_style))
        Column(Modifier.fillMaxWidth().selectableGroup()) {
            options.forEach { (style, titleRes, noteRes) ->
                val isSelected = selected == style
                val shape = RoundedCornerShape(Tokens.Radius.inner)
                Row(
                    Modifier.fillMaxWidth()
                        .padding(vertical = 4.dp)
                        .clip(shape)
                        .background(if (isSelected) Tokens.Color.raised else Tokens.Color.surface2)
                        .border(1.dp, if (isSelected) Tokens.Color.accent else Tokens.Color.border, shape)
                        .selectable(selected = isSelected, role = Role.RadioButton) { onSelect(style) }
                        .padding(Tokens.Space.tile),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(titleRes), style = Tokens.Type.body, color = Tokens.Color.text)
                        Text(stringResource(noteRes), style = Tokens.Type.caption, color = Tokens.Color.secondary)
                    }
                    if (isSelected) {
                        Spacer(Modifier.size(Tokens.Space.gap))
                        SelectedCheck()
                    }
                }
            }
        }
    }
}

@Composable
private fun TranslationContentTile() {
    val settings = Services.settings
    val liveStatus by com.couchsubs.mobile.service.LiveState.status.collectAsState()
    val showGta6Settings = com.couchsubs.mobile.core.GameSpecificSettings.showGta6Settings(
        liveGame = liveStatus.game,
        rememberedGame = settings.currentConsoleKey()?.let { settings.lastGame(it) },
    )
    var playerCharacter by remember { mutableStateOf(settings.playerCharacter) }
    val players = listOf("auto", "jason", "lucia")
    var autoScreenText by remember { mutableStateOf(settings.autoScreenText) }
    var kindPhone by remember { mutableStateOf(settings.screenTextPhone) }
    var kindMission by remember { mutableStateOf(settings.screenTextMission) }
    var kindHelp by remember { mutableStateOf(settings.screenTextHelp) }
    var kindMenus by remember { mutableStateOf(settings.screenTextMenus) }
    var kindOther by remember { mutableStateOf(settings.screenTextOther) }

    Tile(Modifier.fillMaxWidth()) {
        if (showGta6Settings) {
            RowItem(stringResource(R.string.settings_player_character))
            Segmented(listOf(stringResource(R.string.player_character_auto), stringResource(R.string.player_character_jason),
                stringResource(R.string.player_character_lucia)), players.indexOf(playerCharacter).coerceAtLeast(0)) {
                playerCharacter = players[it]
                settings.playerCharacter = playerCharacter
            }
        }
        RowItem(stringResource(R.string.settings_auto_screen_text), stringResource(R.string.settings_auto_screen_text_short)) {
            Switch(autoScreenText, { autoScreenText = it; settings.autoScreenText = it })
        }
        // Türler yalnız ayar açıkken görünür; dört platformda aynı ad ve sıra (bkz. ScreenTextKind).
        if (autoScreenText) Column(Modifier.padding(start = 16.dp)) {
            Text(stringResource(R.string.settings_screen_text_kinds), style = Tokens.Type.caption, color = Tokens.Color.secondary)
            RowItem(stringResource(R.string.settings_screen_text_phone)) {
                Switch(kindPhone, { kindPhone = it; settings.screenTextPhone = it })
            }
            RowItem(stringResource(R.string.settings_screen_text_mission)) {
                Switch(kindMission, { kindMission = it; settings.screenTextMission = it })
            }
            RowItem(stringResource(R.string.settings_screen_text_help)) {
                Switch(kindHelp, { kindHelp = it; settings.screenTextHelp = it })
            }
            RowItem(stringResource(R.string.settings_screen_text_menus)) {
                Switch(kindMenus, { kindMenus = it; settings.screenTextMenus = it })
            }
            RowItem(stringResource(R.string.settings_screen_text_other)) {
                Switch(kindOther, { kindOther = it; settings.screenTextOther = it })
            }
            Text(stringResource(R.string.settings_screen_text_manual), style = Tokens.Type.caption, color = Tokens.Color.secondary)
        }

    }
}

@Composable
private fun SubtitleSpeakerTile() {
    val settings = Services.settings
    var names by remember { mutableStateOf(settings.showSpeakerNames) }
    var colors by remember { mutableStateOf(settings.speakerColors) }
    Tile(Modifier.fillMaxWidth()) {
        RowItem(stringResource(R.string.settings_speaker_names)) {
            Switch(names, { names = it; settings.showSpeakerNames = it })
        }
        RowItem(stringResource(R.string.settings_speaker_colors)) {
            Switch(colors, { colors = it; settings.speakerColors = it; TranslationService.setSpeakerColors(it) })
        }
    }
}
