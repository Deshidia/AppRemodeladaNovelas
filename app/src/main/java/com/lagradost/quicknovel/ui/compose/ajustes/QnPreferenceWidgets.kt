package com.lagradost.quicknovel.ui.compose.ajustes

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import com.lagradost.quicknovel.mvvm.safe
import com.lagradost.quicknovel.ui.compose.AppFontFamily
import com.lagradost.quicknovel.ui.compose.QNTheme
import com.lagradost.quicknovel.util.SingleSelectionHelper.showBottomDialog
import com.lagradost.quicknovel.util.SingleSelectionHelper.showDialog

/**
 * Filas de preferencia para la pantalla de Ajustes en Compose.
 *
 * Replican EXACTAMENTE el aspecto de androidx.preference 1.2.1 tal y como se renderiza
 * con el tema QuickNovel. El original usa PreferenceFragmentCompat, que aplica
 * PreferenceThemeOverlay al no estar `preferenceTheme` sobrescrito en styles.xml, así que
 * las filas salen de preference_material.xml y las categorías de
 * preference_category_material.xml:
 *  - fila: minHeight 48dp (listPreferredItemHeightSmall) + 16dp de padding lateral
 *    (listPreferredItemPaddingStart/End = abc_list_item_padding_horizontal_material);
 *  - marco del icono (image_frame.xml): minWidth 56dp con 8dp de padding final; el icono
 *    se dibuja en su tamaño natural (máx 48dp, PreferenceImageView) pegado al inicio y
 *    centrado verticalmente;
 *  - bloque de texto: 16dp de padding vertical arriba y abajo;
 *  - título 16sp (textAppearanceListItem = TextAppearance.AppCompat.Subhead, el
 *    textColorPrimary del tema) y resumen 14sp (textAppearanceSmall) con el color
 *    secundario del tema (android:textColorSecondary = grayTextColor en AppTheme);
 *  - sin divisores: el DividerDecoration de PreferenceFragmentCompat se configura con el
 *    android:divider / android:dividerHeight del estilo preferenceFragmentCompatStyle,
 *    que en esta app (PreferenceTheme -> AppTheme) es transparente con altura 0dp.
 *
 * Además leen/escriben EXACTAMENTE las mismas claves de
 * androidx.preference.PreferenceManager.getDefaultSharedPreferences que usaba
 * SettingsFragment, de modo que el resto de la app sigue leyendo los mismos valores.
 */

/**
 * Color de las cabeceras de categoría, tal y como lo pinta androidx.preference 1.2.1 con
 * el tema de esta app. Verificado contra el AAR real de preference 1.2.1:
 *
 *  - el título va en un TextView con estilo EXPLICITO `PreferenceCategoryTitleTextStyle`
 *    (preference_category_material.xml), cuyo textColor es `?attr/preferenceCategoryTitleTextColor`;
 *  - `PreferenceThemeOverlay` define ese attr como `preference_fallback_accent_color`
 *    (#008577), PERO el comentario del propio AAR lo dice: «we attempt to resolve colorAccent
 *    and set that instead — we only end up using this color if we are not inside an AppCompat
 *    theme». Al hacer bind, PreferenceCategory resuelve `colorAccent` del tema y lo aplica;
 *  - esta app SÍ es un tema AppCompat (AppTheme con colorAccent = @color/colorAccent,
 *    azul #3b65f5), así que el verde #008577 NUNCA llega a verse: las cabeceras son AZULES.
 */
private val PreferenceCategoryTitleColor: Color? = null

/** Título de sección de ajustes (replica PreferenceCategory de settings.xml). */
@Composable
fun QnSettingsSection(title: String) {
    val colors = QNTheme.colors
    // El layout preference_category_material.xml aplica el estilo EXPLICITO
    // PreferenceCategoryTitleTextStyle sobre el TextView, que gana al
    // android:textViewStyle (google_sans): su textAppearance es
    // TextAppearance.AppCompat.Body2 => sans-serif (Roboto) MEDIUM 14sp.
    val titleColor = PreferenceCategoryTitleColor ?: colors.colorAccent
    Text(
        text = title,
        color = titleColor,
        fontSize = 14.sp,
        fontWeight = FontWeight.Medium,
        fontFamily = FontFamily.Default, // sans-serif (Roboto), no google_sans
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .fillMaxWidth()
            // preference_category_material.xml: marginTop 16dp del contenedor +
            // paddingTop/Bottom 8dp del bloque de texto
            .padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 8.dp)
    )
}

/** Fila de preferencia con icono, título y resumen opcional (Preference clásica). */
@Composable
fun QnPreference(
    iconRes: Int,
    title: String,
    summary: String? = null,
    // Tinte explícito del icono: null = attr "white" del tema. Los drawables con
    // fillColor blanco literal (p. ej. ic_baseline_lock_24) van SIEMPRE blancos.
    iconTint: Color? = null,
    onClick: () -> Unit,
) {
    val colors = QNTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            // minHeight = listPreferredItemHeightSmall (48dp) de preference_material.xml
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick)
            // 16dp laterales (listPreferredItemPaddingStart/End)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // image_frame del layout original: minWidth 56dp, gravity start|center_vertical:
        // el icono pega al inicio de la fila (los drawables son vectores de 24dp)
        Box(
            modifier = Modifier.width(56.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                // Los drawables originales son blancos (android:tint="?attr/white" o
                // fillColor blanco); el ImageView de androidx.preference no aplica ningún
                // tinte adicional, así que se respeta el attr "white" del tema (negro en
                // LightMode, blanco en el resto) en vez de iconColor. EXCEPCIÓN: iconos
                // como ic_baseline_lock_24 llevan fillColor blanco LITERAL (sin tint) y
                // siguen blancos incluso en LightMode -> override con [iconTint].
                tint = iconTint ?: colors.white
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                // 16dp de padding vertical del bloque de texto (preference_material.xml)
                .padding(vertical = 16.dp)
        ) {
            Text(
                text = title,
                // textAppearanceListItem = TitleMedium (16sp, lineHeight 24sp) PERO el
                // android:textViewStyle (AppTextViewStyle: productsans regular) gana al
                // aplicarse DESPUES como estilo por defecto del TextView: peso 400
                color = colors.textColor,
                fontSize = 16.sp,
                fontWeight = FontWeight.Normal,
                letterSpacing = 0.15.sp,
                lineHeight = 24.sp,
                fontFamily = AppFontFamily,
                // singleLine + ellipsize=marquee del XML (nunca envuelve)
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!summary.isNullOrEmpty()) {
                Text(
                    text = summary,
                    color = colors.grayTextColor, // textColorSecondary -> grayTextColor
                    fontSize = 14.sp,
                    // PreferenceSummaryTextStyle (estilo explicito) -> sin google_sans:
                    // sans-serif (Roboto) regular
                    maxLines = 10,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/**
 * Equivalente a SwitchPreference de settings.xml (preference_widget_switch): un switch a
 * la derecha del widget_frame (paddingStart 16dp) que persiste un Boolean en la clave
 * dada (mismas claves y defaultValue). El switch original es el framework Switch de
 * preference_widget_switch.xml; aquí se usa el Switch de Material3 con el tema de la app
 * mapeado (thumb/track en colorPrimary/primaryContainer al activar), su equivalente más
 * cercano en Compose.
 */
@Composable
fun QnSwitchPreference(
    iconRes: Int,
    title: String,
    summary: String? = null,
    key: String,
    defaultValue: Boolean = true,
    onToggled: ((Boolean) -> Unit)? = null,
) {
    val colors = QNTheme.colors
    val context = LocalContext.current
    val prefs = remember { PreferenceManager.getDefaultSharedPreferences(context) }
    var checked by remember(key) { mutableStateOf(prefs.getBoolean(key, defaultValue)) }

    val toggle: (Boolean) -> Unit = { newValue ->
        checked = newValue
        prefs.edit { putBoolean(key, newValue) }
        onToggled?.invoke(newValue)
    }

    // Misma geometría que QnPreference (preference_material.xml también para switches).
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable { toggle(!checked) }
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier.width(56.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = colors.white
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(vertical = 16.dp)
                // El widget_frame original tiene 16dp de paddingStart entre texto y switch.
                .padding(end = 16.dp)
        ) {
            Text(
                text = title,
                // TitleMedium (16sp) + AppTextViewStyle: productsans REGULAR 400 (ver
                // QnPreference); singleLine + marquee del XML
                color = colors.textColor,
                fontSize = 16.sp,
                fontWeight = FontWeight.Normal,
                letterSpacing = 0.15.sp,
                lineHeight = 24.sp,
                fontFamily = AppFontFamily,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!summary.isNullOrEmpty()) {
                Text(
                    text = summary,
                    color = colors.grayTextColor,
                    fontSize = 14.sp,
                    // PreferenceSummaryTextStyle: sans-serif (Roboto), no google_sans
                    maxLines = 10,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        // Switch del framework (preference_widget_switch.xml): track fino de 14dp y
        // thumb de ~28dp, SIN icono interior ni borde M3.
        FrameworkSwitch(checked = checked, onCheckedChange = toggle)
    }
}

/**
 * Réplica del android.widget.Switch del framework que usaba preference_widget_switch.xml.
 * Medido contra los assets REALES del framework (androidx/appcompat copia literal de
 * frameworks/base, medidos píxel a píxel a mdpi, donde 1px mdpi = 1dp):
 *  - track: switch_track_mtrl 9-patch de 26x18dp, barra visual de 14dp de alto (16dp dentro
 *      del asset, estirada a todo el ancho del widget) y SEMI-TRANSPARENTE (el asset lleva
 *      el color a media opacidad: marcado = colorControlActivated, sin marcar = textColor);
 *  - thumb: btn_switch_to_on/off_mtrl 9-patch de 29x29dp con padding 5dp => mThumbWidth 19dp,
 *      círculo visual de ~20dp; marcado = colorControlActivated (colorAccent), sin marcar = gris;
 *  - widget: Switch.onMeasure => switchWidth = 2 x mThumbWidth = 38dp, alto = 29dp (el asset
 *      del thumb manda sobre el track de 18dp);
 *  - viaje del thumb: de extremo a extremo de la caja de 38dp (38 - 20 = 18dp).
 *  Sin icono en el thumb y sin borde (el Switch M3 se veía totalmente distinto).
 */
@Composable
private fun FrameworkSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val colors = QNTheme.colors
    val activated = colors.colorAccent // colorControlActivated = colorAccent del tema
    val trackColor = if (checked) activated else colors.textColor
    val thumbColor = if (checked) activated else Color(0xFFBDBDBD)

    Box(
        modifier = Modifier
            // Switch.onMeasure: 2 x 19dp de thumb = 38dp de ancho, 29dp de alto
            .size(width = 38.dp, height = 29.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { onCheckedChange(!checked) },
        contentAlignment = Alignment.Center
    ) {
        // track de 14dp de alto, a todo el ancho del widget (38dp) y al 50% de opacidad,
        // como el 9-patch switch_track_mtrl del framework
        Box(
            Modifier
                .size(width = 38.dp, height = 14.dp)
                .clip(RoundedCornerShape(7.dp))
                .background(trackColor.copy(alpha = 0.5f))
        )
        // thumb de 20dp que viaja de extremo a extremo (18dp)
        Box(
            Modifier
                .align(if (checked) Alignment.CenterEnd else Alignment.CenterStart)
                .size(20.dp)
                .clip(CircleShape)
                .background(thumbColor)
        )
    }
}

/**
 * Equivalente a las Preference de settings.xml con selector de valor (rating_format,
 * download_format, theme, primary_color):
 *  - SIN resumen: en el XML son <Preference> sin android:summary y el atributo
 *    useSimpleSummaryProvider solo lo consumen ListPreference y EditTextPreference, así
 *    que androidx.preference no muestra ningún valor debajo del título;
 *  - al pulsar abre el MISMO diálogo legacy que usaba SettingsFragment
 *    (BottomSheetDialog con [useBottomSheet] = true, AlertDialog con Apply/Cancel en
 *    caso contrario, ambos de util/SingleSelectionHelper.kt);
 *  - la escritura guarda el mismo valor del array en la misma clave.
 *
 * [beforeWrite] se ejecuta dentro del bloque de guardado (antes de escribir), como el
 * AnyAdapter.sharedPool.clear() del original. [onSaved] se llama tras guardar
 * (p. ej. activity?.recreate() para los temas).
 */
@Composable
fun QnListPreference(
    iconRes: Int,
    title: String,
    key: String,
    defaultValue: String,
    entries: List<String>,
    entryValues: List<String>,
    useBottomSheet: Boolean = true,
    showApply: Boolean = false,
    dialogTitle: String = title,
    beforeWrite: (() -> Unit)? = null,
    onSaved: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val prefs = remember { PreferenceManager.getDefaultSharedPreferences(context) }

    QnPreference(iconRes = iconRes, title = title) {
        val selectedIndex = entryValues.indexOf(prefs.getString(key, null) ?: defaultValue)
        if (useBottomSheet) {
            context.showBottomDialog(
                entries,
                selectedIndex,
                dialogTitle,
                false,
                {}
            ) { index ->
                safe {
                    beforeWrite?.invoke()
                    prefs.edit { putString(key, entryValues[index]) }
                    onSaved?.invoke()
                }
            }
        } else {
            context.showDialog(
                entries,
                selectedIndex,
                dialogTitle,
                showApply,
                {}
            ) { index ->
                safe {
                    beforeWrite?.invoke()
                    prefs.edit { putString(key, entryValues[index]) }
                    onSaved?.invoke()
                }
            }
        }
    }
}
