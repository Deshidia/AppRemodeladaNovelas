package com.lagradost.quicknovel.ui.compose.lector

import android.content.Context
import android.graphics.Typeface
import android.view.View
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.lagradost.quicknovel.CommonActivity.showToast
import com.lagradost.quicknovel.ReadActivity2
import com.lagradost.quicknovel.ReadActivityViewModel
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.TTSHelper
import com.lagradost.quicknovel.mvvm.Resource
import com.lagradost.quicknovel.mvvm.logError
import com.lagradost.quicknovel.ui.OrientationType
import com.lagradost.quicknovel.ui.UiText
import com.lagradost.quicknovel.ui.compose.QNTheme
import com.lagradost.quicknovel.util.UIHelper

/**
 * Acciones que la UI Compose del lector necesita de ReadActivity2 (lógica legacy que se
 * conserva en la Activity). La Activity implementa esta interfaz.
 */
interface LectorActions {
    /** Cierra el lector (o lleva la biblioteca al frente si el TTS sigue activo). */
    fun exitReader()

    /** Muestra/oculta las barras del sistema (modo inmersivo de hideSystemUI/showSystemUI). */
    fun setSystemUIVisible(visible: Boolean)

    /** Infla reader_content.xml y configura el RecyclerView con el TextAdapter. */
    fun inflateReaderContent(context: Context): View

    /** Aplica a la zona legacy (reloj, batería, fondo del overlay) el estado de Compose. */
    fun updateReaderContentOverlays(
        showTime: Boolean,
        showBattery: Boolean,
        backgroundColor: Int,
        batteryText: String,
    )

    /** La píldora de búsqueda del menú de términos necesita la altura de la barra inferior. */
    fun onBottomBarHeightChanged(px: Int)

    /** Diálogo legacy de selección de capítulo (ChapterSelectDialogSearchBinding). */
    fun openChapterDialog()

    /** Diálogo legacy de fuentes (font_bottom_sheet + FontAdapter). */
    fun showFontsDialog()

    /** Diálogo legacy de color personalizado (ColorPickerDialog). */
    fun openCustomColorDialog()

    /** Diálogo de idioma/voz/temporizador del TTS (showDialog legacy + requireTTS). */
    fun openTtsLocaleDialog()
    fun openTtsVoiceDialog()
    fun openSleepTimerDialog()

    /** Arranca/para el scroll continuo del TTS al togglear el checkbox. */
    fun setContinuousScroll(enabled: Boolean)

    /** Botón "Aplicar" de traducción, con su diálogo de descarga ML si hace falta. */
    fun onApplyTranslation(onSheetClosed: () -> Unit)

    /** Long-press en "Aplicar": re-traduce el capítulo saltándose la caché. */
    fun onRetranslateChapter(onSheetClosed: () -> Unit)

    /** Crea la pestaña legacy "Sustituir" (ReadReplaceTab) para envolverla en AndroidView. */
    fun createReplaceTabView(novelName: String, onChanged: () -> Unit): View
}

/**
 * Pantalla completa del lector (ReadActivity2). Raíz de la UI migrada a Compose:
 *
 *  - la ZONA DE TEXTO se conserva legacy: AndroidView con reader_content.xml (RecyclerView +
 *    TextAdapter + renderer TTS + marcadores), tal cual estaba en read_main.xml;
 *  - toolbar superior, menú inferior, overlays de estado y panel de ajustes son Compose;
 *  - el menú lateral de términos sin traducir sigue siendo el componente legacy
 *    (UntranslatedTermsDrawer) montado sobre android.R.id.content, fuera de este árbol.
 */
@Composable
fun LectorScreen(
    activity: ReadActivity2,
    viewModel: ReadActivityViewModel,
) {
    val actions: LectorActions = activity
    val colors = QNTheme.colors
    val context = LocalContext.current

    // ------------------------------------------------------------------
    // LiveData del ViewModel -> estado Compose
    // ------------------------------------------------------------------
    val background by viewModel.backgroundColorLive.observeAsState(
        initial = ContextCompat.getColor(context, R.color.readerBackground)
    )
    val loadingStatus by viewModel.loadingStatus.observeAsState(initial = null as Resource<Boolean>?)
    val translating by viewModel.translationInProgress.observeAsState(initial = false)
    val translationStopped = viewModel.translationStopped
    val showOriginalText by viewModel.showOriginalTextLive.observeAsState(initial = false)
    val title by viewModel.title.observeAsState(initial = null as String?)
    val chapterTitle by viewModel.chapterTile.observeAsState(initial = null as UiText?)
    val chaptersTitles by viewModel.chaptersTitles.observeAsState(initial = null as List<UiText>?)
    val ttsStatus by viewModel.ttsStatus.observeAsState(initial = TTSHelper.TTSStatus.IsStopped)
    val ttsTimeRemaining by viewModel.ttsTimeRemaining.observeAsState()
    val barsVisible by viewModel.bottomVisibility.observeAsState(initial = false)
    // Color de texto actual del lector (#cccccc por defecto, configurable): el original
    // lo aplicaba también al spinner/URL/cruz de carga vía config.setArgs
    val readerTextColor by viewModel.textColorLive.observeAsState(initial = viewModel.textColor)
    // Fuente del texto de carga (loading_text): el original aplicaba config.setArgs(...,
    // CONFIG_FONT) => cachedFont de TextConfig = la fuente del lector elegida por el usuario
    // (EPUB_FONT, un .ttf de /system/fonts) o, si no hay ninguna, defaultFont = el typeface
    // de read_text, que en read_main.xml es fontFamily="serif".
    val readerFontFamily = remember(viewModel.textFont) {
        val file = if (viewModel.textFont.isBlank()) null
        else UIHelper.systemFonts.firstOrNull { it.name == viewModel.textFont }
        val tf: Typeface = file?.let { runCatching { Typeface.createFromFile(it) }.getOrNull() }
            ?: Typeface.create("serif", Typeface.NORMAL)
        FontFamily(tf)
    }
    val orientationPref by viewModel.orientationLive.observeAsState(initial = null as Int?)
    val showTimeLive by viewModel.showTimeLive.observeAsState(initial = false)
    val showBatteryLive by viewModel.showBatteryLive.observeAsState(initial = false)
    val batteryText = activity.batteryText.value

    val orientation = remember(orientationPref) { OrientationType.fromSpinner(orientationPref) }

    // visibilidad del panel de ajustes
    var settingsOpen by remember { mutableStateOf(false) }

    // ------------------------------------------------------------------
    // Efectos sobre la ventana (barras del sistema)
    // ------------------------------------------------------------------
    LaunchedEffect(barsVisible) {
        actions.setSystemUIVisible(barsVisible)
    }

    // ------------------------------------------------------------------
    // Álbum de fundido del contenido: alpha 0 -> 1 (300ms) en el primer éxito,
    // igual que el ObjectAnimator sobre read_normal_layout
    // ------------------------------------------------------------------
    val contentAlpha = remember { Animatable(0f) }
    var wasSuccess by remember { mutableStateOf(false) }
    LaunchedEffect(loadingStatus) {
        when (loadingStatus) {
            is Resource.Success -> {
                if (!wasSuccess) {
                    contentAlpha.snapTo(0.01f)
                    contentAlpha.animateTo(1f, tween(durationMillis = 300))
                } else {
                    contentAlpha.snapTo(1f)
                }
                wasSuccess = true
            }

            else -> {
                // cargando / fallando / aún nada: el contenido queda oculto (era GONE)
                wasSuccess = false
                contentAlpha.snapTo(0f)
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(background))
    ) {
        // ---------- ZONA DE TEXTO (legacy, reader_content.xml + TextAdapter) ----------
        // Con el menu visible el original llamaba a setDecorFitsSystemWindows(true):
        // el texto, la franja de reloj/bateria y los overlays quedaban INSETADOS sobre
        // AMBAS barras del sistema (status bar arriba, navegacion abajo). En inmersivo
        // no hay inset.
        val bottomBarInset =
            if (barsVisible) WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            else 0.dp
        val topBarInset =
            if (barsVisible) WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
            else 0.dp
        ReaderContentArea(
            actions = actions,
            modifier = Modifier
                .fillMaxSize()
                .align(Alignment.Center)
                .padding(top = topBarInset, bottom = bottomBarInset),
            alpha = contentAlpha.value,
            showTime = showTimeLive,
            showBattery = showBatteryLive,
            backgroundColor = background,
            batteryText = batteryText,
        )

        // ---------- Overlays de estado (cargando / error / detener traducción) ----------
        // read_loading/read_fail vivían DENTRO del contenedor insetado del
        // RecyclerView: con los menús visibles se centran en la misma zona que el
        // contenido (padding arriba y abajo), no solo bajo la status bar
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = topBarInset, bottom = bottomBarInset)
        ) {
            ReaderStateOverlays(
                loadingStatus = loadingStatus,
                translating = translating,
                translationStopped = translationStopped,
                readerTextColor = readerTextColor,
                readerFontFamily = readerFontFamily,
                onStopTranslation = {
                    viewModel.stopTranslation()
                    showToast(R.string.translation_stopped)
                },
            )
        }

        // ---------- Barra superior (toolbar) ----------
        // En el original read_normal_layout (toolbar + menú) pasaba a GONE durante una
        // carga/fallo: solo se ve el spinner.
        ReaderTopBar(
            visible = barsVisible && loadingStatus is Resource.Success,
            title = title,
            subtitle = chapterTitle?.asString(context),
            showOriginalText = showOriginalText,
            onBack = { actions.exitReader() },
            onToggleOriginalText = { viewModel.toggleShowOriginalText() },
            onToggleVisibility = { viewModel.switchVisibility() },
            onCopyChapter = { viewModel.copyChapterToClipboard(viewModel.currentIndex) },
            modifier = Modifier.align(Alignment.TopCenter),
        )

        // ---------- Menú inferior (capítulos, TTS, ajustes) ----------
        ReaderBottomBar(
            visible = barsVisible && loadingStatus is Resource.Success,
            ttsStatus = ttsStatus,
            ttsTimeRemaining = ttsTimeRemaining,
            orientation = orientation,
            onSizeChanged = { actions.onBottomBarHeightChanged(it) },
            onPrevChapter = { viewModel.prevChapter() },
            onNextChapter = { viewModel.nextChapter() },
            onRotate = { viewModel.orientation = it },
            onStartTts = { viewModel.startTTS() },
            onOpenChapters = {
                // el listener antiguo solo se registraba cuando ya había títulos
                if (!chaptersTitles.isNullOrEmpty()) {
                    actions.openChapterDialog()
                }
            },
            onOpenSettings = { settingsOpen = true },
            onTtsBack = { viewModel.backwardsTTS() },
            onTtsStop = { viewModel.stopTTS() },
            onTtsPausePlay = { viewModel.pausePlayTTS() },
            onTtsForward = { viewModel.forwardsTTS() },
            modifier = Modifier.align(Alignment.BottomCenter),
        )
    }

    // ---------- Panel de ajustes (ModalBottomSheet) ----------
    if (settingsOpen) {
        ReaderSettingsSheet(
            actions = actions,
            viewModel = viewModel,
            onDismiss = { settingsOpen = false },
        )
    }
}

/**
 * El área de texto del capítulo dentro de un AndroidView: infla reader_content.xml (que
 * conserva el RecyclerView, sus marcadores y el overlay de reloj/batería) una única vez y
 * sincroniza con Compose solo los estados visuales que vivían en el XML antiguo.
 */
@Composable
private fun ReaderContentArea(
    actions: LectorActions,
    modifier: Modifier = Modifier,
    alpha: Float,
    showTime: Boolean,
    showBattery: Boolean,
    backgroundColor: Int,
    batteryText: String,
) {
    AndroidView(
        modifier = modifier.graphicsLayer { this.alpha = alpha },
        // El factory infla el reader_content.xml legacy (RecyclerView + TextAdapter +
        // overlay de reloj/bateria). Si algo de esa inflacion falla, NO debe tirar la
        // actividad entera: se deja un contenedor vacio y el error queda en el log.
        factory = { ctx ->
            runCatching { actions.inflateReaderContent(ctx) }
                .onFailure { logError(it) }
                .getOrElse { android.widget.FrameLayout(ctx) }
        },
        update = { _ ->
            actions.updateReaderContentOverlays(showTime, showBattery, backgroundColor, batteryText)
        },
    )
}
