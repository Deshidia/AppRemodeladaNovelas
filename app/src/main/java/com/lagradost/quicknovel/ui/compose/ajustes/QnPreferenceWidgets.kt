package com.lagradost.quicknovel.ui.compose.ajustes

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import com.lagradost.quicknovel.mvvm.safe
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
        color = PreferenceCategoryTitleColor,
        fontSize = 14.sp, // TextAppearance.AppCompat.Body2 (peso normal, sin mayúsculas)
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .fillMaxWidth()
            // marginTop 16dp + paddingTop 8dp antes del texto y paddingBottom 8dp
            // después (preference_category_material.xml); 16dp laterales.
            .padding(start = 16.dp, end = 16.dp, top = 24.dp, bottom = 8.dp)
    )
}

/** Fila de preferencia con icono, título y resumen opcional (Preference clásica). */
@Composable
fun QnPreference(
    iconRes: Int,
    title: String,
    summary: String? = null,
    onClick: () -> Unit,
) {
    val colors = QNTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            // minHeight 48dp (listPreferredItemHeightSmall) + ripple ?selectableItemBackground
            .heightIn(min = 48.dp)
            .clickable(onClick = onClick)
            // 16dp laterales (listPreferredItemPaddingStart/End)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // image_frame del layout original: minWidth 56dp con 8dp de padding final,
        // icono en su tamaño natural (los drawables son vectores de 24dp; Discord es
        // 24x27.5dp) pegado al inicio y centrado verticalmente.
        Box(
            modifier = Modifier
                .width(56.dp)
                .padding(end = 8.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                // Los drawables originales ya son blancos (android:tint="?attr/white" o
                // fillColor blanco); el ImageView de androidx.preference no aplica ningún
                // tinte adicional, así que se respeta el attr "white" del tema (negro en
                // LightMode, blanco en el resto) en vez de iconColor.
                tint = colors.white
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
                color = colors.textColor, // textColorPrimary del tema
                fontSize = 16.sp          // textAppearanceListItem
            )
            if (!summary.isNullOrEmpty()) {
                Text(
                    text = summary,
                    color = colors.grayTextColor, // textColorSecondary -> grayTextColor
                    fontSize = 14.sp,             // textAppearanceSmall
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
            modifier = Modifier
                .width(56.dp)
                .padding(end = 8.dp),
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
                color = colors.textColor,
                fontSize = 16.sp
            )
            if (!summary.isNullOrEmpty()) {
                Text(
                    text = summary,
                    color = colors.grayTextColor,
                    fontSize = 14.sp,
                    maxLines = 10,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = toggle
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
