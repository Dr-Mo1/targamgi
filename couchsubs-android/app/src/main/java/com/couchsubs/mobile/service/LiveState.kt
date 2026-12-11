// SPDX-License-Identifier: AGPL-3.0-only
package com.couchsubs.mobile.service

import com.couchsubs.mobile.core.ShownPair
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** Okuma hattının arayüze gösterdiği durum (servis yazar, ekranlar okur). */
data class LiveStatus(
    val pairing: com.couchsubs.mobile.core.SubtitlePairing.Ticket? = null,
    val legacyTv: Boolean = false,
    val running: Boolean = false,
    /** Deneme modu: görüntü konsoldan değil uygulamadaki örnek karelerden (bkz. TranslationService.startDemo). */
    val demo: Boolean = false,
    /** Kısa durum metni: "PS5'e bağlanılıyor…", "Altyazılar okunuyor" gibi. */
    val phase: String = "",
    /** Konsol görüntüsü geliyor (oturum Streaming); arayüz [phase] metnini karşılaştırmak yerine buna bakar. */
    val streaming: Boolean = false,
    /** Bağlantının gittiği an (duvar saati, ms; bağlıyken null): "Yeniden bağlan" düğmesi (bkz. ReconnectOffer). */
    val notLiveSince: Long? = null,
    /** Oturum yeniden denemeyi bıraktı: "Yeniden bağlan" hemen görünür. */
    val gaveUp: Boolean = false,
    val connectedTvs: Int = 0,
    /** TV uygulamasını kendiliğinden açmanın son denemesi neden olmadı (ana ekranda tek satır); açıldıysa null. */
    val tvOpenProblem: com.couchsubs.mobile.tv.TvOpenProblem? = null,
    /** Son gösterilen çeviriler, yeniden eskiye. */
    val recent: List<ShownPair> = emptyList(),
    /** Telefon ekranında şu an gösterilen altyazı (yoksa boş). */
    val current: String = "",
    /** Telefon ekranında güncelin üstünde soluk duran önceki altyazı (yoksa boş). */
    val previous: String = "",
    /** Telefon ekranındaki ek alan çevirileri (görev, telefon, bildirim). */
    val regions: List<com.couchsubs.mobile.core.SubtitleEvent.Region> = emptyList(),
    /** "Ekranı çevir" sonuçları (telefon ekranında yazının kendi yerinde); yoksa boş. */
    val screen: List<com.couchsubs.mobile.core.ScreenTranslation.Item> = emptyList(),
    /** "Ekranı çevir" düğmesinin durumu: çeviri sürüyor ya da sonuçlar ekranda. */
    val screenState: LiveStatus.ScreenState = LiveStatus.ScreenState.IDLE,
    /** Son satırı veren oyun paketinin başlığı (ör. "GTA V"); paket kullanılmadıysa null. */
    val packInUse: String? = null,
    val error: String? = null,
    /** Shown whenever translation is running on the weak on-device translator instead of the online server. */
    val fallbackNotice: String? = null,
    /** Shown whenever an installed pack (e.g. GTA VI) is skipped because a different game is selected. */
    val packSkipNotice: String? = null,
    /** Pack title that can be one-tap selected to re-enable the skipped pack (e.g. "Grand Theft Auto VI"). */
    val packSkipSuggestedGame: String? = null,
    val framesReceived: Long = 0,
    /** Görüntünün bu bağlantıda ilk geldiği an (duvar saati, ms); bağlı değilken null. */
    val framesSince: Long? = null,
    /** Görüntü bir dakikadır geliyor ama tek satır gösterilmedi: "oyunun kendi altyazısını açın" (bkz. SubtitleOffTip). */
    val subtitleOffTip: Boolean = false,
    /** Okumanın başladığı an (duvar saati, ms); süre göstergesi için. */
    val startedAt: Long = 0,
    /** Seçili çeviri motorunun görünen adı ("DeepL", "Ücretsiz"). */
    val engineLabel: String = "",
    /** Bu oturumda gösterilen satır ve paketten gelenler. */
    val shownLines: Int = 0,
    val packLines: Int = 0,
    /** Oynanan oyun (PS5'in bildirdiği, paketten tanınan ya da seçilen; bkz. [PlayedGame]); bilinmiyorsa null. */
    val game: String? = null,
    /** "Hangi oyunu oynuyorsunuz?" kartı açık. */
    val askingGame: Boolean = false,
    /** Uygulanan alan profilinin oyunu (bkz. [PlayedGame.areas]); genel alanlarda null. */
    val areaProfileGame: String? = null,
    /** Paketten tanınan oyunun kayıtlı alanları önerildi: "X için kayıtlı alanlar var. Kullanılsın mı?". */
    val offeredAreaProfileGame: String? = null,
    /** Alanların kaydedilebileceği oyun (çeviri sürüyor ve oyun biliniyor). */
    val areaProfileTarget: String? = null,
    /** Hedef oyunun kayıtlı alanları var ama uygulanmadı: "X için kaydet" yerine "Kayıtlı alanları kullan". */
    val areaProfileTargetSaved: Boolean = false,
    /** Alanlar profilden geldi ya da geri döndü: açık Ayarlar ekranı alanları yeniden okur. */
    val areasVersion: Int = 0,
    /** Oyun profilleri listesi değişti (eklendi, adı değişti, silindi, seçildi). */
    val profilesVersion: Int = 0,
) {
    /**
     * Sunucunun olayı telefon ekranına: yeni satır öncekini üste iter; aynı cümlenin uzamış ya da düzelmiş okuması
     * (`replaces`) öncekinin yerine geçer, üste yığılmaz (TV ve iPhone ile aynı). Temizlenince ekran boşalır.
     */
    enum class ScreenState { IDLE, WORKING, SHOWN }

    /** Kare sayacı güncellendi ([now]: duvar saati, ms): görüntü süresi ve "altyazıyı açın" ipucu yeniden hesaplanır. */
    fun withFrames(frames: Long, now: Long): LiveStatus {
        val since = com.couchsubs.mobile.remoteplay.SubtitleOffTip.framesSince(framesSince, streaming, framesReceived, frames, now)
        return copy(framesReceived = frames, framesSince = since,
            subtitleOffTip = running && !demo &&
                com.couchsubs.mobile.remoteplay.SubtitleOffTip.visible(streaming, shownLines > 0, since?.let { now - it }))
    }

    /** Bağlantı durumu değişti: koptuysa görüntü süresi baştan sayılır, ipucu kalkar. */
    fun withStreaming(streaming: Boolean): LiveStatus =
        if (streaming) copy(streaming = true) else copy(streaming = false, framesSince = null, subtitleOffTip = false)

    /**
     * Every translation the phone screen and the home list still hold is dropped (the counters stay): used when the Arabic style
     * in force changes, so a line translated in the old style is not left on the screen of the new one.
     */
    fun withoutShownLines(): LiveStatus =
        copy(recent = emptyList(), current = "", previous = "", regions = emptyList(), screen = emptyList(),
            screenState = ScreenState.IDLE, packInUse = null)

    fun phoneEvent(event: com.couchsubs.mobile.core.SubtitleEvent): LiveStatus = when (event) {
        is com.couchsubs.mobile.core.SubtitleEvent.Subtitle ->
            copy(current = event.text, previous = if (event.replaces || current.isEmpty()) previous else current)
        com.couchsubs.mobile.core.SubtitleEvent.Cleared -> copy(current = "", previous = "")
        // Ek alanın çevirisi telefon ekranında da kendi yerinde küçük kutuda görünür (boş metin kutuyu kaldırır).
        is com.couchsubs.mobile.core.SubtitleEvent.Region ->
            copy(regions = regions.filter { it.id != event.id } + listOfNotNull(event.takeIf { it.text.isNotEmpty() }))
        com.couchsubs.mobile.core.SubtitleEvent.RegionsCleared -> copy(regions = emptyList())
        is com.couchsubs.mobile.core.SubtitleEvent.Screen -> copy(screen = event.items, screenState = ScreenState.SHOWN)
        com.couchsubs.mobile.core.SubtitleEvent.ScreenCleared -> copy(screen = emptyList(), screenState = ScreenState.IDLE)
    }
}

object LiveState {
    private const val RECENT = 20
    private val state = MutableStateFlow(LiveStatus())
    val status: StateFlow<LiveStatus> = state

    fun update(change: (LiveStatus) -> LiveStatus) = state.update(change)

    fun shown(pair: ShownPair, packTitle: String?) = state.update {
        // A longer or corrected reading of the line still on screen takes its row; it does not add one (typewriter text).
        val replacing = pair.replaces && it.recent.isNotEmpty()
        // Paketten gelen son satırın oyunu, oturum boyunca "… paketi kullanılıyor" olarak kalır.
        it.copy(recent = (listOf(pair) + if (replacing) it.recent.drop(1) else it.recent).take(RECENT),
            packInUse = packTitle ?: it.packInUse,
            shownLines = it.shownLines + if (replacing) 0 else 1,
            packLines = it.packLines + if (pair.origin == "paket" && !replacing) 1 else 0,
            subtitleOffTip = false)
    }
}
