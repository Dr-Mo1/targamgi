// SPDX-License-Identifier: AGPL-3.0-only
// TV uygulamasını bilgisayarsız, bu telefondan kurmak ve güncellemek (Samsung, LG, Android TV). Ayarlar'dan, altyazı
// hedefi ekranından ve ana ekrandaki güncelleme önerisinden açılır.
package com.couchsubs.mobile.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.http.SslError
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.couchsubs.mobile.core.Log
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.couchsubs.mobile.BuildConfig
import com.couchsubs.mobile.R
import com.couchsubs.mobile.Services
import com.couchsubs.mobile.account.ActivityLog
import com.couchsubs.mobile.account.SetupTelemetry
import com.couchsubs.mobile.remoteplay.PsnPageProblem
import com.couchsubs.mobile.tv.InstalledTv
import com.couchsubs.mobile.tv.TvAddress
import com.couchsubs.mobile.tv.TvAppStatus
import com.couchsubs.mobile.tv.TvAppUpdate
import com.couchsubs.mobile.tv.TvBrand
import com.couchsubs.mobile.tv.TvDiscovery
import com.couchsubs.mobile.tv.TvPackages
import com.couchsubs.mobile.tv.samsung.AdbKey
import com.couchsubs.mobile.tv.samsung.InstallLog
import com.couchsubs.mobile.tv.samsung.InstallStep
import com.couchsubs.mobile.tv.samsung.SamsungCertificates
import com.couchsubs.mobile.tv.samsung.SamsungInstallError
import com.couchsubs.mobile.tv.samsung.SamsungInstallException
import com.couchsubs.mobile.tv.samsung.SamsungInstaller
import com.couchsubs.mobile.tv.samsung.SamsungLogin
import com.couchsubs.mobile.tv.samsung.SamsungRefusal
import com.couchsubs.mobile.tv.samsung.SamsungTvInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress

private const val TAG = "CouchSubsTvInstall"

/** Ağda görülen Samsung TV ve 8001'den okunan durumu (yoksa null). */
private data class SamsungCandidate(val host: String, val name: String, val info: SamsungTvInfo?)

private sealed interface InstallState {
    data object Idle : InstallState
    data class Working(val step: InstallStep) : InstallState
    data class Done(val version: String, val installed: Boolean) : InstallState
    data class Failed(val error: SamsungInstallError?, val detail: String?, val refusal: SamsungRefusal = SamsungRefusal.Unknown) : InstallState
}

/**
 * Kurulum ekranı: üstteki seçimle marka değişir (Samsung, LG, Android TV); her markanın akışı ayrıdır. Marka önce
 * güncellenecek TV'den, sonra bu telefonun kurduğu TV'den, sonra son seçimden gelir; hiçbiri yoksa ağda bulunan ilk
 * TV'nin markası seçilir.
 */
@Composable
fun TvInstallScreen(onBack: () -> Unit, onDone: () -> Unit = onBack) {
    val settings = Services.settings
    // Ana ekrandaki "TV uygulamasını güncelle": bu TV seçilir ve kurulum kendiliğinden başlar.
    val preset = remember { TvAppUpdate.takePending() }
    var brand by remember { mutableStateOf(preset?.brand ?: settings.tvInstallBrand ?: settings.installedTv?.brand) }
    val brands = listOf(TvBrand.SAMSUNG, TvBrand.LG, TvBrand.ANDROID_TV)
    val picker: @Composable () -> Unit = {
        Segmented(listOf(stringResource(R.string.tvinstall_brand_samsung), stringResource(R.string.tvinstall_brand_lg),
            stringResource(R.string.tvinstall_brand_android)),
            brands.indexOf(brand).coerceAtLeast(0)) {
            brand = brands[it]
            settings.tvInstallBrand = brands[it]
        }
    }
    if (brand == null) {
        LaunchedEffect(Unit) {
            val found = withContext(Dispatchers.IO) { runCatching { TvDiscovery.search() }.getOrDefault(emptyList()) }
            brand = found.firstOrNull { it.brand != TvBrand.ANDROID_TV }?.brand ?: found.firstOrNull()?.brand ?: TvBrand.SAMSUNG
        }
        ScreenScaffold(top = { TopBar(onBack = onBack) }) {
            Heading(stringResource(R.string.tvinstall_title), stringResource(R.string.tvinstall_any_body))
            Tile(Modifier.fillMaxWidth()) { StatusLabel(stringResource(R.string.tvinstall_searching), live = true) }
        }
        return
    }
    val forBrand = preset?.takeIf { it.brand == brand }
    // LG and Android TV packages come from a build-time download; without them the flow would end in "package missing".
    val context = LocalContext.current
    if (!remember(brand) { brand?.let { TvPackages.bundled(context, it) } == true }) {
        ScreenScaffold(top = { TopBar(onBack = onBack) }) {
            Heading(stringResource(R.string.tvinstall_title), stringResource(R.string.tvinstall_any_body))
            picker()
            UnavailableInstall(listBelow = false)
        }
        return
    }
    when (brand) {
        TvBrand.ANDROID_TV -> AndroidTvInstallScreen(onBack, onDone, picker, forBrand)
        TvBrand.LG -> LgInstallScreen(onBack, onDone, picker, forBrand)
        else -> SamsungInstallScreen(onBack, onDone, picker, forBrand)
    }
}

/** Ayarlar'daki TV uygulaması satırının değeri: kurulu TV ve sürüm ya da bekleyen güncelleme. */
@Composable
internal fun tvAppSummary(): String? {
    val status by TvAppUpdate.status.collectAsState()
    (status as? TvAppStatus.Outdated)?.let { return stringResource(R.string.tvapp_update_short, it.bundled) }
    val tv = Services.settings.installedTv ?: return null
    return listOfNotNull(brandName(tv.brand), tv.version?.takeIf { it.isNotEmpty() }).joinToString(" · ")
}

/** Ana ekranda: TV'deki uygulama telefondakinden eskiyse tek dokunuşla güncelleme önerisi. */
@Composable
internal fun TvAppUpdateCard(onUpdate: (InstalledTv) -> Unit) {
    val status by TvAppUpdate.status.collectAsState()
    val outdated = status as? TvAppStatus.Outdated ?: return
    Tile(Modifier.fillMaxWidth(), style = TileStyle.ACTIVE) {
        Text(stringResource(R.string.tvapp_update_title), style = Tokens.Type.headline, color = Tokens.Color.text)
        Text(stringResource(R.string.tvapp_update_body, brandName(outdated.tv.brand), outdated.installed, outdated.bundled),
            style = Tokens.Type.body, color = Tokens.Color.secondary)
        PrimaryButton(stringResource(R.string.tvapp_update_button), Modifier.fillMaxWidth()) { onUpdate(outdated.tv) }
    }
}

@Composable
private fun SamsungInstallScreen(onBack: () -> Unit, onDone: () -> Unit, brandPicker: @Composable () -> Unit, preset: InstalledTv?) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val phoneIp = remember { phoneAddress(context) }
    var candidates by remember { mutableStateOf<List<SamsungCandidate>?>(null) }
    var host by remember { mutableStateOf(preset?.host ?: Services.settings.installedTv?.takeIf { it.brand == TvBrand.SAMSUNG }?.host ?: "") }
    var manual by remember { mutableStateOf(false) }
    var state by remember { mutableStateOf<InstallState>(InstallState.Idle) }
    var login by remember { mutableStateOf<SamsungLogin.Listener?>(null) }
    val working = state is InstallState.Working
    val logFile = remember { File(context.filesDir, "tvinstall.log") }

    LaunchedEffect(Unit) {
        val found = withContext(Dispatchers.IO) { findSamsungTvs(phoneIp) }
        candidates = found
        if (host.isEmpty()) found.firstOrNull()?.let { host = it.host }
        if (found.isEmpty()) manual = true
    }
    // Ekrandan çıkılırsa bekleyen giriş bırakılır (kurulum iş parçacığı giriş hatasıyla biter).
    DisposableEffect(Unit) { onDispose { login?.close() } }

    // Live checklist: the chosen TV is asked (8001) every 3 s while this screen is on show and no install runs. The loop stops when
    // the screen leaves, the app goes to the background, the address changes (then it starts again) or an install starts.
    var live by remember { mutableStateOf<SamsungTvInfo?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(host, working) {
        if (working) return@LaunchedEffect
        live = null
        val address = host.trim()
        if (address.isEmpty()) return@LaunchedEffect
        delay(400) // typing an address restarts this effect; only the finished address is asked
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                live = withContext(Dispatchers.IO) { SamsungTvInfo.fetch(address) }
                delay(3000)
            }
        }
    }

    fun install() {
        val target = host.trim()
        state = InstallState.Working(InstallStep.CONNECTING)
        val main = Handler(Looper.getMainLooper())
        scope.launch {
            state = try {
                val result = withContext(Dispatchers.IO) {
                    val installer = SamsungInstaller(
                        host = target,
                        profilesDirectory = File(context.noBackupFilesDir, "samsung"),
                        adbKey = { AdbKey.loadOrCreate(File(context.noBackupFilesDir, "sdb/adbkey")) },
                        certificates = SamsungCertificates(log = InstallLog(logFile)::write),
                        signIn = {
                            // Giriş sayfası açılır; Samsung jetonu bu telefondaki dinleyiciye gönderince devam edilir.
                            val listener = SamsungLogin.Listener()
                            main.post { login = listener }
                            try {
                                listener.await(10 * 60 * 1000L)
                            } finally {
                                main.post { login = null }
                            }
                        },
                        progress = { step -> main.post { if (state is InstallState.Working) state = InstallState.Working(step) } },
                        log = InstallLog(logFile),
                    )
                    installer.ensureInstalled({ context.assets.open("tv/couchsubs-samsung.wgt").use { it.readBytes() } },
                        BuildConfig.TV_SAMSUNG_VERSION)
                }
                TvAppUpdate.installed(InstalledTv(TvBrand.SAMSUNG, target, version = result.version))
                ActivityLog.tvInstallResult("samsung", true, "ok")
                InstallState.Done(result.version, result.installed)
            } catch (error: SamsungInstallException) {
                // TV'de 26101 kapalıysa 8001'den geliştirici modu yeniden sorulur: neden ayar mı, yeniden başlatma mı (#524).
                val refusal = if (error.error != SamsungInstallError.UNREACHABLE) SamsungRefusal.Unknown else withContext(Dispatchers.IO) {
                    SamsungTvInfo.fetch(target)?.let { info ->
                        info.refusal(phoneIp, target).also {
                            InstallLog(logFile).write("فحص التلفزيون (8001): وضع المطوّر=${info.developerMode?.let { on -> if (on) "مفعّل" else "متوقف" } ?: "؟"}، " +
                                "عنوان المضيف=${info.developerIp ?: "؟"}، الهاتف=${phoneIp ?: "؟"} ← $it")
                        }
                    } ?: SamsungTvInfo(null, null, null, null).refusal(phoneIp, target) // 8001 yanıtsızsa yalnız ağ denetlenir.
                }
                ActivityLog.tvInstallResult("samsung", false, SetupTelemetry.samsungReason(error.error, refusal))
                InstallState.Failed(error.error, error.detail, refusal)
            } catch (error: Exception) {
                Log.w(TAG, "TV kurulumu başarısız", error)
                ActivityLog.tvInstallResult("samsung", false, SetupTelemetry.samsungReason(null))
                InstallState.Failed(null, error.message ?: error.javaClass.simpleName)
            }
        }
    }

    // "TV uygulamasını güncelle"den gelindiyse kurulum hemen başlar (kullanıcı ana ekranda onayladı).
    LaunchedEffect(preset) { if (preset != null && state is InstallState.Idle) install() }

    login?.let { listener ->
        SamsungSignIn(onClose = { listener.close() })
        return
    }

    ScreenScaffold(top = { TopBar(onBack = onBack) }, bottom = {
        if (!manual && !working) GhostButton(stringResource(R.string.tvinstall_not_found)) { manual = true }
        if (state is InstallState.Done) PrimaryButton(stringResource(R.string.tvinstall_go_home), onClick = onDone)
        else PrimaryButton(stringResource(if (state is InstallState.Failed) R.string.tvinstall_retry else R.string.tvinstall_button),
            enabled = !working && host.isNotBlank() && !TvAddress.isPhoneAddress(host, phoneIp)) { install() }
    }) {
        Heading(stringResource(R.string.tvinstall_title), stringResource(R.string.tvinstall_body))
        if (!working) brandPicker()
        NoteTile(stringResource(R.string.tvinstall_supported), Tokens.Color.secondary)

        TileLabel(stringResource(R.string.tvinstall_tvs))
        when (val list = candidates) {
            null -> Tile(Modifier.fillMaxWidth()) { Text(stringResource(R.string.tvinstall_searching), style = Tokens.Type.body, color = Tokens.Color.secondary) }
            else -> {
                if (list.isEmpty()) Tile(Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.tvinstall_none), style = Tokens.Type.body, color = Tokens.Color.secondary)
                }
                list.forEach { tv ->
                    Tile(Modifier.fillMaxWidth(), style = if (host == tv.host) TileStyle.ACTIVE else TileStyle.NORMAL,
                        onClick = { if (!working) host = tv.host }) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Tokens.Space.gap)) {
                            TileIcon(CouchIcons.Tv)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Tokens.Space.hair)) {
                                Text(tv.name, style = Tokens.Type.headline, color = Tokens.Color.text)
                                Text(listOfNotNull(tv.info?.model, tv.host).joinToString(" · "), style = Tokens.Type.caption, color = Tokens.Color.secondary)
                                developerState(tv.info, phoneIp)?.let { (text, ok) -> StatusLabel(text, ok = ok) }
                            }
                            if (host == tv.host) SelectedCheck()
                        }
                    }
                }
            }
        }
        if (manual) TvAddressField(host, { host = it.trim() }, phoneIp)

        // Live checklist: the phone's address as 4 separate boxes matching the TV's input layout (right-to-left on Arabic TVs),
        // plus immediate warning if the TV has the phone IP typed backwards (e.g. 5.100.168.192 vs 192.168.100.5).
        val developerOk = developerState(live, phoneIp)?.second == true
        val liveReversed = live?.developerMode == true && SamsungTvInfo.isReversedIpv4(live?.developerIp, phoneIp)
        Tile(Modifier.fillMaxWidth()) {
            TileLabel(stringResource(R.string.tvinstall_live_ip_label))
            SamsungPhoneIpBoxes(phoneIp)
            ChecklistRow(live != null, stringResource(R.string.tvinstall_live_found))
            ChecklistRow(developerOk, stringResource(R.string.tvinstall_live_dev))
            if (liveReversed) {
                val octets = SamsungTvInfo.ipv4Octets(phoneIp)
                val reversedIp = live?.developerIp.orEmpty()
                if (octets != null) {
                    NoteTile(stringResource(R.string.tvinstall_err_reversed_ip, reversedIp, octets[0], octets[1], octets[2], octets[3]))
                }
            }
        }
        if (!developerOk) Tile(Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.tvinstall_steps_title), style = Tokens.Type.headline, color = Tokens.Color.text)
            Text(stringResource(R.string.tvinstall_step1), style = Tokens.Type.body, color = Tokens.Color.secondary)
            Text(stringResource(R.string.tvinstall_step2), style = Tokens.Type.body, color = Tokens.Color.secondary)
            Text(stringResource(R.string.tvinstall_step3), style = Tokens.Type.body, color = Tokens.Color.secondary)
            SamsungPhoneIpBoxes(phoneIp)
            Text(stringResource(R.string.tvinstall_step4), style = Tokens.Type.body, color = Tokens.Color.secondary)
            Text(stringResource(R.string.tvinstall_live_restart), style = Tokens.Type.caption, color = Tokens.Color.secondary)
        }
        Text(stringResource(R.string.tvinstall_signin_note), style = Tokens.Type.caption, color = Tokens.Color.secondary)

        when (val current = state) {
            InstallState.Idle -> Unit
            is InstallState.Working -> Tile(Modifier.fillMaxWidth()) {
                StatusLabel(stepText(current.step), live = true)
            }
            is InstallState.Done -> Tile(Modifier.fillMaxWidth(), style = TileStyle.ACTIVE) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Tokens.Space.gap)) {
                    TileIcon(Icons.Filled.Check, Tokens.Color.success)
                    Text(stringResource(if (current.installed) R.string.tvinstall_done else R.string.tvinstall_up_to_date, current.version),
                        style = Tokens.Type.headline, color = Tokens.Color.text)
                }
                // Telefondan kuranların çoğunun bilgisayarı yoktur; TV'nin bekleme ekranı hata sanılıyordu (#113).
                Text(stringResource(R.string.tvinstall_next), style = Tokens.Type.caption, color = Tokens.Color.secondary)
            }
            is InstallState.Failed -> {
                androidx.compose.runtime.LaunchedEffect(current) {
                    com.couchsubs.mobile.reporting.ProblemReporter.error("tv.install.samsung", "${current.error}: ${current.detail.orEmpty()}")
                }
                NoteTile(failureText(current, phoneIp))
                GhostButton(stringResource(R.string.tvinstall_share_log)) { shareLog(context, logFile) }
            }
        }
        NeedHelpButton(stringResource(R.string.help_step_tv, brandName(TvBrand.SAMSUNG)), (state as? InstallState.Failed)?.let { failureText(it, phoneIp) })
    }
}

/**
 * Displays the phone's IPv4 address as 4 separate input-like boxes matching Samsung TV's Developer Mode screen:
 * in Arabic RTL layout, box 1 (e.g. `192`) is placed on the RIGHT through box 4 (`5`) on the LEFT.
 */
@Composable
internal fun SamsungPhoneIpBoxes(phoneIp: String?) {
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val boxes = SamsungTvInfo.displayBoxes(phoneIp, isRtl = isRtl)
    val octets = SamsungTvInfo.ipv4Octets(phoneIp)
    if (boxes == null || octets == null) {
        Text(phoneIp ?: stringResource(R.string.tvinstall_phone_ip_unknown), style = Tokens.Type.title, color = Tokens.Color.accentText)
        return
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(Tokens.Space.hair)) {
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                boxes.forEachIndexed { idx, (orderNumber, value) ->
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(Tokens.Radius.inner))
                            .background(Tokens.Color.raised)
                            .border(1.dp, Tokens.Color.accent.copy(alpha = 0.45f), RoundedCornerShape(Tokens.Radius.inner))
                            .padding(vertical = 8.dp, horizontal = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(value, style = Tokens.Type.titleNumeric, color = Tokens.Color.accentText, maxLines = 1)
                        Text(orderNumber.toString(), style = Tokens.Type.captionNumeric, color = Tokens.Color.secondary, maxLines = 1)
                    }
                    if (idx < boxes.lastIndex) {
                        Text(".", style = Tokens.Type.titleNumeric, color = Tokens.Color.secondary)
                    }
                }
            }
        }
        Text(
            stringResource(R.string.tvinstall_ip_boxes_order_hint, octets[0], octets[1], octets[2], octets[3]),
            style = Tokens.Type.caption,
            color = Tokens.Color.secondary,
        )
    }
}

/** One live checklist row: ✓ once true, "…" while still waiting. */
@Composable
internal fun ChecklistRow(done: Boolean, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Tokens.Space.inline)) {
        Text(if (done) "✓" else "…", style = Tokens.Type.headline, color = if (done) Tokens.Color.success else Tokens.Color.secondary)
        Text(text, style = Tokens.Type.body, color = Tokens.Color.text)
    }
}

/**
 * TV'nin adresi yazılan alan: etiket adresin TV'de nerede yazdığını söyler, altında bu telefonun adresi durur. İki
 * kullanıcı TV'nin kutusuna telefonun/bilgisayarın adresini yazmıştı (#343); aynısı yazılınca kurulum başlamaz, uyarılır.
 */
@Composable
internal fun TvAddressField(
    value: String, onChange: (String) -> Unit, phoneIp: String?,
    label: String = stringResource(R.string.tvinstall_address),
    placeholder: String? = stringResource(R.string.tvinstall_address_example),
) {
    Field(value, onChange, label, keyboard = KeyboardOptions(keyboardType = KeyboardType.Uri), placeholder = placeholder)
    if (TvAddress.isPhoneAddress(value, phoneIp)) NoteTile(stringResource(R.string.tvinstall_address_is_phone))
    else if (phoneIp != null) Text(stringResource(R.string.tvinstall_address_not_phone, phoneIp), style = Tokens.Type.caption, color = Tokens.Color.secondary)
}

/**
 * Uygulama içinde Samsung'un giriş sayfası; "Tarayıcıda aç" aynı dinleyiciye döner. Sayfa yüklenirken gösterge ve
 * yazı, açılamazsa nedeni, "Yeniden dene" ve "Tarayıcıda aç" görünür (#553: koyu arka planlı boş WebView "siyah ekran"
 * sanılıyordu). WebView'in sayfa süreci bellek yetmediği için kapatılırsa (onRenderProcessGone) bu yakalanır; eskiden
 * yakalanmadığı için Android bütün uygulamayı kapatıyordu ("TV'ye bağlanırken uygulama kapanıyor, bellek hatası").
 * WebView ekrandan çıkınca yok edilir; her denemede yenisi kurulur.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun SamsungSignIn(onClose: () -> Unit) {
    val context = LocalContext.current
    val background = Tokens.Color.bg.toArgb()
    val problems = pageProblems()
    var attempt by remember { mutableIntStateOf(0) }
    var progress by remember { mutableIntStateOf(0) }
    var visible by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<Pair<PsnPageProblem, String?>?>(null) }
    var googleBlocked by remember { mutableStateOf(false) }
    var samsung404 by remember { mutableStateOf(false) }
    var autoOpenedBrowser by remember { mutableStateOf(false) }
    fun fail(problem: PsnPageProblem, detail: String?) {
        Log.w(TAG, "Samsung giriş sayfası açılamadı: $problem ${detail ?: ""}")
        if (failure == null) failure = problem to detail
    }
    fun retry() {
        failure = null
        googleBlocked = false
        samsung404 = false
        visible = false
        progress = 0
        attempt++
    }
    BackHandler(onBack = onClose)
    ScreenBackground {
        Column(Modifier.fillMaxSize().safeDrawingPadding()) {
            Box(Modifier.padding(Tokens.Space.screen)) {
                TopBar(stringResource(R.string.tvinstall_signin_title), onClose = onClose) {
                    GhostButton(stringResource(R.string.tvinstall_signin_browser)) { open(context, SamsungLogin.authorizeUrl) }
                }
            }
            Column(
                Modifier.fillMaxWidth().padding(horizontal = Tokens.Space.screen, vertical = Tokens.Space.hair),
                verticalArrangement = Arrangement.spacedBy(Tokens.Space.hair),
            ) {
                when {
                    samsung404 -> {
                        NoteTile(stringResource(R.string.tvinstall_signin_404_notice))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Tokens.Space.inline)) {
                            GhostButton(stringResource(R.string.tvinstall_signin_create_account)) { open(context, SamsungLogin.ACCOUNT_HOME_URL) }
                            GhostButton(stringResource(R.string.tvinstall_signin_browser)) { open(context, SamsungLogin.authorizeUrl) }
                        }
                    }
                    googleBlocked -> {
                        NoteTile(stringResource(R.string.tvinstall_signin_google_blocked))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Tokens.Space.inline)) {
                            GhostButton(stringResource(R.string.tvinstall_signin_browser)) { open(context, SamsungLogin.authorizeUrl) }
                            GhostButton(stringResource(R.string.tvinstall_signin_create_account)) { open(context, SamsungLogin.ACCOUNT_HOME_URL) }
                        }
                    }
                    else -> NoteTile(stringResource(R.string.tvinstall_signin_google_banner), Tokens.Color.secondary)
                }
            }
            if (failure == null && progress < 100) LinearProgressIndicator(
                progress = { progress / 100f }, modifier = Modifier.fillMaxWidth(),
                color = Tokens.Color.accent, trackColor = Tokens.Color.border,
            )
            Box(Modifier.fillMaxWidth().weight(1f)) {
                key(attempt) {
                    // Sayfa hiç görünmezse (WebView takıldı, ağ yanıt vermiyor) süre dolunca hata ekranı çıkar.
                    LaunchedEffect(Unit) {
                        delay(SAMSUNG_PAGE_TIMEOUT_MS)
                        if (!visible) fail(PsnPageProblem.TIMEOUT, null)
                    }
                    AndroidView(modifier = Modifier.fillMaxSize(), factory = { viewContext ->
                        try {
                            WebView(viewContext)
                        } catch (error: RuntimeException) {
                            // WebView kurulu değil ya da o an güncelleniyor.
                            Log.w(TAG, "WebView açılamadı", error)
                            fail(PsnPageProblem.CRASHED, error.javaClass.simpleName)
                            null
                        }?.apply {
                            // Not WRAP_CONTENT (AndroidView's default): the page would be laid out at zero height (PsnLoginScreen).
                            layoutParams = ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT)
                            setBackgroundColor(background)
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            // Giriş https sayfasından http://localhost'a gönderilir.
                            settings.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                            // Samsung'un hesap sayfaları WebView'in "; wv" imzasıyla sorun çıkarıyor (TizenSdb'nin Android denemesi).
                            settings.userAgentString = settings.userAgentString.replace("; wv", "")
                            CookieManager.getInstance().setAcceptCookie(true)
                            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                            webChromeClient = object : WebChromeClient() {
                                override fun onProgressChanged(view: WebView, newProgress: Int) {
                                    progress = newProgress
                                }
                            }
                            webViewClient = SamsungSignInClient(
                                onVisible = { visible = true },
                                onFailure = ::fail,
                                onGoogleSignIn = {
                                    googleBlocked = true
                                    if (!autoOpenedBrowser) {
                                        autoOpenedBrowser = true
                                        open(context, SamsungLogin.authorizeUrl)
                                    }
                                },
                                onSamsungNotFound = { samsung404 = true },
                            )
                            loadUrl(SamsungLogin.authorizeUrl)
                        } ?: android.view.View(viewContext)
                    }, onRelease = { view ->
                        // Eskiden WebView hiç yok edilmiyordu: her denemede bir sayfa süreci daha bellekte kalıyordu.
                        if (view is WebView) {
                            view.stopLoading()
                            view.destroy()
                        }
                    })
                }
                if (failure == null && !visible) Column(
                    Modifier.fillMaxSize().background(Tokens.Color.bg).padding(Tokens.Space.screen),
                    verticalArrangement = Arrangement.spacedBy(Tokens.Space.gap, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    CircularProgressIndicator(color = Tokens.Color.accent)
                    BodyText(stringResource(R.string.tvinstall_signin_loading))
                    BodyText(stringResource(R.string.tvinstall_signin_loading_hint), align = TextAlign.Center)
                }
                failure?.let { (problem, detail) ->
                    Column(
                        Modifier.fillMaxSize().background(Tokens.Color.bg).padding(Tokens.Space.screen),
                        verticalArrangement = Arrangement.spacedBy(Tokens.Space.gap, Alignment.CenterVertically),
                    ) {
                        Heading(stringResource(R.string.tvinstall_signin_failed), problems(problem) + (detail?.let { " ($it)" } ?: ""))
                        NoteTile(stringResource(R.string.tvinstall_signin_failed_hint), Tokens.Color.secondary)
                        PrimaryButton(stringResource(R.string.psn_retry)) { retry() }
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            GhostButton(stringResource(R.string.tvinstall_signin_browser)) { open(context, SamsungLogin.authorizeUrl) }
                        }
                    }
                }
            }
        }
    }
}

/** Samsung giriş sayfası bu sürede görünmezse hata ekranı. */
private const val SAMSUNG_PAGE_TIMEOUT_MS = 30_000L

/** Samsung giriş sayfasının WebView olayları: ana sayfanın hataları ve sayfa sürecinin kapanması bildirilir. */
private class SamsungSignInClient(
    private val onVisible: () -> Unit,
    private val onFailure: (PsnPageProblem, String?) -> Unit,
    private val onGoogleSignIn: () -> Unit = {},
    private val onSamsungNotFound: () -> Unit = {},
) : WebViewClient() {
    private var failed = false

    private fun fail(problem: PsnPageProblem, detail: String?) {
        if (failed) return
        failed = true
        onFailure(problem, detail)
    }

    /** Giriş bitince sayfa telefonun içindeki dinleyiciye (localhost) gönderilir; o adresin hataları giriş hatası değildir. */
    private fun isCallback(url: String) = url.startsWith("http://localhost:${SamsungLogin.CALLBACK_PORT}")

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        val url = request.url?.toString()
        if (SamsungLogin.isGoogleSignInUrl(url)) {
            Log.w(TAG, "Samsung Google sign-in intercepted in WebView; redirecting to browser/email guidance")
            onGoogleSignIn()
            return true
        }
        return false
    }

    override fun onPageCommitVisible(view: WebView, url: String) {
        if (!failed) onVisible()
    }

    override fun onPageFinished(view: WebView, url: String) {
        if (!failed) onVisible()
    }

    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
        if (!request.isForMainFrame || isCallback(request.url.toString())) return
        fail(PsnPageProblem.fromWebError(error.errorCode), "${error.errorCode} ${error.description}")
    }

    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
        if (!request.isForMainFrame || isCallback(request.url.toString())) return
        // Samsung'un sayfası 4xx/5xx ile gelirse içeriği yine görünür; 404 ise Google/e-posta yönlendirmesi gösterilir.
        Log.w(TAG, "Samsung giriş sayfası: HTTP ${response.statusCode} ${request.url.host}")
        if (SamsungLogin.isSamsungNotFoundError(request.url?.toString(), response.statusCode)) {
            onSamsungNotFound()
        }
    }

    @SuppressLint("WebViewClientOnReceivedSslError")
    override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
        handler.cancel()
        fail(PsnPageProblem.SSL, "SSL ${error.primaryError}")
    }

    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        // true dönülmezse Android bütün uygulamayı kapatır. Bu WebView artık kullanılamaz; "Yeniden dene" yenisini kurar.
        Log.w(TAG, "Samsung giriş sayfasının süreci kapandı (didCrash=${detail.didCrash()})")
        fail(PsnPageProblem.fromRenderGone(detail.didCrash()), null)
        return true
    }
}

/** 8001'deki geliştirici modu bilgisi: açık mı, Host PC IP bu telefon mu (ya da ters mi yazılmış)? */
@Composable
private fun developerState(info: SamsungTvInfo?, phoneIp: String?): Pair<String, Boolean>? {
    val mode = info?.developerMode ?: return null
    if (!mode) return stringResource(R.string.tvinstall_dev_off) to false
    val ip = info.developerIp
    if (ip != null && phoneIp != null && SamsungTvInfo.isReversedIpv4(ip, phoneIp)) {
        val octets = SamsungTvInfo.ipv4Octets(phoneIp)
        if (octets != null) {
            return stringResource(R.string.tvinstall_dev_reversed_ip, ip, octets[0], octets[1], octets[2], octets[3]) to false
        }
    }
    if (ip != null && phoneIp != null && ip != phoneIp) return stringResource(R.string.tvinstall_dev_other_ip, ip) to false
    return stringResource(R.string.tvinstall_dev_on) to true
}

@Composable
internal fun stepText(step: InstallStep) = stringResource(when (step) {
    InstallStep.PAIRING -> R.string.tvinstall_step_pairing
    InstallStep.APPROVE_ON_TV -> R.string.tvinstall_step_approve
    InstallStep.KEY -> R.string.tvinstall_step_key
    InstallStep.OPEN_PLAY -> R.string.tvinstall_step_play
    InstallStep.CONNECTING -> R.string.tvinstall_step_connecting
    InstallStep.READING -> R.string.tvinstall_step_reading
    InstallStep.SIGN_IN -> R.string.tvinstall_step_signin
    InstallStep.CERTIFICATE -> R.string.tvinstall_step_certificate
    InstallStep.SIGNING -> R.string.tvinstall_step_signing
    InstallStep.INSTALLING -> R.string.tvinstall_step_installing
    InstallStep.UNINSTALLING -> R.string.tvinstall_step_uninstalling
    InstallStep.LAUNCHING -> R.string.tvinstall_step_launching
})

/** Ne yapılacağı (masaüstündeki TvAppMessages ile aynı anlam) ve TV'nin ya da Samsung'un verdiği ayrıntı. */
@Composable
private fun failureText(failure: InstallState.Failed, phoneIp: String?): String {
    val context = LocalContext.current
    val advice = when (failure.error) {
        SamsungInstallError.UNREACHABLE -> when (val refusal = failure.refusal) {
            is SamsungRefusal.DifferentNetworks -> context.getString(R.string.tvinstall_err_other_network, refusal.tv, refusal.phone)
            SamsungRefusal.NotRestarted -> context.getString(R.string.tvinstall_err_not_restarted, phoneIp ?: "?")
            is SamsungRefusal.ReversedHostIp -> {
                val octets = SamsungTvInfo.ipv4Octets(refusal.phone)
                if (octets != null) {
                    context.getString(R.string.tvinstall_err_reversed_ip, refusal.ip, octets[0], octets[1], octets[2], octets[3])
                } else {
                    context.getString(R.string.tvinstall_err_other_ip, refusal.ip, refusal.phone)
                }
            }
            is SamsungRefusal.OtherHostIp -> context.getString(R.string.tvinstall_err_other_ip, refusal.ip, phoneIp ?: "?")
            SamsungRefusal.DeveloperModeOff -> context.getString(R.string.tvinstall_err_dev_off, phoneIp ?: "?")
            SamsungRefusal.Unknown -> context.getString(R.string.tvinstall_err_unreachable, phoneIp ?: "?")
        }
        SamsungInstallError.TOO_OLD -> context.getString(R.string.tvinstall_err_too_old)
        SamsungInstallError.LOGIN_FAILED -> context.getString(R.string.tvinstall_err_login)
        SamsungInstallError.CERTIFICATE_FAILED -> context.getString(R.string.tvinstall_err_certificate)
        SamsungInstallError.NOT_ENOUGH_SPACE -> context.getString(R.string.tvinstall_err_space)
        SamsungInstallError.CERTIFICATE_MISMATCH -> context.getString(R.string.tvinstall_err_mismatch)
        SamsungInstallError.CERTIFICATE_REJECTED -> context.getString(R.string.tvinstall_err_rejected)
        SamsungInstallError.TV_CLOCK_WRONG -> context.getString(R.string.tvinstall_err_clock)
        SamsungInstallError.PACKAGE_BLOCKED -> context.getString(R.string.tvinstall_err_blocked)
        SamsungInstallError.CONNECTION_LOST -> context.getString(R.string.tvinstall_err_connection)
        SamsungInstallError.INSTALL_FAILED, null -> context.getString(R.string.tvinstall_err_failed)
    }
    var text = advice
    failure.detail?.takeIf { it.isNotBlank() }?.let { text += "\n\n" + context.getString(R.string.tvinstall_details, it) }
    if (failure.error == SamsungInstallError.INSTALL_FAILED || failure.error == SamsungInstallError.CERTIFICATE_REJECTED)
        text += "\n\n" + context.getString(R.string.tvinstall_maintenance)
    return text
}

/** Ağdaki Samsung TV'ler: önce SSDP, yanıt yoksa ağın /24 bölümünde 8001 portu (Mac'teki SamsungTV.search gibi). */
private suspend fun findSamsungTvs(phoneIp: String?): List<SamsungCandidate> = withContext(Dispatchers.IO) {
    val ssdp = runCatching { TvDiscovery.search() }.getOrDefault(emptyList()).filter { it.brand == TvBrand.SAMSUNG }
    val found = ssdp.map { async { SamsungCandidate(it.host, it.name, SamsungTvInfo.fetch(it.host)) } }.awaitAll()
    if (found.isNotEmpty() || phoneIp == null) return@withContext found
    val prefix = phoneIp.substringBeforeLast('.')
    val gate = Semaphore(32)
    (1..254).map { "$prefix.$it" }.filter { it != phoneIp }
        .map { address -> async { gate.withPermit { SamsungTvInfo.fetch(address, timeoutMs = 700)?.let { SamsungCandidate(address, it.name ?: "Samsung TV", it) } } } }
        .awaitAll().filterNotNull()
}

/** Telefonun Wi-Fi/Ethernet IPv4 adresi ve gerçek alt ağ öneki (/24, /23, /16...); VPN ve hücresel arayüzler atlanır. */
internal fun phoneLocalNetwork(context: Context): com.couchsubs.mobile.remoteplay.LocalIpv4? {
    val fromCm = try {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        val networks = connectivity?.allNetworks.orEmpty().map { network ->
            val capabilities = connectivity.getNetworkCapabilities(network)
            val linkProps = connectivity.getLinkProperties(network)
            val linkAddresses = linkProps?.linkAddresses.orEmpty()
            NetworkAddressCandidate(
                isWifi = capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true,
                isEthernet = capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true,
                isVpn = capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true,
                addresses = linkAddresses.map { it.address },
                prefixLengths = linkAddresses.associate { it.address to it.prefixLength },
                interfaceName = linkProps?.interfaceName,
            )
        }
        phoneLocalNetwork(networks)
    } catch (_: Exception) {
        null
    }
    return fromCm ?: com.couchsubs.mobile.remoteplay.ConsoleDiscovery.localNetwork()
}

/** Telefonun Wi-Fi'daki IPv4 adresi: TV'nin geliştirici modunda Host PC IP olarak yazılır. */
internal fun phoneAddress(context: Context): String? = phoneLocalNetwork(context)?.address

/**
 * The Wi-Fi frequency in MHz (2.4 GHz is 2400-2500, 5 GHz is 4900 and up), or null when unknown. No new permission: Android 12+
 * reads it from the active network's WifiInfo, older versions from WifiManager (needs only the ACCESS_WIFI_STATE the app has).
 */
internal fun wifiFrequencyMhz(context: Context): Int? = try {
    val frequency = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
        (connectivity.getNetworkCapabilities(connectivity.activeNetwork)?.transportInfo as? WifiInfo)?.frequency
    } else {
        @Suppress("DEPRECATION")
        context.applicationContext.getSystemService(WifiManager::class.java)?.connectionInfo?.frequency
    }
    frequency?.takeIf { it > 0 }
} catch (error: Exception) {
    null
}

internal data class NetworkAddressCandidate(
    val isWifi: Boolean,
    val isEthernet: Boolean,
    val isVpn: Boolean,
    val addresses: List<InetAddress>,
    val prefixLengths: Map<InetAddress, Int> = emptyMap(),
    val interfaceName: String? = null,
)

internal fun phoneLocalNetwork(networks: Iterable<NetworkAddressCandidate>): com.couchsubs.mobile.remoteplay.LocalIpv4? {
    fun pick(transport: (NetworkAddressCandidate) -> Boolean): com.couchsubs.mobile.remoteplay.LocalIpv4? = networks.asSequence()
        .filter { transport(it) && !it.isVpn && (it.interfaceName == null || com.couchsubs.mobile.remoteplay.ConsoleDiscovery.isLanInterfaceName(it.interfaceName)) }
        .flatMap { candidate ->
            candidate.addresses.asSequence()
                .filterIsInstance<Inet4Address>()
                .filter { !it.isLoopbackAddress }
                .mapNotNull { addr ->
                    val host = addr.hostAddress ?: return@mapNotNull null
                    if (!com.couchsubs.mobile.remoteplay.ConsoleDiscovery.isPrivate(host)) return@mapNotNull null
                    val prefix = candidate.prefixLengths[addr]?.takeIf { it in 1..32 } ?: 24
                    com.couchsubs.mobile.remoteplay.LocalIpv4(host, prefix, candidate.interfaceName)
                }
        }
        .firstOrNull()

    return pick { it.isWifi } ?: pick { it.isEthernet }
}

internal fun phoneIpv4Address(networks: Iterable<NetworkAddressCandidate>): String? =
    phoneLocalNetwork(networks)?.address

internal fun shareLog(context: Context, file: File) {
    val text = runCatching { file.readText().takeLast(60_000) }.getOrDefault("")
    val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_SUBJECT, "CouchSubs tvinstall.log")
        .putExtra(Intent.EXTRA_TEXT, text)
    runCatching { context.startActivity(Intent.createChooser(intent, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}
