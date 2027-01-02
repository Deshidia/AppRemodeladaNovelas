package com.lagradost.quicknovel.ui.compose.lector

import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.ripple
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.lagradost.quicknovel.CommonActivity.showToast
import com.lagradost.quicknovel.DEF_FONT_SIZE
import com.lagradost.quicknovel.DEF_HORIZONTAL_PAD
import com.lagradost.quicknovel.DEF_VERTICAL_PAD
import com.lagradost.quicknovel.GeminiThinkingLevel
import com.lagradost.quicknovel.ReadActivityViewModel
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.ui.ReadingType
import com.lagradost.quicknovel.ui.compose.QNTheme
import com.lagradost.quicknovel.util.SingleSelectionHelper.showDialog
import kotlin.math.roundToInt

/**
 * Panel inferior de ajustes del lector: sustituye al BottomSheetDialog con
 * read_bottom_settings.xml. Conserva las mismas pestañas (Ajustes, Traducción, Voz, Texto y
 * Sustituir), los mismos controles y las MISMAS claves de preferencias del ViewModel.
 *
 * Estética del original: fondo primaryBlackBackground (drawable white_card) con las
 * esquinas superiores de 15dp, sin drag handle, y las pestañas del TabLayout con el
 * indicador en píldora blanca de 30dp (indicator_background) detrás del texto.
 *
 * Única excepción: la pestaña Sustituir sigue usando el layout legacy envuelto en un
 * AndroidView, porque ReadReplaceTab trabaja directamente sobre ReadBottomSettingsBinding.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ReaderSettingsSheet(
    actions: LectorActions,
    viewModel: ReadActivityViewModel,
    onDismiss: () -> Unit,
) {
    val colors = QNTheme.colors

    // pestaña Sustituir: solo si el libro abierto tiene nombre para guardar las reglas
    val replaceNovel = remember { viewModel.replacementsNovelName() }

    // cambios de Sustituir -> reaplicar al cerrar el panel (igual que el setOnDismissListener)
    var replacementsChanged by remember { mutableStateOf(false) }

    // La vista de la pestaña Sustituir se crea la PRIMERA vez que se abre y se conserva
    // mientras el panel siga abierto. El FrameLayout legacy mantenía todas las pestañas
    // montadas y al volver a "Sustituir" seguía ahí lo que se estuviera escribiendo;
    // recreando la vista en cada cambio de pestaña (rama del `when`) se perdía el texto
    // a medias y el estado de edición de cada regla, además de re-inflar el layout.
    var replaceView by remember(replaceNovel) { mutableStateOf<View?>(null) }
    fun ensureReplaceView() {
        val novel = replaceNovel ?: return
        if (replaceView == null) {
            replaceView = actions.createReplaceTabView(novel) { replacementsChanged = true }
        }
    }

    fun closeSheet() {
        if (replacementsChanged) {
            replacementsChanged = false
            viewModel.reapplyReplacements()
        }
        onDismiss()
    }

    val tabTitles = mutableListOf(
        stringResource(R.string.read_display_settings),
        stringResource(R.string.tab_translation),
        stringResource(R.string.tts_voice),
        stringResource(R.string.read_text_size),
    )
    if (replaceNovel != null) {
        tabTitles += stringResource(R.string.replace_tab)
    }
    var tab by remember { mutableStateOf(0) }

    ModalBottomSheet(
        // BottomSheetDialog clásico: dim del 60 % de los diálogos, no el 32 % de M3
        scrimColor = Color.Black.copy(alpha = 0.6f),
        onDismissRequest = { closeSheet() },
        // el BottomSheetDialog original se podía dejar a media altura (gesto)
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false),
        containerColor = colors.primaryBlackBackground,
        // read_bottom_settings.xml: fondo white_card con esquinas superiores de 15dp
        shape = RoundedCornerShape(topStart = 15.dp, topEnd = 15.dp),
        dragHandle = null, // el BottomSheetDialog original no tenía asa de arrastre
        // el inset inferior lo aplica la navigationBarsPadding del contenido
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
        ) {
            // read_settings_tabs: TabLayout de 40dp con indicador píldora blanco centrado
            ReaderPillTabs(
                titles = tabTitles,
                selected = tab,
                onSelect = { index ->
                    // la última pestaña (Sustituir) sólo existe con novela con nombre
                    if (index == tabTitles.lastIndex && replaceNovel != null) ensureReplaceView()
                    tab = index
                },
            )

            when (tab) {
                0 -> ReaderDisplayTab(actions, viewModel)
                1 -> ReaderTranslationTab(actions, viewModel, ::closeSheet)
                2 -> ReaderVoiceTab(actions, viewModel)
                3 -> ReaderTextTab(actions, viewModel)
                else -> replaceView?.let { ReaderReplaceTabView(it) }
            }
        }
    }
}

/**
 * Las pestañas del read_settings_tabs: modo scrollable, texto 14sp sin mayúsculas y el
 * indicador (indicator_background teñido de blanco por tabIndicatorColor) dibujado como una
 * píldora de 30dp centrada detrás del texto de la pestaña activa, que pasa a
 * primaryBlackBackground (tabSelectedTextColor).
 */
@Composable
private fun ReaderPillTabs(
    titles: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
) {
    val colors = QNTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            // height 40dp + marginTop 10dp + paddingHorizontal 5dp del TabLayout
            .padding(top = 10.dp)
            .height(40.dp)
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        titles.forEachIndexed { index, title ->
            val isSelected = index == selected
            Box(
                modifier = Modifier
                    // tabMinWidth 72dp del TabLayout scrollable
                    .widthIn(min = 72.dp)
                    .height(40.dp)
                    // tabRippleColor = ?attr/textColor: flash opaco #E9EAEE sobre la pestaña
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = ripple(color = colors.textColor),
                        onClick = { onSelect(index) }
                    ),
                // El TabLayout con tabIndicatorFullWidth=true y tabIndicatorHeight=30dp +
                // tabIndicatorGravity=center pinta la pastilla blanca en TODA la pestaña
                // (≥72dp) pero con 30dp de ALTO, centrada (5dp libres arriba y abajo)
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        // fillMaxSize no sirve dentro de un scroll horizontal (ancho infinito)
                        .matchParentSize()
                        .padding(vertical = 5.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(if (isSelected) colors.white else Color.Transparent),
                )
                Text(
                    text = title,
                    fontSize = 14.sp,
                    maxLines = 1,
                    color = if (isSelected) colors.primaryBlackBackground else colors.textColor,
                    // tabPaddingStart/End 16dp del TabLayout: el ancho de la pestaña (y de
                    // la pastilla) crece con el texto, min 72dp
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Tab 0: Ajustes (tab_settings_container)
// ---------------------------------------------------------------------------

@Composable
private fun ReaderDisplayTab(
    actions: LectorActions,
    viewModel: ReadActivityViewModel,
) {
    val context = LocalContext.current
    val colors = QNTheme.colors

    // estado local sembrado del VM (los setters del VM avisan a su vez a los observadores)
    var scrollVol by remember { mutableStateOf(viewModel.scrollWithVolume) }
    var lockTts by remember { mutableStateOf(viewModel.ttsLock) }
    var showTime by remember { mutableStateOf(viewModel.showTime) }
    var showBattery by remember { mutableStateOf(viewModel.showBattery) }
    var bionic by remember { mutableStateOf(viewModel.bionicReading) }
    var selectable by remember { mutableStateOf(viewModel.isTextSelectable) }
    var keepScreen by remember { mutableStateOf(viewModel.screenAwake) }
    var authorNotes by remember { mutableStateOf(viewModel.authorNotes) }
    var readerType by remember { mutableStateOf(viewModel.readerType) }
    var typeMenuOpen by remember { mutableStateOf(false) }
    var typeResetOpen by remember { mutableStateOf(false) }

    val canReload = remember { viewModel.canReload() }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, bottom = 20.dp)
    ) {
        if (canReload) {
            // hard_reset_stream: MaterialButton marginTop 10dp
            Box(modifier = Modifier.padding(top = 10.dp)) {
                ReaderSettingsButton(
                    text = stringResource(R.string.reload_chapter),
                    iconRes = R.drawable.ic_baseline_autorenew_24,
                ) {
                    showToast(context.getString(R.string.reload_chapter_format).format(""))
                    viewModel.reloadChapter()
                }
            }
        }

        ReaderCheckRow(stringResource(R.string.scroll_with_volume_keys), scrollVol) {
            scrollVol = it
            viewModel.scrollWithVolume = it
        }
        ReaderCheckRow(stringResource(R.string.lock_tts), lockTts) {
            lockTts = it
            viewModel.ttsLock = it
        }
        ReaderCheckRow(stringResource(R.string.show_time), showTime) {
            showTime = it
            viewModel.showTime = it
        }
        ReaderCheckRow(stringResource(R.string.show_battery), showBattery) {
            showBattery = it
            viewModel.showBattery = it
        }
        ReaderCheckRow(stringResource(R.string.bionic_reading), bionic) {
            bionic = it
            viewModel.bionicReading = it
        }
        ReaderCheckRow(stringResource(R.string.selectable_text), selectable) {
            selectable = it
            viewModel.isTextSelectable = it
        }
        ReaderCheckRow(stringResource(R.string.keep_screen_active), keepScreen) {
            keepScreen = it
            viewModel.screenAwake = it
        }
        ReaderCheckRow(stringResource(R.string.show_authors_notes), authorNotes) {
            authorNotes = it
            viewModel.authorNotes = it
            viewModel.refreshChapters()
        }

        // etiqueta "scroll_type" que había entre los checkboxes y el botón de lectura
        Text(
            text = stringResource(R.string.scroll_type),
            color = colors.textColor,
            fontSize = 16.sp,
            modifier = Modifier.padding(top = 15.dp),
        )

        // read_reading_type: botón con icono + menú de tipos de lectura;
        // el long-press abre el popupMenu de "Reset to default" del original
        Box(modifier = Modifier.padding(top = 10.dp)) {
            ReaderSettingsButton(
                text = stringResource(readerType.stringRes),
                iconRes = R.drawable.swipe_vertical_24px,
                onClick = { typeMenuOpen = true },
                onLongClick = { typeResetOpen = true },
            )
            DropdownMenu(
                expanded = typeMenuOpen,
                onDismissRequest = { typeMenuOpen = false },
                containerColor = colors.primaryBlackBackground,
            ) {
                ReadingType.entries.forEach { entry ->
                    DropdownMenuItem(
                        leadingIcon = {
                            // popupMenu: checkmark en el item seleccionado, hueco en el resto
                            if (entry.prefValue == readerType.prefValue) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_check_24),
                                    contentDescription = null,
                                    tint = colors.textColor,
                                    modifier = Modifier.size(24.dp),
                                )
                            } else {
                                Spacer(Modifier.size(24.dp))
                            }
                        },
                        text = {
                            Text(
                                text = stringResource(entry.stringRes),
                                color = colors.textColor,
                            )
                        },
                        onClick = {
                            typeMenuOpen = false
                            readerType = entry
                            viewModel.readerType = entry
                        },
                    )
                }
            }
            ReaderResetDropdownMenu(
                expanded = typeResetOpen,
                onDismiss = { typeResetOpen = false },
                onReset = {
                    viewModel.readerType = ReadingType.DEFAULT
                    readerType = ReadingType.DEFAULT
                },
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Tab 1: Traducción (tab_translation_container)
// ---------------------------------------------------------------------------

@Composable
private fun ReaderTranslationTab(
    actions: LectorActions,
    viewModel: ReadActivityViewModel,
    closeSheet: () -> Unit,
) {
    val colors = QNTheme.colors
    val context = LocalContext.current
    val mlList = remember { ReadActivityViewModel.MLSettings.list }

    var fromLang by remember { mutableStateOf(viewModel.mlFromLanguage) }
    var toLang by remember { mutableStateOf(viewModel.mlToLanguage) }
    var useOnline by remember { mutableStateOf(viewModel.mlUseOnlineTransaltion) }
    var useDeepL by remember { mutableStateOf(viewModel.mlUseDeepLTranslation) }
    var useAi by remember { mutableStateOf(viewModel.mlUseAiTranslation) }
    var deeplKey by remember { mutableStateOf(viewModel.mlDeepLApiKey) }
    var aiKey by remember { mutableStateOf(viewModel.mlAiApiKey) }
    var aiModel by remember { mutableStateOf(viewModel.mlAiModel) }
    var aiBackupModel by remember { mutableStateOf(viewModel.mlAiBackupModel) }
    var aiPrompt by remember { mutableStateOf(viewModel.mlAiPrompt) }
    var aiMaxChars by remember { mutableStateOf(viewModel.mlAiMaxCharsPerRequest.toString()) }
    var aiMaxRpm by remember { mutableStateOf(viewModel.mlAiMaxRequestsPerMinute.toFloat()) }
    var aiThinking by remember { mutableStateOf(viewModel.mlAiThinkingLevel) }
    var aiTemperature by remember { mutableStateOf(viewModel.mlAiTemperature) }
    var aiTopP by remember { mutableStateOf(viewModel.mlAiTopP) }
    var aiTopK by remember { mutableStateOf(viewModel.mlAiTopK.toFloat()) }

    val mlSettings = remember(useOnline, useAi, useDeepL, fromLang, toLang) { viewModel.mlSettings }
    val mlTitle = if (mlSettings.isInvalid()) {
        stringResource(R.string.google_translate)
    } else {
        "${stringResource(R.string.google_translate)} " +
            "(${ReadActivityViewModel.MLSettings.fromShortToDisplay(fromLang)} -> " +
            ReadActivityViewModel.MLSettings.fromShortToDisplay(toLang) + ")"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, bottom = 20.dp)
    ) {
        Text(
            text = mlTitle,
            color = colors.textColor,
            fontSize = 16.sp,
            modifier = Modifier.padding(top = 15.dp),
        )

        // la fila original: idioma origen -> idioma destino -> Aplicar (un MaterialButton
        // de cada uno con peso 1 y el TextView toWhatLanguague entre los idiomas)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 15.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ReaderSettingsButton(
                text = ReadActivityViewModel.MLSettings.fromShortToDisplay(fromLang),
                iconRes = R.drawable.ic_baseline_menu_book_24,
                modifier = Modifier.weight(1f),
            ) {
                context.showDialog(
                    mlList.map { it.second },
                    mlList.map { it.first }.indexOf(fromLang),
                    // el diálogo de elegir el idioma ORIGEN se titulaba "Sleep" (la
                    // cadena del temporizador); el original usaba translate_from
                    context.getString(R.string.translate_from),
                    false,
                    {},
                ) { index ->
                    fromLang = mlList[index].first
                    viewModel.mlFromLanguage = fromLang
                }
            }
            Text(
                text = stringResource(R.string.toWhatLanguague),
                color = colors.textColor,
                fontSize = 16.sp,
            )
            ReaderSettingsButton(
                text = ReadActivityViewModel.MLSettings.fromShortToDisplay(toLang),
                iconRes = R.drawable.fiber_new_24px,
                modifier = Modifier.weight(1f),
            ) {
                context.showDialog(
                    mlList.map { it.second },
                    mlList.map { it.first }.indexOf(toLang),
                    // igual que el de origen: título translate_to, no "Sleep"
                    context.getString(R.string.translate_to),
                    false,
                    {},
                ) { index ->
                    toLang = mlList[index].first
                    viewModel.mlToLanguage = toLang
                }
            }
            ReaderSettingsPrimaryButton(
                text = stringResource(R.string.sort_apply),
                iconRes = R.drawable.translate_24px,
                modifier = Modifier.weight(1f),
                // long-press: fuerza una traducción AI/DeepL nueva del capítulo actual
                onClick = { actions.onApplyTranslation { closeSheet() } },
                onLongClick = { actions.onRetranslateChapter { closeSheet() } },
            )
        }

        // los tres motores son excluyentes entre sí, como en el layout antiguo. La
        // exclusividad se escribe TAMBIÉN en el ViewModel: con el layout antiguo
        // desmarcar los otros switches disparaba su listener y borraba su flag; aquí
        // sólo cambiaba el estado local, así que el ViewModel conservaba p. ej.
        // mlUseOnlineTransaltion = true mientras la pantalla mostraba sólo DeepL y la
        // traducción salía por el motor equivocado (Online > DeepL > AI).
        Box(modifier = Modifier.padding(top = 10.dp)) {
            ReaderCheckRow(stringResource(R.string.online_translate), useOnline) { checked ->
                useOnline = checked
                if (checked) {
                    useDeepL = false
                    useAi = false
                    viewModel.mlUseDeepLTranslation = false
                    viewModel.mlUseAiTranslation = false
                }
                viewModel.mlUseOnlineTransaltion = checked
            }
        }
        ReaderCheckRow(stringResource(R.string.deepl_translate), useDeepL) { checked ->
            useDeepL = checked
            if (checked) {
                useOnline = false
                useAi = false
                viewModel.mlUseOnlineTransaltion = false
                viewModel.mlUseAiTranslation = false
            }
            viewModel.mlUseDeepLTranslation = checked
        }

        if (useDeepL) {
            ReaderSettingsTextField(
                value = deeplKey,
                onValueChange = { value ->
                    deeplKey = value
                    viewModel.mlDeepLApiKey = value.trim()
                },
                label = stringResource(R.string.deepl_api_key),
                isPassword = true,
            )
            Text(
                text = stringResource(R.string.deepl_api_key_hint),
                // los hints del XML original: 12sp con alpha 0.7 sobre textColor
                color = colors.textColor.copy(alpha = 0.7f),
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 5.dp),
            )
        }

        ReaderCheckRow(stringResource(R.string.ai_translate), useAi) { checked ->
            useAi = checked
            if (checked) {
                useOnline = false
                useDeepL = false
                viewModel.mlUseOnlineTransaltion = false
                viewModel.mlUseDeepLTranslation = false
            }
            viewModel.mlUseAiTranslation = checked
        }

        ReaderSettingsTextField(
            value = aiKey,
            onValueChange = { value ->
                aiKey = value
                viewModel.mlAiApiKey = value
            },
            label = stringResource(R.string.gemini_api_key),
            isPassword = true,
        )
        ReaderSettingsTextField(
            value = aiModel,
            onValueChange = { value ->
                aiModel = value
                viewModel.mlAiModel = value
            },
            label = stringResource(R.string.gemini_model),
            isPassword = false,
        )
        ReaderSettingsTextField(
            value = aiBackupModel,
            onValueChange = { value ->
                aiBackupModel = value
                viewModel.mlAiBackupModel = value
            },
            label = stringResource(R.string.gemini_backup_model),
            isPassword = false,
        )
        Text(
            text = stringResource(R.string.gemini_backup_model_hint),
            // los hints del XML original: 12sp con alpha 0.7 sobre textColor
            color = colors.textColor.copy(alpha = 0.7f),
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 5.dp),
        )
        ReaderSettingsTextField(
            value = aiPrompt,
            onValueChange = { value ->
                aiPrompt = value
                viewModel.mlAiPrompt = value
            },
            label = stringResource(R.string.gemini_prompt),
            isPassword = false,
            // EditText original: minLines 4, maxLines 8 y el hint gemini_prompt_hint
            minLines = 4,
            maxLines = 8,
            placeholder = stringResource(R.string.gemini_prompt_hint),
        )

        Text(
            text = stringResource(R.string.ai_advanced_settings),
            color = colors.textColor,
            fontSize = 16.sp,
            modifier = Modifier.padding(top = 20.dp),
        )
        ReaderSettingsTextField(
            value = aiMaxChars,
            onValueChange = { value ->
                aiMaxChars = value
                value.toIntOrNull()?.let { if (it > 0) viewModel.mlAiMaxCharsPerRequest = it }
            },
            label = stringResource(R.string.ai_max_chars_label),
            isPassword = false,
            isNumber = true,
            // TextInputLayout con marginTop 15dp en el XML
            topPadding = 15,
        )
        Text(
            text = stringResource(R.string.ai_max_chars_hint),
            // los hints del XML original: 12sp con alpha 0.7 sobre textColor
            color = colors.textColor.copy(alpha = 0.7f),
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 5.dp),
        )
        ReaderSliderRow(
            label = stringResource(R.string.ai_max_rpm_format, aiMaxRpm.roundToInt()),
            value = aiMaxRpm,
            valueFrom = 1f,
            valueTo = 60f,
            stepSize = 1f,
            // el Slider original iba pegado a su etiqueta (sin marginTop)
            rowTopPadding = 0,
            onValueChange = { value ->
                aiMaxRpm = value
                viewModel.mlAiMaxRequestsPerMinute = value.roundToInt()
            },
        )
        Text(
            text = stringResource(R.string.ai_max_rpm_hint),
            // los hints del XML original: 12sp con alpha 0.7 sobre textColor
            color = colors.textColor.copy(alpha = 0.7f),
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 5.dp),
        )

        // nivel de "thinking" del modelo (mismo diálogo legacy): etiqueta de 16sp con
        // marginTop 15dp y el botón con marginTop 10dp e icono tune
        val thinkingList = remember { GeminiThinkingLevel.list }
        Text(
            text = stringResource(R.string.ai_thinking_level_label),
            color = colors.textColor,
            fontSize = 16.sp,
            modifier = Modifier.padding(top = 15.dp),
        )
        Box(modifier = Modifier.padding(top = 10.dp)) {
            ReaderSettingsButton(
                // fromName tolera un valor guardado que ya no exista (copia de seguridad,
                // renombre del enum) devolviendo AUTO; first {} lanzaba
                // NoSuchElementException al componer la pestaña y cerraba el lector
                text = stringResource(
                    thinkingList.first { it.first == GeminiThinkingLevel.fromName(aiThinking) }.second
                ),
                iconRes = R.drawable.ic_baseline_tune_24,
            ) {
                context.showDialog(
                    thinkingList.map { context.getString(it.second) },
                    thinkingList.map { it.first.name }.indexOf(aiThinking),
                    context.getString(R.string.ai_thinking_level_label),
                    false,
                    {},
                ) { index ->
                    aiThinking = thinkingList[index].first.name
                    viewModel.mlAiThinkingLevel = aiThinking
                }
            }
        }
        Text(
            text = stringResource(R.string.ai_thinking_hint),
            // los hints del XML original: 12sp con alpha 0.7 sobre textColor
            color = colors.textColor.copy(alpha = 0.7f),
            fontSize = 12.sp,
            modifier = Modifier.padding(top = 5.dp),
        )

        ReaderSliderRow(
            label = stringResource(R.string.ai_temperature_format, aiTemperature),
            value = aiTemperature,
            valueFrom = 0f,
            valueTo = 2f,
            stepSize = 0.05f,
            rowTopPadding = 0,
            onValueChange = { value ->
                aiTemperature = value
                viewModel.mlAiTemperature = value
            },
        )
        ReaderSliderRow(
            label = stringResource(R.string.ai_top_p_format, aiTopP),
            value = aiTopP,
            valueFrom = 0f,
            valueTo = 1f,
            stepSize = 0.01f,
            labelTopPadding = 5,
            rowTopPadding = 0,
            onValueChange = { value ->
                aiTopP = value
                viewModel.mlAiTopP = value
            },
        )
        ReaderSliderRow(
            label = stringResource(R.string.ai_top_k_format, aiTopK.roundToInt()),
            value = aiTopK,
            valueFrom = 1f,
            valueTo = 100f,
            stepSize = 1f,
            labelTopPadding = 5,
            rowTopPadding = 0,
            onValueChange = { value ->
                aiTopK = value
                viewModel.mlAiTopK = value.roundToInt()
            },
        )
    }
}

// ---------------------------------------------------------------------------
// Tab 2: Voz (tab_voice_container)
// ---------------------------------------------------------------------------

@Composable
private fun ReaderVoiceTab(
    actions: LectorActions,
    viewModel: ReadActivityViewModel,
) {
    val colors = QNTheme.colors
    var ttsSpeed by remember { mutableStateOf(viewModel.ttsSpeed) }
    var ttsPitch by remember { mutableStateOf(viewModel.ttsPitch) }
    var smoothScroll by remember { mutableStateOf(viewModel.ttsSmoothScroll) }
    var ttsScrollSpeed by remember { mutableStateOf(viewModel.ttsScrollSpeed) }
    var continuousScroll by remember { mutableStateOf(viewModel.ttsContinuousScroll) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, bottom = 20.dp)
    ) {
        // encabezado "Voz de lectura (TTS)" (read_bottom_settings.xml: tts_voice_title,
        // 16sp con marginTop 15dp) que faltaba antes de la fila de botones
        Text(
            text = stringResource(R.string.tts_voice_title),
            color = colors.textColor,
            fontSize = 16.sp,
            modifier = Modifier.padding(top = 15.dp),
        )
        // la fila original de tres botones con peso 1 (idioma, voz y temporizador);
        // el LinearLayout llevaba marginTop 15dp
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 15.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ReaderButtonWithReset(
                text = stringResource(R.string.tts_locale),
                iconRes = R.drawable.ic_baseline_language_24,
                modifier = Modifier.weight(1f),
                onAction = { actions.openTtsLocaleDialog() },
                // long-press: reset (igual que el setOnLongClickListener del layout)
                onReset = { viewModel.setTTSLanguage(null) },
            )
            ReaderButtonWithReset(
                text = stringResource(R.string.tts_voice),
                iconRes = R.drawable.ic_baseline_volume_up_24,
                modifier = Modifier.weight(1f),
                onAction = { actions.openTtsVoiceDialog() },
                onReset = { viewModel.setTTSVoice(null) },
            )
            ReaderButtonWithReset(
                text = stringResource(R.string.sleep_timer),
                iconRes = R.drawable.nights_stay_24px,
                modifier = Modifier.weight(1f),
                onAction = { actions.openSleepTimerDialog() },
            )
        }

        ReaderSliderRow(
            label = stringResource(R.string.tts_speed),
            value = ttsSpeed,
            valueFrom = 0.1f,
            valueTo = 7f,
            stepSize = 0.1f,
            slowIconRes = R.drawable.pace_24px,
            fastIconRes = R.drawable.acute_24px,
            onValueChange = { value ->
                ttsSpeed = value
                viewModel.ttsSpeed = value
            },
            onReset = {
                viewModel.ttsSpeed = 1f
                ttsSpeed = 1f
            },
        )
        ReaderSliderRow(
            label = stringResource(R.string.tts_pitch),
            value = ttsPitch,
            valueFrom = 0.1f,
            valueTo = 3f,
            stepSize = 0.1f,
            slowIconRes = R.drawable.hiking_24px,
            fastIconRes = R.drawable.directions_run_24px,
            onValueChange = { value ->
                ttsPitch = value
                viewModel.ttsPitch = value
            },
            onReset = {
                viewModel.ttsPitch = 1f
                ttsPitch = 1f
            },
        )
        Box(modifier = Modifier.padding(top = 10.dp)) {
            ReaderCheckRow(stringResource(R.string.tts_smooth_scroll), smoothScroll) {
                smoothScroll = it
                viewModel.ttsSmoothScroll = it
            }
        }
        ReaderSliderRow(
            label = stringResource(R.string.tts_scroll_speed_format, ttsScrollSpeed),
            value = ttsScrollSpeed,
            valueFrom = 0.25f,
            valueTo = 3f,
            stepSize = 0.25f,
            slowIconRes = R.drawable.hiking_24px,
            fastIconRes = R.drawable.directions_run_24px,
            labelTopPadding = 10,
            onValueChange = { value ->
                ttsScrollSpeed = value
                viewModel.ttsScrollSpeed = value
            },
            onReset = {
                viewModel.ttsScrollSpeed = 1f
                ttsScrollSpeed = 1f
            },
        )
        Box(modifier = Modifier.padding(top = 10.dp)) {
            ReaderCheckRow(stringResource(R.string.tts_continuous_scroll), continuousScroll) {
                continuousScroll = it
                viewModel.ttsContinuousScroll = it
                actions.setContinuousScroll(it)
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Tab 3: Texto (tab_text_container)
// ---------------------------------------------------------------------------

@Composable
private fun ReaderTextTab(
    actions: LectorActions,
    viewModel: ReadActivityViewModel,
) {
    val colors = QNTheme.colors
    val context = LocalContext.current

    var fontSize by remember { mutableStateOf(viewModel.textSize.toFloat()) }
    var padHorizontal by remember { mutableStateOf(viewModel.paddingHorizontal.toFloat()) }
    var padVertical by remember { mutableStateOf(viewModel.paddingVertical.toFloat()) }
    var paragraphSpacing by remember { mutableStateOf(viewModel.textVerticalPadding) }
    var textFont by remember { mutableStateOf(viewModel.textFont) }

    // colores de lectura: el estado vivo del VM re-pinta los círculos (como updateImages())
    val background by viewModel.backgroundColorLive.observeAsState(0)
    val textColor by viewModel.textColorLive.observeAsState(0)
    val bgColors = remember { context.resources.getIntArray(R.array.readerBgColors) }
    val textColors = remember { context.resources.getIntArray(R.array.readerTextColors) }
    val matchesPreset = remember(background, textColor) {
        bgColors.zip(textColors).any { (bg, txt) -> background == bg && textColor == txt }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(start = 16.dp, end = 16.dp, bottom = 20.dp)
    ) {
        ReaderResetLabel(
            // @string/text_font: el nombre de la fuente va comentado en el original
            // (UIHelper.parseFontFileName) y nunca se mostraba
            text = stringResource(R.string.text_font),
            onReset = { viewModel.textFont = "" },
            modifier = Modifier.padding(top = 15.dp),
        )
        Box(modifier = Modifier.padding(top = 10.dp)) {
            ReaderSettingsButton(
                text = stringResource(R.string.reader_font),
                iconRes = R.drawable.ic_baseline_font_download_24,
            ) {
                actions.showFontsDialog()
            }
        }

        ReaderSliderRow(
            label = stringResource(R.string.text_size),
            value = fontSize,
            valueFrom = 10f,
            valueTo = 30f,
            stepSize = 1f,
            slowIconRes = R.drawable.smaller_font,
            fastIconRes = R.drawable.bigger_font,
            onValueChange = { value ->
                fontSize = value
                viewModel.textSize = value.roundToInt()
            },
            onReset = {
                viewModel.textSize = DEF_FONT_SIZE
                fontSize = DEF_FONT_SIZE.toFloat()
            },
        )
        ReaderSliderRow(
            label = stringResource(R.string.text_padding),
            value = padHorizontal,
            valueFrom = 0f,
            valueTo = 50f,
            stepSize = 1f,
            slowIconRes = R.drawable.format_padding_decrease_white_24dp,
            fastIconRes = R.drawable.format_padding_increase_white_24dp,
            onValueChange = { value ->
                padHorizontal = value
                viewModel.paddingHorizontal = value.roundToInt()
            },
            onReset = {
                viewModel.paddingHorizontal = DEF_HORIZONTAL_PAD
                padHorizontal = DEF_HORIZONTAL_PAD.toFloat()
            },
        )
        ReaderSliderRow(
            label = stringResource(R.string.text_padding_top),
            value = padVertical,
            valueFrom = 0f,
            valueTo = 50f,
            stepSize = 1f,
            slowIconRes = R.drawable.text_top_bottom_margin,
            fastIconRes = R.drawable.text_top_bottom_margin_expand,
            onValueChange = { value ->
                padVertical = value
                viewModel.paddingVertical = value.roundToInt()
            },
            onReset = {
                viewModel.paddingVertical = DEF_VERTICAL_PAD
                padVertical = DEF_VERTICAL_PAD.toFloat()
            },
        )
        ReaderSliderRow(
            label = stringResource(R.string.paragraph_spacing),
            value = paragraphSpacing,
            valueFrom = 0f,
            valueTo = 30f,
            stepSize = 0.5f,
            slowIconRes = R.drawable.density_small_24px,
            fastIconRes = R.drawable.density_medium_24px,
            onValueChange = { value ->
                paragraphSpacing = value
                viewModel.textVerticalPadding = value
            },
            onReset = {
                viewModel.textVerticalPadding = 7.5f
                paragraphSpacing = 7.5f
            },
        )

        Text(
            text = stringResource(R.string.read_color),
            color = colors.textColor,
            fontSize = 16.sp,
            modifier = Modifier.padding(top = 15.dp),
        )

        // círculos de color de lectura (celdas de 70dp con 10dp de margen interior) y el
        // círculo "+" para abrir el selector de color personalizado. El HorizontalScrollView
        // del XML llevaba marginTop 15dp bajo la etiqueta read_color
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 15.dp)
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.Start,
        ) {
            bgColors.zip(textColors).forEach { (bgColor, txtColor) ->
                ReaderColorCircle(
                    backgroundColor = Color(bgColor),
                    isSelected = background == bgColor && textColor == txtColor,
                    modifier = Modifier.padding(10.dp),
                ) {
                    viewModel.backgroundColor = bgColor
                    viewModel.textColor = txtColor
                }
            }
            ReaderColorCircle(
                // como updateImages() en ReadActivity2: el círculo custom se tiñe SIEMPRE
                // con #161616 (no el #141414 del drawable) cuando coincide con un preset
                backgroundColor = if (matchesPreset) Color(0xFF161616) else Color(background),
                isSelected = matchesPreset,
                isCustom = true,
                modifier = Modifier.padding(10.dp),
            ) {
                actions.openCustomColorDialog()
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Tab 4: Sustituir (tab_replace_container, envuelta en AndroidView)
// ---------------------------------------------------------------------------

@Composable
private fun ReaderReplaceTabView(view: View) {
    AndroidView(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
        // Es la MISMA vista las veces que se vuelva a la pestaña (ver replaceView). El
        // contenedor de Compose la suelta al salir de la composición, pero por si el
        // ciclo de vida la dejara enganchada a un contenedor anterior se desengancha
        // aquí: AndroidView añade la vista a un ViewGroup nuevo y chocaría si siguiera
        // teniendo padre ("The specified child already has a parent").
        factory = { _ ->
            (view.parent as? ViewGroup)?.removeView(view)
            view
        },
    )
}

/**
 * Botón "BlackButton" cuyo long-press abre el popupMenu de reset del original
 * (readLanguage/readVoice/readReadingType usaban setOnLongClickListener + popupMenu).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ReaderButtonWithReset(
    text: String,
    iconRes: Int?,
    modifier: Modifier = Modifier,
    onAction: () -> Unit,
    onReset: (() -> Unit)? = null,
) {
    var resetOpen by remember { mutableStateOf(false) }
    Box(modifier = modifier) {
        ReaderSettingsButton(
            text = text,
            iconRes = iconRes,
            onClick = onAction,
            onLongClick = onReset?.let { { resetOpen = true } },
        )
        if (onReset != null) {
            ReaderResetDropdownMenu(
                expanded = resetOpen,
                onDismiss = { resetOpen = false },
                onReset = onReset,
            )
        }
    }
}

/** Campo de texto con el estilo OutlinedBox del TextInputLayout del layout antiguo. */
@Composable
private fun ReaderSettingsTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    isPassword: Boolean,
    isNumber: Boolean = false,
    minLines: Int = 1,
    maxLines: Int = minLines,
    topPadding: Int = 5,
    placeholder: String? = null,
) {
    val colors = QNTheme.colors
    val showPassword = remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        // Borde sin foco del OutlinedBox M2 real: colorOnSurface al 38% (el M3 por defecto
        // lo pinta con outline opaco y se ve demasiado marcado). Con foco: colorPrimary 2dp.
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = colors.colorPrimary,
            unfocusedBorderColor = colors.textColor.copy(alpha = 0.38f),
        ),
        label = { Text(text = label, color = colors.grayTextColor) },
        visualTransformation =
            if (isPassword && !showPassword.value) PasswordVisualTransformation()
            else VisualTransformation.None,
        // endIconMode=password_toggle de los TextInputLayout originales (ojo DeepL/Gemini)
        trailingIcon = if (isPassword) {
            {
                androidx.compose.material3.IconButton(onClick = { showPassword.value = !showPassword.value }) {
                    androidx.compose.material3.Icon(
                        painter = androidx.compose.ui.res.painterResource(
                            if (showPassword.value) com.google.android.material.R.drawable.design_ic_visibility_off
                            else com.google.android.material.R.drawable.design_ic_visibility
                        ),
                        contentDescription = null,
                        tint = colors.grayTextColor,
                    )
                }
            }
        } else null,
        keyboardOptions = KeyboardOptions(
            keyboardType = if (isNumber) KeyboardType.Number else KeyboardType.Text,
        ),
        minLines = minLines,
        maxLines = maxLines,
        singleLine = minLines == 1 && maxLines == 1,
        placeholder = placeholder?.let { { Text(text = it, color = colors.grayTextColor) } },
        textStyle = androidx.compose.ui.text.TextStyle(
            color = colors.textColor,
            // TextInputEditText del tema: textAppearanceBodyLarge = 16sp
            fontSize = 16.sp,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = topPadding.dp),
    )
}
