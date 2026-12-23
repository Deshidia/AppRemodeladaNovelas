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
 * Color de las cabeceras de categoría. androidx.preference NO usa el colorAccent de la
 * app para las categorías: `preferenceCategoryTitleTextColor` vale
 * `preference_fallback_accent_color` (#008577) en PreferenceThemeOverlay, y esta app no
 * redefine ese atributo (el binding por colorAccent solo corre en APIs < 21, y minSdk es 21).
 */
private val PreferenceCategoryTitleColor = Color(0xFF008577)

/** Título de sección de ajustes (replica PreferenceCategory de settings.xml). */
@Composable
fun QnSettingsSection(title: String) {
    Text(
        text = title,
        // preferenceCategoryTitleTextAppearance -> Body2 14sp REGULAR; el
        // android:textViewStyle (AppTextViewStyle) le pone google_sans por encima
        color = PreferenceCategoryTitleColor,
        fontSize = 14.sp,
        fontWeight = FontWeight.Normal,
        fontFamily = AppFontFamily,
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
                // textAppearanceListItem = TitleMedium (16sp, peso 500, letterSpacing
                // 0.15sp) y por encima el android:textViewStyle = AppTextViewStyle
                // (google_sans): Product Sans Medium
                color = colors.textColor,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 0.15.sp,
                fontFamily = AppFontFamily
            )
            if (!summary.isNullOrEmpty()) {
                Text(
                    text = summary,
                    color = colors.grayTextColor, // textColorSecondary -> grayTextColor
                    fontSize = 14.sp,
                    fontFamily = AppFontFamily,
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
                // TitleMedium (16sp, peso 500, letterSpacing 0.15sp) + AppTextViewStyle
                color = colors.textColor,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                letterSpacing = 0.15.sp,
                fontFamily = AppFontFamily
            )
            if (!summary.isNullOrEmpty()) {
                Text(
                    text = summary,
                    color = colors.grayTextColor,
                    fontSize = 14.sp,
                    fontFamily = AppFontFamily,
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
 * Réplica del android.widget.Switch del framework que usaba preference_widget_switch.xml:
 *  - track de 14dp de alto con inset de 4dp (switch_track_material):
 *      marcado = colorControlActivated (#3b65f5) al ~50% sobre base blanca;
 *      sin marcar = ~50% de android:colorForeground (textColor del tema).
 *  - thumb circular de ~28dp (switch_thumb_material):
 *      marcado = colorControlActivated; sin marcar = gris #BDBDBD (dark theme).
 *  Sin icono en el thumb y sin borde (el Switch M3 se veía totalmente distinto).
 */
@Composable
private fun FrameworkSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    val colors = QNTheme.colors
    val activated = colors.colorAccent // colorControlActivated = colorAccent del tema
    val trackColor =
        if (checked) activated.copy(alpha = 0.5f)
        else colors.textColor.copy(alpha = 0.5f)
    val thumbColor = if (checked) activated else Color(0xFFBDBDBD)

    Box(
        modifier = Modifier
            .size(width = 48.dp, height = 28.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) { onCheckedChange(!checked) },
        contentAlignment = Alignment.Center
    ) {
        // track de 14dp centrado verticalmente (48 - 2*4dp de inset = 40dp de ancho)
        Box(
            Modifier
                .size(width = 40.dp, height = 14.dp)
                .clip(RoundedCornerShape(7.dp))
                .background(trackColor)
        )
        // thumb de 28dp que viaja entre los extremos (x=0 y x=20)
        Box(
            Modifier
                .align(if (checked) Alignment.CenterEnd else Alignment.CenterStart)
                .size(28.dp)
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
