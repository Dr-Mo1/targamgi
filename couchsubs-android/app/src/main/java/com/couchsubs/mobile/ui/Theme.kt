// SPDX-License-Identifier: AGPL-3.0-only
// Targamgi tasarım sistemi: knowledge/design/targamgi-mockup-v6.html.
package com.couchsubs.mobile.ui

import android.provider.Settings
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Shapes
import androidx.compose.material3.SliderColors
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import com.couchsubs.mobile.R
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

val AppFont = FontFamily(Font(R.font.almarai_regular, FontWeight.Normal), Font(R.font.almarai_bold, FontWeight.Bold))

@OptIn(ExperimentalTextApi::class)
val WordmarkFont = FontFamily(Font(R.font.baloo_bhaijaan2, FontWeight.Bold,
    variationSettings = FontVariation.Settings(FontVariation.weight(700))))

object Tokens {
    /** design/tokens.json v3, koyu görünüm. Parıltı rengi yoktur. */
    object Color {
        val bg = androidx.compose.ui.graphics.Color(0xFF0B0714)
        val surface = androidx.compose.ui.graphics.Color(0xFF161022)
        val surface2 = androidx.compose.ui.graphics.Color(0xFF161022)
        /** Seçili segment gibi yükseltilmiş parça (surface2'nin bir basamak üstü). */
        val raised = androidx.compose.ui.graphics.Color(0xFF2A2140)
        /** Karo çerçevesi (tokens.json tileBorder). */
        val border = androidx.compose.ui.graphics.Color(0xFF2A2140)
        /** Alan çerçevesi ve ayraçlar (tokens.json border). */
        val borderStrong = androidx.compose.ui.graphics.Color(0xFF2A2140)
        val text = androidx.compose.ui.graphics.Color(0xFFF3EEE6)
        val secondary = androidx.compose.ui.graphics.Color(0xFFA99FBD)
        /** Yalnız dolgu (birincil düğme, seçili şey, ilerleme); sarı yazı ve simge için [accentText]. */
        val accent = androidx.compose.ui.graphics.Color(0xFFFFB627)
        val accentHi = androidx.compose.ui.graphics.Color(0xFFFFB627)
        val accentText = androidx.compose.ui.graphics.Color(0xFFFFB627)
        val onAccent = androidx.compose.ui.graphics.Color(0xFF0B0714)
        /** Sarının koyu zemindeki yumuşak tonu; yalnız M3'ün kendi parçalarındaki (primaryContainer) mor yerine. */
        val accentSoft = androidx.compose.ui.graphics.Color(0xFF2A2140)
        /** Yalnız oyun paketleri: düz mor simge ve yazı; [proSoft] paket etiketinin zemini. */
        val pro = androidx.compose.ui.graphics.Color(0xFFFFB627)
        val proSoft = androidx.compose.ui.graphics.Color(0xFF161022)
        val success = androidx.compose.ui.graphics.Color(0xFF57D68D)
        val warning = androidx.compose.ui.graphics.Color(0xFFFFB627)
        val danger = androidx.compose.ui.graphics.Color(0xFFF28B82)
        val dangerSoft = androidx.compose.ui.graphics.Color(0xFF2F2325)
    }

    /** Telefon ölçüleri (TASARIM-MOBIL.md): kenar 20, karolar arası 12, karo içi 16. */
    object Space {
        val screen = 20.dp
        val gap = 12.dp
        val tile = 16.dp
        val inline = 8.dp
        val hair = 4.dp
    }

    /** Tek köşe ölçeği: karo 16, denetim 12, karo içi kutu 8, etiket 6. */
    object Radius {
        val tile = 12.dp
        val control = 24.dp
        val inner = 8.dp
        val tag = 24.dp
    }

    object Control {
        val button = 52.dp
        val buttonSmall = 44.dp
        /** Simge düğmesinin görünen boyu; dokunma alanı [touch]. */
        val icon = 44.dp
        /** En küçük dokunma alanı (Android erişilebilirlik kuralı). */
        val touch = 48.dp
        /** Bölmeli seçimde bir parçanın en küçük yüksekliği (ray 4 iç boşlukla 48 olur). */
        val segment = 40.dp
        val row = 52.dp
        val tag = 24.dp
        val tileIcon = 18.dp
        val statusDot = 8.dp
    }

    // Line height in em (1.6 × the font size), not sp: Almarai's Arabic marks reach 1.56 em, and with large system fonts
    // (non-linear scaling, Android 14+) a fixed sp line height shrank against the text, so a card's title ran into its note.
    /** Beş boy (28/22/17/15/13), kalınlık 400–600; altyazı içeriği (subtitle*) dışında başka boy yok. */
    object Type {
        val display = TextStyle(fontFamily = AppFont, fontSize = 24.sp, lineHeight = 1.6.em, fontWeight = FontWeight.Bold, letterSpacing = 0.sp)
        val title = TextStyle(fontFamily = AppFont, fontSize = 22.sp, lineHeight = 1.6.em, fontWeight = FontWeight.Bold)
        val headline = TextStyle(fontFamily = AppFont, fontSize = 17.sp, lineHeight = 1.6.em, fontWeight = FontWeight.Bold)
        /** Önceki altyazı satırları: headline boyu, normal kalınlık. */
        val line = TextStyle(fontFamily = AppFont, fontSize = 17.sp, lineHeight = 1.6.em, fontWeight = FontWeight.Normal)
        val body = TextStyle(fontFamily = AppFont, fontSize = 15.sp, lineHeight = 1.6.em, fontWeight = FontWeight.Normal)
        val caption = TextStyle(fontFamily = AppFont, fontSize = 13.sp, lineHeight = 1.6.em, fontWeight = FontWeight.Normal)
        // Tablo rakamları (TASARIM.md ilke 5): süre, sayaç ve kaydırıcı değeri değişirken rakamlar eş genişlikte kalır,
        // satır kaymaz.
        val titleNumeric = title.copy(fontFeatureSettings = "tnum")
        val captionNumeric = caption.copy(fontFeatureSettings = "tnum")
        /** Bilgi karosundaki ve kaydırıcının yanındaki değer: body yarı kalın, tablo rakamlı. */
        val value = body.copy(fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum")
        val subtitleCurrent = TextStyle(fontFamily = AppFont, fontSize = 28.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold)
        val subtitleLandscape = TextStyle(fontFamily = AppFont, fontSize = 36.sp, lineHeight = 44.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun CouchSubsTheme(content: @Composable () -> Unit) {
    val c = Tokens.Color
    MaterialTheme(
        // M3'ün kendi parçaları (anahtar rayı, açılır menü, kaydırıcı, iletişim kutusu) varsayılan mor tonlara düşmesin:
        // her yüzey rolü tokens.json'daki bir basamağa bağlanır, yüzey tonlaması (surfaceTint) kapalıdır.
        colorScheme = darkColorScheme(
            primary = c.accent, onPrimary = c.onAccent, primaryContainer = c.accentSoft, onPrimaryContainer = c.accentText,
            // Ters yüzeyde (snackbar) sarı eylem: tokens.json accentText'in açık görünüm değeri.
            inversePrimary = Color(0xFF7E5300),
            secondary = c.pro, onSecondary = c.onAccent, secondaryContainer = c.surface2, onSecondaryContainer = c.text,
            tertiary = c.pro, onTertiary = c.onAccent, tertiaryContainer = c.proSoft, onTertiaryContainer = c.pro,
            background = c.bg, onBackground = c.text, surface = c.surface, onSurface = c.text,
            surfaceVariant = c.surface2, onSurfaceVariant = c.secondary, surfaceTint = Color.Transparent,
            inverseSurface = c.text, inverseOnSurface = c.bg,
            error = c.danger, onError = c.onAccent, errorContainer = c.dangerSoft, onErrorContainer = c.danger,
            outline = c.borderStrong, outlineVariant = c.borderStrong, scrim = Color.Black,
            surfaceBright = c.raised, surfaceDim = c.bg,
            surfaceContainerLowest = c.bg, surfaceContainerLow = c.surface, surfaceContainer = c.surface,
            surfaceContainerHigh = c.surface2, surfaceContainerHighest = c.surface2,
        ),
        typography = Typography(
            displaySmall = Tokens.Type.display, titleLarge = Tokens.Type.title, titleMedium = Tokens.Type.headline,
            bodyLarge = Tokens.Type.body, bodyMedium = Tokens.Type.body, bodySmall = Tokens.Type.caption,
            labelLarge = Tokens.Type.headline, labelMedium = Tokens.Type.caption, labelSmall = Tokens.Type.caption,
            displayLarge = Tokens.Type.display, displayMedium = Tokens.Type.display,
            headlineLarge = Tokens.Type.display, headlineMedium = Tokens.Type.title, headlineSmall = Tokens.Type.headline,
            titleSmall = Tokens.Type.headline,
        ),
        shapes = Shapes(
            extraSmall = RoundedCornerShape(Tokens.Radius.tag), small = RoundedCornerShape(Tokens.Radius.inner),
            medium = RoundedCornerShape(Tokens.Radius.control), large = RoundedCornerShape(Tokens.Radius.tile),
            extraLarge = RoundedCornerShape(Tokens.Radius.tile),
        ),
    ) {
        // Dalga (ripple) ve renk verilmemiş simgeler açık renkte: varsayılan içerik rengi siyahtır, koyu zeminde basış görünmez.
        val direction = if (LocalConfiguration.current.locales[0].language == "ar") LayoutDirection.Rtl else LocalLayoutDirection.current
        CompositionLocalProvider(LocalContentColor provides c.text, LocalLayoutDirection provides direction, content = content)
    }
}

/** Her ekranın zemini: düz `bg` (ışık, degrade ve parıltı yok). */
@Composable
fun ScreenBackground(content: @Composable BoxScope.() -> Unit) {
    Box(Modifier.fillMaxSize().background(Tokens.Color.bg), content = content)
}

enum class TileStyle { NORMAL, ACTIVE }

/**
 * Karo: düz yüzey ve 1 px çerçeve; etkin (seçili) karo 1 px sarı çerçeveyle belli olur, parlamaz. Dokunulan karo basılıyken
 * %97 ölçeğe iner ve zemini surface2 olur; klavye ya da kumanda odağında 2 px accentText çerçeve alır (TASARIM.md ilke 7).
 * [toggled] verilirse karo bir anahtardır (ör. paket açık/kapalı): erişilebilirlikte durumuyla okunur.
 */
@Composable
fun Tile(
    modifier: Modifier = Modifier, style: TileStyle = TileStyle.NORMAL, onClick: (() -> Unit)? = null, toggled: Boolean? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(Tokens.Radius.tile)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val focused by interaction.collectIsFocusedAsState()
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, tween(100), label = "tile")
    val border = when {
        focused -> BorderStroke(2.dp, Tokens.Color.accentText)
        style == TileStyle.ACTIVE -> BorderStroke(1.dp, Tokens.Color.accent)
        else -> BorderStroke(1.dp, Tokens.Color.border)
    }
    Column(
        modifier.scale(scale)
            .background(if (pressed) Tokens.Color.surface2 else Tokens.Color.surface, shape)
            .border(border, shape)
            .let {
                when {
                    onClick == null -> it
                    toggled != null -> it.toggleable(toggled, interaction, indication = null, role = Role.Switch) { onClick() }
                    else -> it.clickable(interaction, indication = null, role = Role.Button, onClick = onClick)
                }
            }
            .padding(Tokens.Space.tile),
        verticalArrangement = Arrangement.spacedBy(Tokens.Space.inline),
        content = content,
    )
}

/** Karo başlığı (caption, ikincil renk). */
@Composable
fun TileLabel(text: String, color: Color = Tokens.Color.secondary) = Text(text, style = Tokens.Type.caption, color = color)

/** Karo içindeki bölüm başlığı (headline): uzun karolarda ayarları gruplar. */
@Composable
fun SectionTitle(text: String) = Text(text, style = Tokens.Type.headline, color = Tokens.Color.text)

/**
 * Birincil düğme: düz sarı, gölgesiz; basılıyken accentHi ve %97 ölçek. Devre dışıyken surface2 zemin ve ikincil yazı
 * (soldurulmuş sarı kullanılmaz). Ekranda bir tane. Yükseklik en az 52; büyük yazıda uzar.
 */
private val ButtonContentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
private val GhostContentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)

@Composable
fun PrimaryButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Button(
        onClick, enabled = enabled, interactionSource = interaction, shape = RoundedCornerShape(Tokens.Radius.control), elevation = null,
        contentPadding = ButtonContentPadding,
        colors = ButtonDefaults.buttonColors(containerColor = if (pressed) Tokens.Color.accentHi else Tokens.Color.accent,
            contentColor = Tokens.Color.onAccent, disabledContainerColor = Tokens.Color.surface2,
            disabledContentColor = Tokens.Color.secondary),
        modifier = modifier.fillMaxWidth().heightIn(min = Tokens.Control.button).scale(if (pressed) 0.97f else 1f),
    ) { ButtonLabel(text) }
}

@Composable
fun SecondaryButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Button(onClick, enabled = enabled, shape = RoundedCornerShape(Tokens.Radius.control), border = BorderStroke(1.dp, Tokens.Color.borderStrong),
        contentPadding = ButtonContentPadding,
        colors = ButtonDefaults.buttonColors(containerColor = Tokens.Color.surface2, contentColor = Tokens.Color.text), elevation = null,
        modifier = modifier.fillMaxWidth().heightIn(min = Tokens.Control.button)) { ButtonLabel(text) }
}

@Composable
fun GhostButton(text: String, modifier: Modifier = Modifier, color: Color = Tokens.Color.accentText, onClick: () -> Unit) {
    TextButton(onClick, contentPadding = GhostContentPadding, modifier = modifier.heightIn(min = Tokens.Control.buttonSmall)) { ButtonLabel(text, color) }
}

/**
 * Button label: fits cleanly on 1 line when space allows, shrinks gently down to 0.80x on narrow multi-button rows,
 * and wraps neatly to up to 2 centered lines (3 at large system font scale) so Arabic words are never clipped.
 */
@Composable
private fun ButtonLabel(text: String, color: Color = Color.Unspecified) {
    val style = Tokens.Type.headline
    val large = LocalDensity.current.fontScale >= 1.3f
    var scale by remember(text) { mutableFloatStateOf(1f) }
    Text(
        text = text,
        style = style.copy(fontSize = style.fontSize * scale, lineHeight = style.lineHeight * scale),
        color = color,
        textAlign = TextAlign.Center,
        maxLines = if (large) 3 else 2,
        softWrap = true,
        overflow = TextOverflow.Ellipsis,
        onTextLayout = {
            if (!large) {
                val needsShrink = it.didOverflowWidth || it.didOverflowHeight || (it.lineCount > 1 && scale > 0.82f)
                val minScale = if (it.didOverflowWidth || it.didOverflowHeight) 0.72f else 0.82f
                if (needsShrink && scale > minScale) {
                    scale = (scale - 0.06f).coerceAtLeast(minScale)
                }
            }
        },
    )
}

/** Tehlikeli: kırmızı tonlu zemin, kırmızı yazı, çerçevesiz ("Çeviriyi durdur"). */
@Composable
fun DestructiveButton(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Button(onClick, shape = RoundedCornerShape(Tokens.Radius.control), elevation = null,
        contentPadding = ButtonContentPadding,
        colors = ButtonDefaults.buttonColors(containerColor = Tokens.Color.dangerSoft, contentColor = Tokens.Color.danger),
        modifier = modifier.fillMaxWidth().heightIn(min = Tokens.Control.button)) { ButtonLabel(text) }
}

/**
 * Simge düğmesi: görünen kare 44, dokunma alanı 48 (minimumInteractiveComponentSize). Ekran okuyucu [label]'ı düğme olarak
 * okur; içindeki simgenin açıklaması olmamalı (null), yoksa ad iki kez okunur.
 */
@Composable
fun IconSquare(label: String, modifier: Modifier = Modifier, onClick: () -> Unit, content: @Composable () -> Unit) {
    val shape = CircleShape
    Box(
        modifier.minimumInteractiveComponentSize().size(Tokens.Control.icon).clip(shape)
            .background(Tokens.Color.surface2).border(1.dp, Tokens.Color.border, shape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { content() }
}

/** Etiket: en az 24 yükseklik, 6 köşe, caption; nötr (surface2 + ikincil yazı) ya da oyun paketi için mor ([pro]). */
@Composable
fun Pill(text: String, modifier: Modifier = Modifier, pro: Boolean = false) {
    Box(
        modifier.heightIn(min = Tokens.Control.tag)
            .background(if (pro) Tokens.Color.proSoft else Tokens.Color.surface2, RoundedCornerShape(Tokens.Radius.tag))
            .padding(horizontal = Tokens.Space.inline),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = Tokens.Type.caption, color = if (pro) Tokens.Color.pro else Tokens.Color.secondary, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
    }
}

/** Kaydırıcı renkleri (tüm kaydırıcılar aynı): sarı dolu kısım, border ray, açık tutamaç; adım işaretleri görünmez. */
@Composable
fun couchSliderColors(): SliderColors = SliderDefaults.colors(
    thumbColor = Tokens.Color.accent, activeTrackColor = Tokens.Color.accent, inactiveTrackColor = Tokens.Color.borderStrong,
    activeTickColor = Color.Transparent, inactiveTickColor = Color.Transparent,
)

/** Sistemde "animasyonları kapat" (azaltılmış hareket) açık mı. */
@Composable
fun reducedMotion(): Boolean {
    val context = LocalContext.current
    return remember { Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f }
}

/**
 * Durum noktası (8 dp). Yalnız [live] (çeviri canlı) iken 2 sn'de bir genişleyip sönen halka atar; "Bağlı", "Hazır"
 * gibi durumlarda ve azaltılmış harekette durur.
 */
@Composable
fun LiveDot(color: Color = Tokens.Color.success, live: Boolean = false) {
    val animate = live && !reducedMotion()
    Box(Modifier.size(Tokens.Control.statusDot * 2), contentAlignment = Alignment.Center) {
        if (animate) {
            val transition = rememberInfiniteTransition(label = "pulse")
            val ring by transition.animateFloat(0f, 1f, infiniteRepeatable(tween(2000), RepeatMode.Restart), label = "ring")
            Canvas(Modifier.fillMaxSize()) {
                drawCircle(color.copy(alpha = (1 - ring) * 0.7f), radius = size.minDimension / 2 * (0.5f + ring * 0.5f), style = Stroke(2.dp.toPx()))
            }
        }
        Box(Modifier.size(Tokens.Control.statusDot).background(color, CircleShape))
    }
}

/**
 * Durum: nokta + kelime, zeminsiz ("Bağlı", "Çeviri sürüyor · 4:10"). Canlı durum etiket değildir. Süre taşıyan durum
 * [Tokens.Type.captionNumeric] ile yazılır (tablo rakamları).
 */
@Composable
fun StatusLabel(text: String, ok: Boolean = true, live: Boolean = false, style: TextStyle = Tokens.Type.caption) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(Tokens.Space.hair)) {
        LiveDot(if (ok) Tokens.Color.success else Tokens.Color.secondary, live = live)
        Text(text, style = style, color = Tokens.Color.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun Field(
    value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier,
    secret: Boolean = false, keyboard: androidx.compose.foundation.text.KeyboardOptions = androidx.compose.foundation.text.KeyboardOptions.Default,
    // Çok satırlı alan (ör. ek talimat): en az bu kadar satır; 1 ise tek satır.
    lines: Int = 1, placeholder: String? = null,
) {
    OutlinedTextField(
        value, onChange, modifier.fillMaxWidth(), label = { Text(label, style = Tokens.Type.caption) }, singleLine = lines == 1,
        minLines = lines, maxLines = if (lines == 1) 1 else lines * 2,
        placeholder = placeholder?.let { { Text(it, style = Tokens.Type.headline, color = Tokens.Color.secondary) } },
        textStyle = Tokens.Type.headline, shape = RoundedCornerShape(Tokens.Radius.control), keyboardOptions = keyboard,
        visualTransformation = if (secret) androidx.compose.ui.text.input.PasswordVisualTransformation() else VisualTransformation.None,
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = Tokens.Color.surface2, unfocusedContainerColor = Tokens.Color.surface2,
            focusedBorderColor = Tokens.Color.accent, unfocusedBorderColor = Tokens.Color.borderStrong, cursorColor = Tokens.Color.accent,
            focusedLabelColor = Tokens.Color.secondary, unfocusedLabelColor = Tokens.Color.secondary,
        ),
    )
}

/**
 * Ekran iskeleti (iPhone'daki MobileScreen ile aynı): içerik ekranın en üstüne ve en altına kadar kayar; başlık satırı ve
 * alttaki düğme bölgesi (birincil en altta) içeriğin üstünde yüzer, arkalarında düz zemin şeridi yoktur. Kenarlarda
 * içerik sert kesilmez: zemin rengi ekranın kenarından çubuğun iç tarafına doğru saydamlaşır (iOS 26'nın yumuşak kaydırma
 * kenarı gibi). Son öğe düğmelerin altında kalmaz: çubukların ölçülen yüksekliği kaydırmanın iç boşluğuna eklenir.
 * Klavye açılınca alt bölge klavyenin üstüne çıkar (safeDrawing, IME dahil).
 */
@Composable
fun ScreenScaffold(
    top: (@Composable () -> Unit)? = null,
    bottom: (@Composable ColumnScope.() -> Unit)? = null,
    scroll: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val density = LocalDensity.current
    var topHeight by remember { mutableStateOf(0.dp) }
    var bottomHeight by remember { mutableStateOf(0.dp) }
    val sides = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)
    ScreenBackground {
        val state = rememberScrollState()
        Column(
            Modifier.fillMaxSize().let { if (scroll) it.verticalScroll(state) else it }
                .windowInsetsPadding(sides)
                .padding(start = Tokens.Space.screen, end = Tokens.Space.screen, top = topHeight,
                    bottom = if (bottom != null) bottomHeight + Tokens.Space.gap else bottomHeight),
            verticalArrangement = Arrangement.spacedBy(Tokens.Space.gap),
            content = content,
        )
        EdgeBar(Alignment.TopCenter, Modifier.onSizeChanged { topHeight = with(density) { it.height.toDp() } }) {
            Column(
                Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                    .padding(start = Tokens.Space.screen, end = Tokens.Space.screen, top = Tokens.Space.screen, bottom = Tokens.Space.gap),
            ) { top?.invoke() }
        }
        EdgeBar(Alignment.BottomCenter, Modifier.onSizeChanged { bottomHeight = with(density) { it.height.toDp() } }) {
            Column(
                Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                    .padding(start = Tokens.Space.screen, end = Tokens.Space.screen, top = Tokens.Space.gap, bottom = Tokens.Space.screen),
                verticalArrangement = Arrangement.spacedBy(Tokens.Space.gap), horizontalAlignment = Alignment.CenterHorizontally,
            ) { bottom?.invoke(this) }
        }
    }
}

/**
 * Kaydırmanın üstünde yüzen kenar çubuğu. Arkasındaki zemin ekranın kenarında neredeyse opak, çubuğun iç kenarına doğru
 * saydamlaşır; kayan içerik çubuğun altına yumuşakça girer, düz şerit ve sert çizgi oluşmaz. Zemin dokunuş almaz.
 */
@Composable
private fun BoxScope.EdgeBar(alignment: Alignment, modifier: Modifier, content: @Composable () -> Unit) {
    val atTop = alignment == Alignment.TopCenter
    val bg = Tokens.Color.bg
    Box(
        Modifier.align(alignment).fillMaxWidth().then(modifier).drawBehind {
            val stops = arrayOf(0f to bg.copy(alpha = 0.96f), 0.55f to bg.copy(alpha = 0.88f), 1f to bg.copy(alpha = 0f))
            drawRect(if (atTop) Brush.verticalGradient(*stops, startY = 0f, endY = size.height)
                else Brush.verticalGradient(*stops, startY = size.height, endY = 0f))
        },
    ) { content() }
}

@Composable
fun BodyText(text: String, color: Color = Tokens.Color.secondary, align: TextAlign? = null) =
    Text(text, style = Tokens.Type.body, color = color, textAlign = align)

/** Geniş karonun içindeki 52 yükseklikli satır (ayarlar, profil); bir yere götüren satırın sonunda `›` durur. */
@Composable
fun RowItem(title: String, value: String? = null, onClick: (() -> Unit)? = null, trailing: (@Composable () -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = Tokens.Control.row)
            .let { if (onClick != null) it.clickable(role = Role.Button, onClick = onClick) else it }
            .padding(vertical = Tokens.Space.hair),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Tokens.Space.gap),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Tokens.Space.hair)) {
            Text(title, style = Tokens.Type.headline, color = Tokens.Color.text)
            value?.let { Text(it, style = Tokens.Type.caption, color = Tokens.Color.secondary) }
        }
        trailing?.invoke()
        if (onClick != null) Chevron()
    }
}
