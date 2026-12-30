package com.lagradost.quicknovel.ui.compose.resultado

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.ripple
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalMinimumInteractiveComponentEnforcement
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.ui.compose.QNTheme
import com.lagradost.quicknovel.ui.result.ResultViewModel
import com.lagradost.quicknovel.util.ReplaceTiming
import com.lagradost.quicknovel.util.TextReplacement
import com.lagradost.quicknovel.util.UIHelper

/**
 * Pestaña "Sustituir" (TAB_REPLACE = 4): formulario para añadir/editar reglas de
 * sustitución de esta novela y su lista, con "Copiar a…" e "Importar de…" reutilizando
 * el diálogo legacy NovelPickerDialog. Portado de result_replace_holder de
 * fragment_result.xml y result_replace_item.xml.
 */

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ResultadoReplaceTab(
    viewModel: ResultViewModel,
    rules: List<TextReplacement>,
    modifier: Modifier = Modifier,
) {
    val colors = QNTheme.colors
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val view = LocalView.current

    // índice de la regla en edición (null = se está creando una nueva)
    var editingIndex by remember { mutableStateOf<Int?>(null) }
    var original by remember { mutableStateOf("") }
    var replacement by remember { mutableStateOf("") }
    var timingBefore by remember { mutableStateOf(false) }
    var originalError by remember { mutableStateOf(false) }
    var replacementError by remember { mutableStateOf(false) }

    fun resetForm() {
        editingIndex = null
        original = ""
        replacement = ""
        originalError = false
        replacementError = false
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            // result_replace_holder: paddingHorizontal 5dp sobre result_scroll_padding (10dp)
            // → 15dp por lado; paddingTop 10dp
            .padding(start = 15.dp, end = 15.dp, top = 10.dp)
    ) {
        Text(
            text = stringResource(R.string.replace_description),
            color = colors.grayTextColor,
            fontSize = 13.sp
        )

        // campo "Original" con su error (replace_original_required); el TextInputLayout
        // usa hint flotante, equivalente a label en Compose
        OutlinedTextField(
            value = original,
            onValueChange = {
                original = it
                originalError = false
                replacementError = false
            },
            singleLine = true,
            textStyle = TextStyle(color = colors.textColor),
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp),
            supportingText = if (originalError) {
                { Text(text = stringResource(R.string.replace_original_required), color = MaterialTheme.colorScheme.error) }
            } else null,
            label = { Text(stringResource(R.string.replace_original_hint)) }
        )

        // campo "Sustitución" con su error (replace_same_text); un salto de línea
        // desalinearía los párrafos al traducir, así que se cambia por un espacio
        OutlinedTextField(
            value = replacement,
            onValueChange = {
                replacement = it
                replacementError = false
            },
            singleLine = true,
            textStyle = TextStyle(color = colors.textColor),
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp),
            supportingText = if (replacementError) {
                { Text(text = stringResource(R.string.replace_same_text), color = MaterialTheme.colorScheme.error) }
            } else null,
            label = { Text(stringResource(R.string.replace_replacement_hint)) }
        )

        Text(
            text = stringResource(R.string.replace_when),
            color = colors.textColor,
            fontSize = 14.sp,
            fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
            modifier = Modifier.padding(top = 12.dp)
        )

        // RadioGroup del XML: RadioButtons con minHeight 44dp (los 48dp del touch target
        // M3 harían las filas más altas que el original)
        CompositionLocalProvider(LocalMinimumInteractiveComponentEnforcement provides false) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.height(44.dp)
            ) {
                RadioButton(
                    selected = timingBefore,
                    onClick = { timingBefore = true }
                )
                Text(
                    text = stringResource(R.string.replace_before),
                    color = colors.textColor,
                    fontSize = 14.sp,
                    modifier = Modifier.clickable { timingBefore = true }
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.height(44.dp)
            ) {
                RadioButton(
                    selected = !timingBefore,
                    onClick = { timingBefore = false }
                )
                Text(
                    text = stringResource(R.string.replace_after),
                    color = colors.textColor,
                    fontSize = 14.sp,
                    modifier = Modifier.clickable { timingBefore = false }
                )
            }
        }

        Text(
            text = stringResource(R.string.replace_timing_help),
            color = colors.grayTextColor,
            fontSize = 12.sp
        )

        // botones Cancelar (solo al editar) y Añadir/Guardar
        Row(modifier = Modifier.padding(top = 12.dp)) {
            if (editingIndex != null) {
                ResultadoSecondaryButton(
                    text = stringResource(R.string.replace_cancel),
                    onClick = {
                        resetForm()
                        UIHelper.hideKeyboard(view)
                    },
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(5.dp)) // marginEnd 5dp del XML
            }
            val isEditing = editingIndex != null
            ResultadoPrimaryButton(
                text = stringResource(if (isEditing) R.string.replace_save else R.string.replace_add),
                iconRes = if (isEditing) null else R.drawable.ic_baseline_add_24,
                onClick = {
                    val newOriginal = original
                    val newReplacement = replacement.replace('\n', ' ')
                    when {
                        newOriginal.isEmpty() -> {
                            originalError = true
                        }

                        newOriginal == newReplacement -> {
                            replacementError = true
                        }

                        else -> {
                            val timing =
                                if (timingBefore) {
                                    ReplaceTiming.BEFORE_TRANSLATION
                                } else {
                                    ReplaceTiming.AFTER_TRANSLATION
                                }
                            viewModel.saveReplacement(
                                TextReplacement(newOriginal, newReplacement, timing),
                                editingIndex
                            )
                            resetForm()
                            UIHelper.hideKeyboard(view)
                        }
                    }
                },
                modifier = Modifier.weight(1f)
            )
        }

        // separador
        Box(
            modifier = Modifier
                .padding(vertical = 14.dp)
                .fillMaxWidth()
                .height(1.dp)
                .background(colors.textColor.copy(alpha = 0.5f))
        )

        // "Copiar a…" / "Importar de…": el LinearLayout lleva marginBottom 10dp antes de
        // replace_empty. "Copiar a…" se desactiva sin reglas (no hay nada que copiar; alpha
        // 0.4 en el original), pero "Importar de…" tiene que seguir disponible: las reglas
        // se traen de OTRA novela, así que sirve precisamente cuando esta aún no tiene ninguna.
        Row(modifier = Modifier.padding(bottom = 10.dp)) {
            ResultadoSecondaryButton(
                text = stringResource(R.string.replace_copy_to),
                iconRes = R.drawable.ic_baseline_content_copy_24,
                // app:iconSize="18dp" del XML (replace_copy_to_btn)
                iconSize = 18.dp,
                enabled = rules.isNotEmpty(),
                disabledAlpha = 0.4f,
                onClick = { resultadoShowCopyReplacementsDialog(activity, viewModel) },
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(5.dp)) // marginEnd 5dp del XML
            ResultadoSecondaryButton(
                text = stringResource(R.string.replace_import_from),
                iconRes = R.drawable.ic_baseline_get_app_24,
                // app:iconSize="18dp" del XML (replace_import_btn)
                iconSize = 18.dp,
                enabled = true,
                disabledAlpha = 0.4f,
                onClick = { resultadoShowImportReplacementsDialog(activity, viewModel) },
                modifier = Modifier.weight(1f)
            )
        }

        if (rules.isEmpty()) {
            Text(
                text = stringResource(R.string.replace_empty),
                color = colors.grayTextColor,
                fontSize = 14.sp,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(10.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center
            )
        }

        // lista de reglas guardadas (result_replace_item)
        rules.forEachIndexed { index, rule ->
            val replacementText =
                rule.replacement.ifEmpty { stringResource(R.string.replace_item_empty_value) }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 6.dp)
                    .clip(RoundedCornerShape(25.dp))
                    // result_replace_item.xml usa @drawable/search_background: fondo
                    // transparente con borde de 2dp blanco al 20%
                    .background(colors.iconGrayBackground)
                    .clickable {
                        // tocar una regla la carga en el formulario para editarla
                        editingIndex = index
                        original = rule.original
                        replacement = rule.replacement
                        timingBefore = rule.timing == ReplaceTiming.BEFORE_TRANSLATION
                    }
                    .padding(start = 16.dp, top = 8.dp, end = 6.dp, bottom = 8.dp),
                verticalArrangement = androidx.compose.foundation.layout.Arrangement.Center
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${rule.original}  →  $replacementText",
                            color = colors.textColor,
                            fontSize = 15.sp
                        )
                        Text(
                            text = stringResource(
                                if (rule.timing == ReplaceTiming.BEFORE_TRANSLATION) {
                                    R.string.replace_before
                                } else {
                                    R.string.replace_after
                                }
                            ),
                            color = colors.grayTextColor,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(top = 2.dp)
                        )
                    }
                    Icon(
                        painter = painterResource(R.drawable.ic_baseline_delete_outline_24),
                        contentDescription = stringResource(R.string.replace_delete),
                        tint = colors.textColor,
                        modifier = Modifier
                            .size(40.dp)
                            .padding(8.dp)
                            .clickable {
                                val editing = editingIndex
                                if (editing == index) {
                                    resetForm()
                                } else if (editing != null && editing > index) {
                                    // al borrar una regla anterior, la que se edita sube una posición
                                    editingIndex = editing - 1
                                }
                                viewModel.deleteReplacement(index)
                            }
                    )
                }
            }
        }

        if (rules.isNotEmpty()) {
            Text(
                text = stringResource(R.string.replace_saved_note),
                color = colors.grayTextColor,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 8.dp, bottom = 16.dp)
            )
        }
    }
}
