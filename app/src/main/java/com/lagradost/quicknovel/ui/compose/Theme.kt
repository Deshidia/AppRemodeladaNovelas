package com.lagradost.quicknovel.ui.compose

import android.content.Context
import android.util.TypedValue
import androidx.appcompat.R as AppCompatR
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RippleConfiguration
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material.ripple.RippleAlpha
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import com.google.android.material.R as MaterialR
import com.lagradost.quicknovel.R

/**
 * Paleta de la app en Compose.
 *
 * La app define sus colores como *atributos de tema* XML (attrs.xml + overlays en styles.xml:
 * AppTheme, AmoledMode, AmoledModeLight, LightMode, MonetMode y OverlayPrimaryColor*).
 * Para no duplicar la lógica de temas, aquí se resuelven esos mismos atributos desde el
 * tema ya aplicado por [com.lagradost.quicknovel.CommonActivity.loadThemes], de modo que
 * Compose hereda automáticamente cualquier variante de tema y de color primario.
 */
data class QNColors(
    val colorPrimary: Color,
    val colorPrimaryDark: Color,
    val colorAccent: Color,
    val colorOnPrimary: Color,
    val colorSearch: Color,
    val colorOngoing: Color,
    val primaryGrayBackground: Color,
    val primaryBlackBackground: Color,
    val iconGrayBackground: Color,
    val boxItemBackground: Color,
    val textColor: Color,
    val grayTextColor: Color,
    val iconColor: Color,
    val white: Color,
)

/** Colores personalizados disponibles junto a [MaterialTheme.colorScheme]. */
val LocalQNColors = staticCompositionLocalOf<QNColors> {
    error("QNColors no está disponible fuera de QuickNovelTheme")
}

/** Acceso cómodo a los colores del fork desde cualquier composable: `val colors = QNTheme.colors`. */
object QNTheme {
    val colors: QNColors
        @Composable get() = LocalQNColors.current
}

/**
 * Fuente de toda la app: el tema XML define `AppTextViewStyle` con
 * `@font/google_sans` (familia Product Sans), así que todos los TextView la
 * usan. En Compose la aplicamos a la tipografía de MaterialTheme para que
 * cualquier `Text` herede la misma letra.
 */
val AppFontFamily: FontFamily = FontFamily(
    Font(R.font.productsans_regular, FontWeight.Normal),
    Font(R.font.productsans_medium, FontWeight.Medium),
    Font(R.font.productsans_bold, FontWeight.Bold),
)

/** Tipografía con la familia de la app en TODOS los estilos. */
private fun qnTypography(): Typography {
    val base = Typography()
    return base.copy(
        displayLarge = base.displayLarge.copy(fontFamily = AppFontFamily),
        displayMedium = base.displayMedium.copy(fontFamily = AppFontFamily),
        displaySmall = base.displaySmall.copy(fontFamily = AppFontFamily),
        headlineLarge = base.headlineLarge.copy(fontFamily = AppFontFamily),
        headlineMedium = base.headlineMedium.copy(fontFamily = AppFontFamily),
        headlineSmall = base.headlineSmall.copy(fontFamily = AppFontFamily),
        titleLarge = base.titleLarge.copy(fontFamily = AppFontFamily),
        titleMedium = base.titleMedium.copy(fontFamily = AppFontFamily),
        titleSmall = base.titleSmall.copy(fontFamily = AppFontFamily),
        bodyLarge = base.bodyLarge.copy(fontFamily = AppFontFamily),
        bodyMedium = base.bodyMedium.copy(fontFamily = AppFontFamily),
        bodySmall = base.bodySmall.copy(fontFamily = AppFontFamily),
        labelLarge = base.labelLarge.copy(fontFamily = AppFontFamily),
        labelMedium = base.labelMedium.copy(fontFamily = AppFontFamily),
        labelSmall = base.labelSmall.copy(fontFamily = AppFontFamily),
    )
}

/**
 * Resuelve un atributo de color del tema actual de la actividad.
 * Devuelve [fallback] si el atributo no existe o no es un color (evita crashes en variantes raras).
 */
fun Context.qnColorAttr(attrRes: Int, fallback: Int = 0xFF000000.toInt()): Int {
    val typedValue = TypedValue()
    val resolved = try {
        theme.resolveAttribute(attrRes, typedValue, true)
    } catch (_: Exception) {
        false
    }
    val isColor = resolved &&
        typedValue.type >= TypedValue.TYPE_FIRST_COLOR_INT &&
        typedValue.type <= TypedValue.TYPE_LAST_COLOR_INT
    return if (isColor) typedValue.data else fallback
}

private fun Context.qnColor(attrRes: Int, fallback: Long): Color = Color(qnColorAttr(attrRes, fallback.toInt()))

/**
 * Tema raíz de toda la UI en Compose. Mantiene exactamente la estética XML:
 *  - fondo negro/amoled      -> [QNColors.primaryBlackBackground]
 *  - fondo de barras/tabs    -> [QNColors.primaryGrayBackground]
 *  - tarjetas e items        -> [QNColors.boxItemBackground]
 *  - texto principal/gris    -> [QNColors.textColor] / [QNColors.grayTextColor]
 *  - color de acento         -> [QNColors.colorPrimary]
 */
@Composable
@OptIn(ExperimentalMaterial3Api::class)
fun QuickNovelTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val colors = remember {
        QNColors(
            colorPrimary = context.qnColor(R.attr.colorPrimary, 0xFF3D50FA),
            colorPrimaryDark = context.qnColor(R.attr.colorPrimaryDark, 0xFF3700B3),
            colorAccent = context.qnColor(AppCompatR.attr.colorAccent, 0xFF3B65F5),
            colorOnPrimary = context.qnColor(MaterialR.attr.colorOnPrimary, 0xFFFFFFFF),
            colorSearch = context.qnColor(R.attr.colorSearch, 0xFF303135),
            colorOngoing = context.qnColor(R.attr.colorOngoing, 0xFFF53B66),
            primaryGrayBackground = context.qnColor(R.attr.primaryGrayBackground, 0xFF2B2C30),
            primaryBlackBackground = context.qnColor(R.attr.primaryBlackBackground, 0xFF111111),
            iconGrayBackground = context.qnColor(R.attr.iconGrayBackground, 0xFF1C1C20),
            boxItemBackground = context.qnColor(R.attr.boxItemBackground, 0xFF161616),
            textColor = context.qnColor(R.attr.textColor, 0xFFE9EAEE),
            grayTextColor = context.qnColor(R.attr.grayTextColor, 0xFF9BA0A4),
            iconColor = context.qnColor(R.attr.iconColor, 0xFF9BA0A6),
            white = context.qnColor(R.attr.white, 0xFFFFFFFF),
        )
    }

    val scheme = darkColorScheme(
        primary = colors.colorPrimary,
        onPrimary = colors.colorOnPrimary,
        primaryContainer = colors.colorPrimaryDark,
        onPrimaryContainer = colors.colorOnPrimary,
        secondary = colors.colorAccent,
        onSecondary = colors.colorOnPrimary,
        background = colors.primaryBlackBackground,
        onBackground = colors.textColor,
        surface = colors.primaryGrayBackground,
        onSurface = colors.textColor,
        surfaceVariant = colors.boxItemBackground,
        onSurfaceVariant = colors.grayTextColor,
        surfaceContainerLowest = colors.primaryBlackBackground,
        surfaceContainerLow = colors.primaryBlackBackground,
        surfaceContainer = colors.primaryGrayBackground,
        surfaceContainerHigh = colors.iconGrayBackground,
        surfaceContainerHighest = colors.iconGrayBackground,
        error = colors.colorOngoing,
        onError = colors.colorOnPrimary,
        outline = colors.grayTextColor,
        outlineVariant = colors.boxItemBackground,
        inverseSurface = colors.textColor,
        inverseOnSurface = colors.primaryBlackBackground,
    )

    CompositionLocalProvider(
        LocalQNColors provides colors,
        // El tema XML fijaba android:colorControlHighlight = ?attr/textColor (OPACO), así
        // que cada ripple de selectableItemBackground destellaba con el color de texto a
        // plena opacidad. Replicamos eso globalmente (los pocos ripples translúcidos
        // concretos del original usan su propio color y no pasan por ripple()).
        LocalRippleConfiguration provides RippleConfiguration(
            rippleAlpha = RippleAlpha(
                draggedAlpha = 1f,
                focusedAlpha = 1f,
                hoveredAlpha = 1f,
                pressedAlpha = 1f
            )
        )
    ) {
        MaterialTheme(
            colorScheme = scheme,
            typography = qnTypography(),
            content = content
        )
    }
}
