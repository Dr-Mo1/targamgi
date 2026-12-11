// SPDX-License-Identifier: AGPL-3.0-only
// CouchSubs'ın LG webOS uygulamasını bu telefondan geliştirici modu (SSH) ile kurmak ve güncellemek (TvInstallScreen'de marka seçimi).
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
import androidx.compose.ui.text.input.KeyboardCapitalization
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
import com.couchsubs.mobile.tv.lg.JschShell
import com.couchsubs.mobile.tv.lg.LgInstallError
import com.couchsubs.mobile.tv.lg.LgInstallException
import com.couchsubs.mobile.tv.lg.LgInstaller
import com.couchsubs.mobile.tv.lg.LgKeys
import com.couchsubs.mobile.tv.lg.LgUnreachableReason
import com.couchsubs.mobile.tv.samsung.InstallLog
import com.couchsubs.mobile.tv.samsung.InstallStep
import com.couchsubs.mobile.core.ManualAddress
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.couchsubs.mobile.tv.lg.LgNext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private const val TAG = "CouchSubsTvInstall"

/** Ağda görülen LG TV ve geliştirici modunun (9922) açık olup olmadığı. */
private data class LgCandidate(val host: String, val name: String, val devMode: Boolean)

private sealed interface LgState {
    data object Idle : LgState
    data class Working(val step: InstallStep) : LgState
    data class Done(val version: String, val installed: Boolean) : LgState
    data class Failed(val error: LgInstallError?, val detail: String?, val reason: LgUnreachableReason? = null) : LgState
}

@Composable
internal fun LgInstallScreen(onBack: () -> Unit, onDone: () -> Unit, brandPicker: @Composable () -> Unit, preset: InstalledTv? = null) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val keys = remember { LgKeys(File(context.noBackupFilesDir, "lg")) }
    val phoneIp = remember { phoneAddress(context) }
    var candidates by remember { mutableStateOf<List<LgCandidate>?>(null) }
    var host by remember { mutableStateOf(preset?.host ?: Services.settings.installedTv?.takeIf { it.brand == TvBrand.LG }?.host ?: "") }
    var manual by remember { mutableStateOf(false) }
    var addressError by remember { mutableStateOf(false) }
    var passphrase by remember { mutableStateOf("") }
    var state by remember { mutableStateOf<LgState>(LgState.Idle) }
    val working = state is LgState.Working
    val logFile = remember { File(context.filesDir, "tvinstall.log") }
    val hasKey = host.isNotBlank() && keys.load(host.trim()) != null

    LaunchedEffect(Unit) {
        val found = withContext(Dispatchers.IO) {
            val lg = runCatching { TvDiscovery.search() }.getOrDefault(emptyList()).filter { it.brand == TvBrand.LG }
            lg.map { async { LgCandidate(it.host, it.name, LgInstaller.isDevModeOn(it.host)) } }.awaitAll()
        }
        candidates = found
        if (host.isEmpty()) (found.firstOrNull { it.devMode } ?: found.firstOrNull())?.let { host = it.host }
        if (found.isEmpty()) manual = true
    }

    // Live checklist (like Samsung's): the chosen TV's ports are read every 3 s while the screen is on show and no install
    // runs, so the screen shows only the ONE step the user must do now.
    var next by remember { mutableStateOf<LgNext?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(host, working, hasKey) {
        if (working) return@LaunchedEffect
        next = null
        val address = ManualAddress.normalize(host) ?: return@LaunchedEffect
        delay(400) // typing an address restarts this effect; only the finished address is asked
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                next = withContext(Dispatchers.IO) { LgNext.probe(address, hasKey) }
                delay(3000)
            }
        }
    }

    fun install() {
        // Elle yazılan adres temizlenir ("192.168.1.5:3000", "http://…", virgüllü yazım); adres değilse söylenir (#50).
        val target = ManualAddress.normalize(host) ?: run {
            addressError = true
            return
        }
        addressError = false
        val typed = passphrase.trim()
        state = LgState.Working(InstallStep.CONNECTING)
        val main = Handler(Looper.getMainLooper())
        scope.launch {
            state = try {
                val result = withContext(Dispatchers.IO) {
                    val (ipk, name, version) = TvPackages.lg(context) ?: throw LgInstallException(LgInstallError.PACKAGE_MISSING)
                    val log = InstallLog(logFile)
                    val progress: (InstallStep) -> Unit = { step -> main.post { if (state is LgState.Working) state = LgState.Working(step) } }
                    fun fresh(): ByteArray {
                        if (typed.isEmpty()) throw LgInstallException(LgInstallError.KEY_REFUSED, context.getString(R.string.tvinstall_lg_err_passphrase))
                        progress(InstallStep.KEY)
                        val key = LgInstaller.decodeKey(LgInstaller.downloadKey(target), typed) { k, p -> JschShell.decryptOtherFormat(k, p) }
                        keys.save(target, key)
                        log.write("تم استلام المفتاح من خادم المفاتيح.")
                        return key
                    }
                    fun attempt(key: ByteArray): LgInstaller.Result {
                        val installer = LgInstaller(JschShell(target, key), progress, log)
                        val result = installer.ensureInstalled(ipk, name, version)
                        // Masaüstündeki gibi: geliştirici modunun süresi günde bir uzatılır, kullanıcı TV'den uzatmaz.
                        TvAppUpdate.renewLgSessionIfDue(target, installer)
                        return result
                    }
                    val saved = keys.load(target)
                    if (saved == null) attempt(fresh())
                    else try {
                        attempt(saved)
                    } catch (error: LgInstallException) {
                        // Geliştirici modu yeniden açılınca TV yeni anahtar üretir; eskisi bırakılır, parola yazıldıysa yenisi alınır.
                        if (error.error != LgInstallError.KEY_REFUSED) throw error
                        keys.remove(target)
                        log.write("رفض التلفزيون المفتاح المحفوظ؛ تم حذفه.")
                        attempt(fresh())
                    }
                }
                TvAppUpdate.installed(InstalledTv(TvBrand.LG, target, version = result.version))
                ActivityLog.tvInstallResult("lg", true, "ok")
                LgState.Done(result.version, result.installed)
            } catch (error: LgInstallException) {
                // 9922 yanıt vermediyse neden: TV bu adreste mi, geliştirici modu mu kapalı (diğer portlara bakılır).
                val reason = if (error.error != LgInstallError.UNREACHABLE) null else withContext(Dispatchers.IO) {
                    runCatching { LgUnreachableReason.probe(target) }.getOrNull()
                        ?.also { InstallLog(logFile).write("لم يستجب المنفذ 9922؛ حالة التلفزيون: $it") }
                }
                ActivityLog.tvInstallResult("lg", false, SetupTelemetry.lgReason(error.error, reason))
                LgState.Failed(error.error, error.detail, reason)
            } catch (error: Exception) {
                Log.w(TAG, "LG kurulumu başarısız", error)
                ActivityLog.tvInstallResult("lg", false, SetupTelemetry.lgReason(null))
                LgState.Failed(null, error.message ?: error.javaClass.simpleName)
            }
        }
    }

    // "TV uygulamasını güncelle"den gelindiyse ve anahtar kayıtlıysa kurulum hemen başlar; değilse parola beklenir.
    LaunchedEffect(preset) { if (preset != null && state is LgState.Idle && hasKey) install() }

    ScreenScaffold(top = { TopBar(onBack = onBack) }, bottom = {
        if (!manual && !working) GhostButton(stringResource(R.string.tvinstall_not_found)) { manual = true }
        // Kurulum bitince ana düğme ana ekrana götürür; kurulumda geri düğmesi 3. adıma dönüyor, kullanıcı orada kalıyordu (#113).
        if (state is LgState.Done) PrimaryButton(stringResource(R.string.tvinstall_go_home), onClick = onDone)
        else PrimaryButton(stringResource(if (state is LgState.Failed) R.string.tvinstall_retry else R.string.tvinstall_button),
            enabled = !working && host.isNotBlank() && !TvAddress.isPhoneAddress(host, phoneIp) && (passphrase.isNotBlank() || hasKey)) { install() }
    }) {
        Heading(stringResource(R.string.tvinstall_title), stringResource(R.string.tvinstall_lg_body))
        if (!working) brandPicker()
        NoteTile(stringResource(R.string.tvinstall_lg_supported), Tokens.Color.secondary)

        TileLabel(stringResource(R.string.tvinstall_lg_tvs))
        when (val list = candidates) {
            null -> Tile(Modifier.fillMaxWidth()) { Text(stringResource(R.string.tvinstall_searching), style = Tokens.Type.body, color = Tokens.Color.secondary) }
            else -> {
                if (list.isEmpty()) Tile(Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.tvinstall_lg_none), style = Tokens.Type.body, color = Tokens.Color.secondary)
                }
                list.forEach { tv ->
                    Tile(Modifier.fillMaxWidth(), style = if (host == tv.host) TileStyle.ACTIVE else TileStyle.NORMAL,
                        onClick = { if (!working) host = tv.host }) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Tokens.Space.gap)) {
                            TileIcon(CouchIcons.Tv)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Tokens.Space.hair)) {
                                Text(tv.name, style = Tokens.Type.headline, color = Tokens.Color.text)
                                Text(tv.host, style = Tokens.Type.caption, color = Tokens.Color.secondary)
                                StatusLabel(stringResource(if (tv.devMode) R.string.tvinstall_dev_on else R.string.tvinstall_dev_off), ok = tv.devMode)
                            }
                            if (host == tv.host) SelectedCheck()
                        }
                    }
                }
            }
        }
        if (addressError) NoteTile(stringResource(R.string.address_invalid))
        if (manual) TvAddressField(host, { host = it.trim(); addressError = false }, phoneIp)
        // Ticks first, then only the step for the first missing tick (the old screen listed all 4 steps at once).
        if (!working && state !is LgState.Done) {
            val now = next // null while the first check runs: no instruction yet, so nobody is told to turn on a TV that is on
            Tile(Modifier.fillMaxWidth()) {
                ChecklistRow(now?.tvFound == true, stringResource(R.string.tvinstall_live_found))
                ChecklistRow(now?.devModeOn == true, stringResource(R.string.tvinstall_lg_live_dev))
                ChecklistRow(now?.keyReady == true, stringResource(R.string.tvinstall_lg_live_key))
            }
            Tile(Modifier.fillMaxWidth(), style = TileStyle.ACTIVE) {
                TileLabel(stringResource(R.string.tvinstall_lg_now_title))
                val steps = when (now) {
                    null -> listOf(if (host.isBlank()) R.string.tvinstall_lg_now_tv else R.string.tvinstall_searching)
                    LgNext.TV_ON -> listOf(R.string.tvinstall_lg_now_tv)
                    LgNext.DEV_MODE -> listOf(R.string.tvinstall_lg_step1, R.string.tvinstall_lg_step2)
                    LgNext.RESTART -> listOf(R.string.tvinstall_lg_err_restart_needed)
                    LgNext.KEY_SERVER -> listOf(R.string.tvinstall_lg_step3)
                    LgNext.PASSPHRASE -> listOf(R.string.tvinstall_lg_step4)
                    LgNext.INSTALL -> listOf(R.string.tvinstall_lg_now_install)
                }
                steps.forEach { Text(stringResource(it), style = Tokens.Type.body, color = Tokens.Color.text) }
            }
        }
        if (!hasKey || next == LgNext.PASSPHRASE || state is LgState.Failed) Field(passphrase, { passphrase = it.trim().uppercase() },
            stringResource(if (hasKey) R.string.tvinstall_lg_passphrase_saved else R.string.tvinstall_lg_passphrase),
            keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, keyboardType = KeyboardType.Ascii))
        Text(stringResource(R.string.tvinstall_lg_session_note), style = Tokens.Type.caption, color = Tokens.Color.secondary)

        when (val current = state) {
            LgState.Idle -> Unit
            is LgState.Working -> Tile(Modifier.fillMaxWidth()) { StatusLabel(stepText(current.step), live = true) }
            is LgState.Done -> Tile(Modifier.fillMaxWidth(), style = TileStyle.ACTIVE) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Tokens.Space.gap)) {
                    TileIcon(Icons.Filled.Check, Tokens.Color.success)
                    Text(stringResource(if (current.installed) R.string.tvinstall_done else R.string.tvinstall_up_to_date, current.version),
                        style = Tokens.Type.headline, color = Tokens.Color.text)
                }
                // Telefondan kuranların çoğunun bilgisayarı yoktur; TV'nin bekleme ekranı hata sanılıyordu (#113).
                Text(stringResource(R.string.tvinstall_next), style = Tokens.Type.caption, color = Tokens.Color.secondary)
            }
            is LgState.Failed -> {
                androidx.compose.runtime.LaunchedEffect(current) {
                    com.couchsubs.mobile.reporting.ProblemReporter.error("tv.install.lg", "${current.error}: ${current.detail.orEmpty()}")
                }
                NoteTile(lgFailureText(current))
                GhostButton(stringResource(R.string.tvinstall_share_log)) { shareLog(context, logFile) }
            }
        }
        NeedHelpButton(stringResource(R.string.help_step_tv, brandName(TvBrand.LG)), (state as? LgState.Failed)?.let { lgFailureText(it) })
    }
}

/** Ne yapılacağı (masaüstündeki TvAppMessages ile aynı anlam) ve TV'nin verdiği ayrıntı. */
@Composable
private fun lgFailureText(failure: LgState.Failed): String {
    val context = LocalContext.current
    val advice = when (failure.error) {
        LgInstallError.UNREACHABLE -> context.getString(when (failure.reason) {
            LgUnreachableReason.RESTART_NEEDED -> R.string.tvinstall_lg_err_restart_needed
            LgUnreachableReason.DEV_MODE_OFF -> R.string.tvinstall_lg_err_dev_mode_off
            LgUnreachableReason.TV_NOT_FOUND -> R.string.tvinstall_lg_err_tv_not_found
            null -> R.string.tvinstall_lg_err_unreachable
        })
        LgInstallError.KEY_SERVER_OFF -> context.getString(R.string.tvinstall_lg_err_key_server)
        LgInstallError.WRONG_PASSPHRASE -> context.getString(R.string.tvinstall_lg_err_passphrase)
        LgInstallError.KEY_REFUSED -> context.getString(R.string.tvinstall_lg_err_key_refused)
        LgInstallError.NOT_ENOUGH_SPACE -> context.getString(R.string.tvinstall_err_space)
        LgInstallError.CONNECTION_LOST -> context.getString(R.string.tvinstall_err_connection)
        LgInstallError.PACKAGE_MISSING -> context.getString(R.string.tvinstall_err_package_missing)
        LgInstallError.INSTALL_FAILED, null -> context.getString(R.string.tvinstall_err_failed)
    }
    val detail = failure.detail?.takeIf { it.isNotBlank() && failure.error != LgInstallError.WRONG_PASSPHRASE } ?: return advice
    return advice + "\n\n" + context.getString(R.string.tvinstall_lg_tv_says, detail)
}
