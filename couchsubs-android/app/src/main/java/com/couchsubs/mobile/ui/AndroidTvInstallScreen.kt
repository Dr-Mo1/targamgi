// SPDX-License-Identifier: AGPL-3.0-only
// CouchSubs'ın Android TV uygulamasını bu telefondan ADB ile kurmak ve güncellemek (TvInstallScreen'de marka seçimi).
package com.couchsubs.mobile.ui

import android.os.Handler
import android.os.Looper
import com.couchsubs.mobile.core.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import com.couchsubs.mobile.R
import com.couchsubs.mobile.Services
import com.couchsubs.mobile.account.ActivityLog
import com.couchsubs.mobile.account.SetupTelemetry
import com.couchsubs.mobile.tv.InstalledTv
import com.couchsubs.mobile.tv.TvAddress
import com.couchsubs.mobile.tv.TvAppUpdate
import com.couchsubs.mobile.tv.TvBrand
import com.couchsubs.mobile.tv.TvDiscovery
import com.couchsubs.mobile.tv.TvPackages
import com.couchsubs.mobile.tv.android.AdbConnection
import com.couchsubs.mobile.tv.android.AdbMode
import com.couchsubs.mobile.tv.android.AndroidInstallError
import com.couchsubs.mobile.tv.android.AndroidInstallException
import com.couchsubs.mobile.tv.android.AndroidTvInstaller
import com.couchsubs.mobile.tv.samsung.AdbKey
import com.couchsubs.mobile.tv.samsung.InstallLog
import com.couchsubs.mobile.tv.samsung.InstallStep
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File

private const val TAG = "CouchSubsTvInstall"

/** Ağda görülen Android TV: DIAL'la bulunan ya da eski tip ADB portu 5555'i açık olan. */
private data class AndroidCandidate(val host: String, val name: String, val legacyAdbReachable: Boolean)

private sealed interface AndroidState {
    data object Idle : AndroidState
    data class Working(val step: InstallStep) : AndroidState
    data class Done(val version: String, val installed: Boolean) : AndroidState
    data class Failed(val error: AndroidInstallError?, val detail: String?, val fromPlay: Boolean = false) : AndroidState
}

@Composable
internal fun AndroidTvInstallScreen(onBack: () -> Unit, onDone: () -> Unit, brandPicker: @Composable () -> Unit, preset: InstalledTv? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val phoneIp = remember { phoneAddress(context) }
    var candidates by remember { mutableStateOf<List<AndroidCandidate>?>(null) }
    val known = preset ?: Services.settings.installedTv?.takeIf { it.brand == TvBrand.ANDROID_TV }
    var address by remember {
        mutableStateOf(known?.let { if (it.port > 0 && it.port != AdbConnection.DEFAULT_PORT) "${it.host}:${it.port}" else it.host } ?: "")
    }
    var wireless by remember { mutableStateOf(false) }
    var pairAddress by remember { mutableStateOf("") }
    var pairCode by remember { mutableStateOf("") }
    var state by remember { mutableStateOf<AndroidState>(AndroidState.Idle) }
    val working = state is AndroidState.Working
    val logFile = remember { File(context.filesDir, "tvinstall.log") }

    LaunchedEffect(Unit) {
        val found = withContext(Dispatchers.IO) { findAndroidTvs(phoneIp) }
        candidates = found
        if (address.isBlank() || TvAddress.isPhoneAddress(address, phoneIp)) {
            // 5555'i açık TV yoksa ağda bulunan ilk TV seçilir ve kablosuz hata ayıklama sekmesi açılır (GitHub #478).
            (found.firstOrNull { it.legacyAdbReachable } ?: found.firstOrNull())?.let {
                address = it.host
                wireless = AdbMode.prefersWireless(it.legacyAdbReachable)
            }
        }
    }

    // 5555'e bağlanılamadı: kablosuz hata ayıklama sekmesine geçilir, TV'nin adresi kalır (port TV'den yazılır).
    fun switchToWireless() {
        wireless = true
        address = AdbMode.hostOnly(address)
        state = AndroidState.Idle
    }

    fun install(allowReplace: Boolean = false) {
        val defaultPort = if (wireless) 0 else AdbConnection.DEFAULT_PORT
        val target = AndroidTvInstaller.parseAddress(address, defaultPort)?.takeIf { it.second > 0 }
        if (target == null) {
            ActivityLog.tvInstallResult("androidtv", false, SetupTelemetry.androidTvReason(AndroidInstallError.UNREACHABLE))
            state = AndroidState.Failed(AndroidInstallError.UNREACHABLE, context.getString(R.string.tvinstall_android_need_port))
            return
        }
        val code = pairCode.filter { it.isDigit() }
        val pairing = if (wireless && code.isNotEmpty()) {
            // Eşleme penceresindeki adres yazılmadıysa bağlantı adresiyle aynı TV varsayılır.
            val pair = AndroidTvInstaller.parseAddress(pairAddress, 0)?.takeIf { it.second > 0 }
            if (pair == null) {
                ActivityLog.tvInstallResult("androidtv", false, SetupTelemetry.androidTvReason(AndroidInstallError.PAIRING_FAILED))
                state = AndroidState.Failed(AndroidInstallError.PAIRING_FAILED, context.getString(R.string.tvinstall_android_need_pair_port))
                return
            }
            AndroidTvInstaller.Pairing(pair.second, code)
        } else null
        state = AndroidState.Working(if (pairing != null) InstallStep.PAIRING else InstallStep.CONNECTING)
        val main = Handler(Looper.getMainLooper())
        scope.launch {
            state = try {
                val result = withContext(Dispatchers.IO) {
                    val (apk, version) = TvPackages.androidTv(context)
                        ?: throw AndroidInstallException(AndroidInstallError.PACKAGE_MISSING)
                    AndroidTvInstaller(
                        host = target.first,
                        port = target.second,
                        adbKey = { AdbKey.loadOrCreate(File(context.noBackupFilesDir, "adb/adbkey")) },
                        pairing = pairing,
                        progress = { step -> main.post { if (state is AndroidState.Working) state = AndroidState.Working(step) } },
                        log = InstallLog(logFile),
                        // Play'de herkese açıksa ve TV'de Play Store varsa TV'de Play sayfası açılır.
                        playListed = { AndroidTvInstaller.isListedOnPlay() },
                    ).ensureInstalled({ apk.readBytes() }, version, allowReplace)
                }
                TvAppUpdate.installed(InstalledTv(TvBrand.ANDROID_TV, target.first, target.second, result.version))
                ActivityLog.tvInstallResult("androidtv", true, "ok")
                AndroidState.Done(result.version, result.installed)
            } catch (error: AndroidInstallException) {
                ActivityLog.tvInstallResult("androidtv", false, SetupTelemetry.androidTvReason(error.error))
                AndroidState.Failed(error.error, error.detail, error.installedFromPlay)
            } catch (error: Exception) {
                Log.w(TAG, "Android TV kurulumu başarısız", error)
                ActivityLog.tvInstallResult("androidtv", false, SetupTelemetry.androidTvReason(null))
                AndroidState.Failed(null, error.message ?: error.javaClass.simpleName)
            }
        }
    }

    // "TV uygulamasını güncelle"den gelindiyse kurulum hemen başlar (kullanıcı ana ekranda onayladı).
    LaunchedEffect(preset) { if (preset != null && state is AndroidState.Idle && address.isNotBlank()) install() }

    val parsedHost = AndroidTvInstaller.parseAddress(address)?.first
    val matchedCandidate = candidates?.firstOrNull { it.host == parsedHost }
    val tvKnown = parsedHost != null
    val debugOn = matchedCandidate?.legacyAdbReachable == true
    val portGiven = (AndroidTvInstaller.parseAddress(address, 0)?.second ?: 0) > 0
    val pairReady = pairCode.length == 6 && (AndroidTvInstaller.parseAddress(pairAddress, 0)?.second ?: 0) > 0
    val installHint = AndroidTvInstallHint.of(
        address = address,
        phoneIp = phoneIp,
        wireless = wireless,
        tvFoundOnNetwork = matchedCandidate != null,
        debugOn = debugOn,
        portGiven = portGiven,
    )

    ScreenScaffold(top = { TopBar(onBack = onBack) }, bottom = {
        if (state is AndroidState.Done) PrimaryButton(stringResource(R.string.tvinstall_go_home), onClick = onDone)
        else Column(verticalArrangement = Arrangement.spacedBy(Tokens.Space.hair)) {
            PrimaryButton(stringResource(if (state is AndroidState.Failed) R.string.tvinstall_retry else R.string.tvinstall_button),
                enabled = !working && address.isNotBlank() && !TvAddress.isPhoneAddress(address, phoneIp)) { install() }
            if (!working) {
                val hintText = when (installHint) {
                    AndroidTvInstallHint.PHONE_ADDRESS -> stringResource(R.string.tvinstall_android_disabled_phone)
                    AndroidTvInstallHint.EMPTY_ADDRESS -> stringResource(R.string.tvinstall_android_disabled_empty)
                    AndroidTvInstallHint.DEBUG_OFF_SUGGEST_WIRELESS -> stringResource(R.string.tvinstall_android_disabled_debug)
                    AndroidTvInstallHint.WIRELESS_PORT_MISSING -> stringResource(R.string.tvinstall_android_disabled_wireless_port)
                    AndroidTvInstallHint.NONE -> null
                }
                val hintColor = when (installHint) {
                    AndroidTvInstallHint.PHONE_ADDRESS -> Tokens.Color.danger
                    AndroidTvInstallHint.DEBUG_OFF_SUGGEST_WIRELESS, AndroidTvInstallHint.WIRELESS_PORT_MISSING -> Tokens.Color.warning
                    else -> Tokens.Color.secondary
                }
                hintText?.let { Text(it, style = Tokens.Type.caption, color = hintColor) }
            }
        }
    }) {
        Heading(stringResource(R.string.tvinstall_title), stringResource(R.string.tvinstall_android_body))
        if (!working) brandPicker()
        NoteTile(stringResource(R.string.tvinstall_android_supported), Tokens.Color.secondary)

        TileLabel(stringResource(R.string.tvinstall_android_tvs))
        when (val list = candidates) {
            null -> Tile(Modifier.fillMaxWidth()) { Text(stringResource(R.string.tvinstall_searching), style = Tokens.Type.body, color = Tokens.Color.secondary) }
            else -> {
                if (list.isEmpty()) Tile(Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.tvinstall_android_none), style = Tokens.Type.body, color = Tokens.Color.secondary)
                }
                list.forEach { tv ->
                    val selected = AndroidTvInstaller.parseAddress(address)?.first == tv.host
                    Tile(Modifier.fillMaxWidth(), style = if (selected) TileStyle.ACTIVE else TileStyle.NORMAL,
                        onClick = {
                            if (!working) {
                                address = tv.host
                                wireless = AdbMode.prefersWireless(tv.legacyAdbReachable)
                            }
                        }) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Tokens.Space.gap)) {
                            TileIcon(CouchIcons.Tv)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Tokens.Space.hair)) {
                                Text(tv.name, style = Tokens.Type.headline, color = Tokens.Color.text)
                                Text(tv.host, style = Tokens.Type.caption, color = Tokens.Color.secondary)
                                StatusLabel(stringResource(if (tv.legacyAdbReachable) R.string.tvinstall_android_debug_on else R.string.tvinstall_android_debug_off),
                                    ok = tv.legacyAdbReachable)
                            }
                            if (selected) SelectedCheck()
                        }
                    }
                }
            }
        }

        TileLabel(stringResource(R.string.tvinstall_android_mode))
        Segmented(listOf(stringResource(R.string.tvinstall_android_mode_network), stringResource(R.string.tvinstall_android_mode_wireless)),
            if (wireless) 1 else 0) { if (!working) wireless = it == 1 }
        TvAddressField(address, { address = it.trim() }, phoneIp,
            label = stringResource(if (wireless) R.string.tvinstall_android_address_wireless else R.string.tvinstall_android_address),
            placeholder = if (wireless) null else stringResource(R.string.tvinstall_address_example))
        if (wireless) {
            Field(pairAddress, { pairAddress = it.trim() }, stringResource(R.string.tvinstall_android_pair_address),
                keyboard = KeyboardOptions(keyboardType = KeyboardType.Uri))
            Field(pairCode, { pairCode = it.filter { c -> c.isDigit() }.take(6) }, stringResource(R.string.tvinstall_android_pair_code),
                keyboard = KeyboardOptions(keyboardType = KeyboardType.NumberPassword))
        }

        // Ticks first, then only the step for the first missing tick (like Samsung/LG; all steps at once was a wall of text).
        if (!working && state !is AndroidState.Done) {
            val next = AndroidTvNext.of(tvKnown, wireless, debugOn, portGiven, pairReady)
            Tile(Modifier.fillMaxWidth()) {
                ChecklistRow(tvKnown, stringResource(R.string.tvinstall_android_live_tv))
                if (wireless) {
                    ChecklistRow(portGiven, stringResource(R.string.tvinstall_android_live_wireless))
                    ChecklistRow(pairReady, stringResource(R.string.tvinstall_android_live_code))
                } else ChecklistRow(debugOn, stringResource(R.string.tvinstall_android_live_debug))
            }
            Tile(Modifier.fillMaxWidth(), style = TileStyle.ACTIVE) {
                TileLabel(stringResource(R.string.tvinstall_lg_now_title))
                val steps = when (next) {
                    AndroidTvNext.FIND -> listOf(if (candidates == null) R.string.tvinstall_searching else R.string.tvinstall_android_none)
                    AndroidTvNext.DEBUG -> listOf(R.string.tvinstall_android_step1, R.string.tvinstall_android_step2)
                    AndroidTvNext.WIRELESS_ADDRESS -> listOf(R.string.tvinstall_android_step1, R.string.tvinstall_android_wireless_step2)
                    AndroidTvNext.WIRELESS_PAIR -> listOf(R.string.tvinstall_android_wireless_step3)
                    AndroidTvNext.INSTALL -> listOf(R.string.tvinstall_android_step3)
                }
                // The step strings are numbered for the old all-at-once list; one at a time they read better without the number.
                steps.forEach { Text(stringResource(it).replace(Regex("^\\d+\\.\\s*"), ""), style = Tokens.Type.body, color = Tokens.Color.text) }
                if (next == AndroidTvNext.DEBUG) {
                    Text(stringResource(R.string.tvinstall_android_disabled_debug), style = Tokens.Type.caption, color = Tokens.Color.warning)
                    SecondaryButton(stringResource(R.string.tvinstall_android_try_wireless), Modifier.fillMaxWidth()) { switchToWireless() }
                }
            }
        }

        when (val current = state) {
            AndroidState.Idle -> Unit
            is AndroidState.Working -> Tile(Modifier.fillMaxWidth()) { StatusLabel(stepText(current.step), live = true) }
            is AndroidState.Done -> Tile(Modifier.fillMaxWidth(), style = TileStyle.ACTIVE) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Tokens.Space.gap)) {
                    TileIcon(Icons.Filled.Check, Tokens.Color.success)
                    Text(stringResource(if (current.installed) R.string.tvinstall_done else R.string.tvinstall_up_to_date, current.version),
                        style = Tokens.Type.headline, color = Tokens.Color.text)
                }
                // Telefondan kuranların çoğunun bilgisayarı yoktur; TV'nin bekleme ekranı hata sanılıyordu (#113).
                Text(stringResource(R.string.tvinstall_next), style = Tokens.Type.caption, color = Tokens.Color.secondary)
            }
            is AndroidState.Failed -> {
                androidx.compose.runtime.LaunchedEffect(current) {
                    com.couchsubs.mobile.reporting.ProblemReporter.error("tv.install.android", "${current.error}: ${current.detail.orEmpty()}")
                }
                if (AdbMode.offersWireless(wireless, current.error)) {
                    // Eskiden yalnız genel "TV yanıt vermedi" yazısı vardı; 5555 kapalı TV'de çözüm kablosuz hata ayıklamadır.
                    NoteTile(stringResource(R.string.tvinstall_android_err_legacy_closed))
                    SecondaryButton(stringResource(R.string.tvinstall_android_try_wireless), Modifier.fillMaxWidth()) { switchToWireless() }
                } else NoteTile(androidFailureText(current))
                // TV'deki başka imzalı kopya yalnız kullanıcı isterse kaldırılır (TV uygulamasının ayarları da silinir).
                if (current.error == AndroidInstallError.REPLACE_NEEDED)
                    DestructiveButton(stringResource(R.string.tvinstall_android_replace), Modifier.fillMaxWidth()) { install(allowReplace = true) }
                GhostButton(stringResource(R.string.tvinstall_share_log)) { shareLog(context, logFile) }
            }
        }
        NeedHelpButton(stringResource(R.string.help_step_tv, brandName(TvBrand.ANDROID_TV)), (state as? AndroidState.Failed)?.let {
            if (AdbMode.offersWireless(wireless, it.error)) stringResource(R.string.tvinstall_android_err_legacy_closed) else androidFailureText(it)
        })
    }
}

/** Ne yapılacağı (masaüstündeki TvAppMessages ile aynı anlam) ve TV'nin verdiği ayrıntı. */
@Composable
private fun androidFailureText(failure: AndroidState.Failed): String {
    val context = LocalContext.current
    val advice = when (failure.error) {
        AndroidInstallError.UNREACHABLE -> context.getString(R.string.tvinstall_android_err_unreachable)
        AndroidInstallError.NOT_APPROVED -> context.getString(R.string.tvinstall_android_err_not_approved)
        AndroidInstallError.NOT_PAIRED -> context.getString(R.string.tvinstall_android_err_not_paired)
        AndroidInstallError.PAIRING_FAILED -> context.getString(R.string.tvinstall_android_err_pairing)
        AndroidInstallError.REPLACE_NEEDED -> context.getString(
            if (failure.fromPlay) R.string.tvinstall_android_err_play_copy else R.string.tvinstall_android_err_other_copy)
        AndroidInstallError.NOT_ENOUGH_SPACE -> context.getString(R.string.tvinstall_err_space)
        AndroidInstallError.CONNECTION_LOST -> context.getString(R.string.tvinstall_err_connection)
        AndroidInstallError.PACKAGE_MISSING -> context.getString(R.string.tvinstall_err_package_missing)
        // Kaldırıp kurma denendi ama TV eski kopyayı kaldırmadı (imza yine tutmuyor): kullanıcı TV'de elle kaldırır.
        AndroidInstallError.INSTALL_FAILED -> context.getString(
            if (mustRemoveOnTv(failure)) R.string.tvinstall_android_err_remove_manually else R.string.tvinstall_err_failed)
        null -> context.getString(R.string.tvinstall_err_failed)
    }
    // Yeniden kurma önerisinde TV'nin uzun "Failure [...]" metni gösterilmez; günlükte durur.
    if (failure.error == AndroidInstallError.REPLACE_NEEDED || mustRemoveOnTv(failure)) return advice
    val detail = failure.detail?.takeIf { it.isNotBlank() } ?: return advice
    return advice + "\n\n" + context.getString(R.string.tvinstall_details, detail)
}

/**
 * Kaldırıp kurmadan sonra da TV "imza tutmuyor" dedi: `pm uninstall` TV'de işe yaramadı. 0.9.18 ve önceki TV paketleri
 * her derlemede değişen geliştirme anahtarıyla imzalıydı; bunlar yalnız kaldırılıp yeniden kurularak güncellenir.
 */
private fun mustRemoveOnTv(failure: AndroidState.Failed) =
    failure.error == AndroidInstallError.INSTALL_FAILED && AndroidTvInstaller.needsReplace(failure.detail.orEmpty())

/** Ağdaki Android TV'ler: SSDP'de DIAL ile görünenler ve ağın /24 bölümünde TCP 5555'i yanıtlayanlar. */
private suspend fun findAndroidTvs(phoneIp: String?): List<AndroidCandidate> = withContext(Dispatchers.IO) {
    val dial = runCatching { TvDiscovery.search() }.getOrDefault(emptyList()).filter { it.brand == TvBrand.ANDROID_TV }
    val gate = Semaphore(32)
    val open = if (phoneIp == null) emptySet() else {
        val prefix = phoneIp.substringBeforeLast('.')
        (1..254).map { "$prefix.$it" }.filter { it != phoneIp }
            .map { address -> async { gate.withPermit { address.takeIf { AndroidTvInstaller.isReachable(it) } } } }
            .awaitAll().filterNotNull().toSet()
    }
    val named = dial.associate { it.host to it.name }
    (named.keys + open).distinct().map { AndroidCandidate(it, named[it] ?: "Android TV", it in open) }
        .sortedByDescending { it.legacyAdbReachable }
}

/** The one step the Android TV screen asks for now, from what the screen already knows (no new probe). */
internal enum class AndroidTvNext {
    FIND, DEBUG, WIRELESS_ADDRESS, WIRELESS_PAIR, INSTALL;

    companion object {
        fun of(tvKnown: Boolean, wireless: Boolean, debugOn: Boolean, portGiven: Boolean, pairReady: Boolean): AndroidTvNext = when {
            !tvKnown -> FIND
            wireless && !portGiven -> WIRELESS_ADDRESS
            wireless && !pairReady -> WIRELESS_PAIR
            !wireless && !debugOn -> DEBUG
            else -> INSTALL
        }
    }
}

/** One-line reason shown directly beneath the Android TV Install & Open button so the user always knows what is missing. */
internal enum class AndroidTvInstallHint {
    NONE,
    PHONE_ADDRESS,
    EMPTY_ADDRESS,
    DEBUG_OFF_SUGGEST_WIRELESS,
    WIRELESS_PORT_MISSING;

    companion object {
        fun of(
            address: String,
            phoneIp: String?,
            wireless: Boolean,
            tvFoundOnNetwork: Boolean,
            debugOn: Boolean,
            portGiven: Boolean,
        ): AndroidTvInstallHint = when {
            TvAddress.isPhoneAddress(address, phoneIp) -> PHONE_ADDRESS
            address.isBlank() -> EMPTY_ADDRESS
            wireless && !portGiven -> WIRELESS_PORT_MISSING
            !wireless && tvFoundOnNetwork && !debugOn -> DEBUG_OFF_SUGGEST_WIRELESS
            else -> NONE
        }
    }
}
