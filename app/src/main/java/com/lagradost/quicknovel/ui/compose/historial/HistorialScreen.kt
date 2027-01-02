package com.lagradost.quicknovel.ui.compose.historial

import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.request.transformations
import com.lagradost.quicknovel.BaseApplication.Companion.getActivity
import com.lagradost.quicknovel.CommonActivity
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.ui.LibraryCategoriesDialog
import com.lagradost.quicknovel.ui.LibraryListManager
import com.lagradost.quicknovel.ui.LibraryLockManager
import com.lagradost.quicknovel.ui.compose.AppNav
import com.lagradost.quicknovel.ui.compose.AppFontFamily
import com.lagradost.quicknovel.ui.compose.QNTheme
import com.lagradost.quicknovel.ui.compose.common.IconAction
import com.lagradost.quicknovel.ui.compose.common.LoadingLine
import com.lagradost.quicknovel.ui.history.HistoryViewModel
import com.lagradost.quicknovel.util.BlurTransformation
import com.lagradost.quicknovel.util.PosterUrlRepair
import com.lagradost.quicknovel.util.ResultCached
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

// ============================================================================
// Pantalla "Historial" (migración de HistoryFragment + HistoryAdapter a Compose).
//
// Comportamiento reproducido del original:
//  - Toolbar "Historial" (primaryGrayBackground) con menú "Borrar historial"
//    que abre el mismo diálogo de confirmación legacy (viewModel.deleteAllAlert).
//  - Lista compacta (history_result_compact.xml): portada 67.5dp, título y
//    "N Chapters" (currentTotalChapters del ResultCached), 1 columna en
//    vertical y 2 en horizontal (igual que fixLayout del fragment).
//  - Acciones de la fila: guardar en biblioteca (diálogo legacy
//    LibraryCategoriesDialog), borrar del historial (viewModel.deleteAlert) y
//    reproducir (viewModel.stream). Click en la portada abre la ficha
//    (routeResultado, como viewModel.open -> loadResult) y pulsación larga
//    muestra la vista previa legacy (viewModel.showMetadata).
//  - Censura de categorías protegidas con huella (LibraryLockManager): nombre
//    oculto, portada DESFOCADA (setImage censored -> BlurTransformation) y velo
//    sobre ella; las acciones piden desbloquear.
//  - Estado vacío (monke_eating + nothing_read_recently) y FAB "Abrir enlace"
//    (prefill del portapapeles + viewModel.openLink).
//  - onResume/onPause: recargar el historial y bloquear/desbloquear las
//    categorías según se entra o sale de la pantalla.
// ============================================================================

/** Color del velo de censura (library_censor_scrim en colors.xml). */
private val CensorScrim = Color(0x99000000)

/** Desenfoque de censura, mismos valores que setImage(..., censored = true) en UIHelper. */
private const val CensorBlurRadius = 6
private const val CensorBlurScale = 0.125f

/**
 * Fuente de los textos del layout original: los TextView usan AppTextViewStyle
 * (android:textViewStyle del tema), que aplica @font/google_sans (Product Sans).
 * En Compose la tipografía por defecto es Roboto, así que hay que aplicarla a mano.
 */
private val ProductSansFontFamily = FontFamily(
    Font(R.font.productsans_regular, FontWeight.Normal),
    Font(R.font.productsans_medium, FontWeight.Medium),
    Font(R.font.productsans_bold, FontWeight.Bold)
)

@Composable
fun HistorialScreen(viewModel: HistoryViewModel = viewModel()) {
    val colors = QNTheme.colors
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    val cards by viewModel.cards.observeAsState()

    // Contador para repintar las filas cuando cambia estado fuera de Compose
    // (desbloqueo con huella o guardado en biblioteca), como notifyDataSetChanged.
    var refreshCounter by remember { mutableIntStateOf(0) }

    var menuOpen by remember { mutableStateOf(false) }
    var showOpenLinkDialog by remember { mutableStateOf(false) }

    // onResume / onPause / onBindingCreated del fragment original: se usan los eventos de
    // lifecycle de esta entrada de navegación (LocalLifecycleOwner) en lugar del Activity.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        // Al entrar en la pantalla: recargar el historial y gestionar el bloqueo
        LibraryLockManager.reloadFromStorage()
        LibraryLockManager.onLibraryEntered()
        viewModel.reload()

        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    LibraryLockManager.reloadFromStorage()
                    LibraryLockManager.onLibraryEntered()
                    viewModel.reload()
                }

                Lifecycle.Event.ON_PAUSE ->
                    LibraryLockManager.onLibraryLeft(
                        context.getActivity()?.isChangingConfigurations == true
                    )

                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            // Salir de la pantalla (cambiar de pestaña) vuelve a bloquear, como onPause
            LibraryLockManager.onLibraryLeft(false)
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.primaryBlackBackground)
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // ===== cabecera colapsable (scroll|enterAlways del toolbar original) =====
            var headerHeightPx by remember { mutableStateOf(0f) }
            var headerOffsetPx by remember { mutableStateOf(0f) }
            val enterAlways = remember {
                object : NestedScrollConnection {
                    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                        val delta = available.y
                        if (headerHeightPx <= 0f) return Offset.Zero
                        val new = (headerOffsetPx + delta).coerceIn(-headerHeightPx, 0f)
                        val consumed = new - headerOffsetPx
                        headerOffsetPx = new
                        return Offset(0f, consumed)
                    }
                }
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .layout { measurable, constraints ->
                        val p = measurable.measure(constraints)
                        headerHeightPx = p.height.toFloat()
                        val dy = headerOffsetPx.toInt().coerceAtMost(0)
                        layout(p.width, (p.height + dy).coerceAtLeast(0)) {
                            p.place(0, dy)
                        }
                    }
                    // (el place() de arriba ya aplica el offset; un graphicsLayer aquí
                    // lo duplicaba y la barra se escapaba al doble de velocidad)
            ) {
                HistoryToolbar(
                    menuOpen = menuOpen,
                    onMenuOpenChange = { menuOpen = it },
                    onClearHistory = { viewModel.deleteAllAlert() }
                )
            }

            val list = cards
            when {
                list == null -> {
                    // El fragment original no muestra nada mientras carga (solo gira
                    // el spinner de la barra): pantalla en blanco.
                    Box(Modifier.fillMaxSize())
                }

                list.isEmpty() -> HistoryEmptyState()

                else -> LazyVerticalGrid(
                    // compactView = true en el fragment: 1 columna en vertical, 2 en horizontal
                    columns = if (isLandscape) GridCells.Fixed(2) else GridCells.Fixed(1),
                    modifier = Modifier
                        .fillMaxSize()
                        .nestedScroll(enterAlways),
                    // RecyclerView original: 5dp en los bordes y 90dp abajo para el FAB
                    contentPadding = PaddingValues(
                        start = 5.dp, top = 5.dp, end = 5.dp, bottom = 90.dp
                    )
                ) {
                    items(list, key = { it.id }) { card ->
                        HistoryRow(
                            card = card,
                            viewModel = viewModel,
                            refresh = refreshCounter,
                            onRefresh = { refreshCounter++ },
                            onOpen = { c ->
                                // igual que viewModel.open(card) -> loadResult(source, apiName)
                                AppNav.navigate(AppNav.routeResultado(c.source, c.apiName))
                            }
                        )
                    }
                }
            }
        }

        // FAB "Abrir enlace" (history_open_link_fab). El widget original era un
        // ExtendedFloatingActionButton de material 1.13 sobre Theme.Material3.Dark; sus
        // métricas REALES (extraídas de la librería compilada del APK anterior) son:
        //  - minWidth 120dp (mtrl_extended_fab_min_width) y minHeight 56dp
        //    (m3_comp_extended_fab_small_container_height del estilo M3)
        //  - esquinas de 16dp (shapeAppearanceCornerLarge del estilo M3)
        //  - padding horizontal 20dp (mtrl_extended_fab_start/end_padding) con icono+texto,
        //    icono 24dp y hueco icono-texto 12dp (mtrl_extended_fab_icon_text_spacing)
        //  - texto LabelLarge 14sp + android:textStyle="bold" del XML del layout
        //  - app:backgroundTint primaryGrayBackground y app:elevation 0dp (plano)
        // Se replica a mano y NO con el ExtendedFloatingActionButton de Compose: sus
        // paddings/minSizes internos no coinciden con los del widget y lo deformaban.
        Surface(
            onClick = { showOpenLinkDialog = true },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                // android:layout_marginBottom="12dp" del XML del fragment (19b7725)
                .padding(bottom = 12.dp),
            shape = RoundedCornerShape(16.dp),
            color = colors.primaryGrayBackground,
            contentColor = colors.textColor,
            // app:elevation="0dp" del XML: FAB plano, sin sombra
            shadowElevation = 0.dp,
        ) {
            Row(
                modifier = Modifier
                    .defaultMinSize(minWidth = 120.dp, minHeight = 56.dp)
                    .padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_baseline_add_24),
                    contentDescription = stringResource(R.string.history_open_link),
                    tint = colors.textColor,
                    // mtrl_extended_fab_icon_size = 24dp
                    modifier = Modifier.size(24.dp)
                )
                // mtrl_extended_fab_icon_text_spacing = 12dp
                Spacer(Modifier.width(12.dp))
                Text(
                    text = stringResource(R.string.history_open_link),
                    color = colors.textColor,
                    // TextAppearance.Material3.LabelLarge (14sp Roboto) del estilo real +
                    // android:textStyle="bold" del XML del layout
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
    }

    if (showOpenLinkDialog) {
        OpenLinkDialog(viewModel = viewModel, onDismiss = { showOpenLinkDialog = false })
    }
}

// ----------------------------------------------------------------------------
// Toolbar (fragment_history.xml: history_toolbar + history_actionbar)
// ----------------------------------------------------------------------------

@Composable
private fun HistoryToolbar(
    menuOpen: Boolean,
    onMenuOpenChange: (Boolean) -> Unit,
    onClearHistory: () -> Unit
) {
    val colors = QNTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.primaryGrayBackground)
            .statusBarsPadding()
            // MaterialToolbar wrap_content = actionBarSize del tema M3 (64dp)
            .height(64.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = stringResource(R.string.history),
            color = colors.textColor,
            // Título del MaterialToolbar con el tema Material3: textAppearanceTitleLarge
            // (22sp, peso normal, letterSpacing 0), NO 20sp semibold.
            fontSize = 22.sp,
            lineHeight = 28.sp,
            letterSpacing = 0.sp,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 16.dp)
        )
        Box {
            IconAction(
                icon = null,
                iconRes = R.drawable.ic_baseline_more_vert_24,
                contentDescription = stringResource(R.string.clear_history),
                tint = colors.iconColor,
                onClick = { onMenuOpenChange(true) }
            )
            DropdownMenu(
                expanded = menuOpen,
                onDismissRequest = { onMenuOpenChange(false) },
                // PopupMenu del original: backgroundTint primaryBlackBackground (#111111)
                containerColor = colors.primaryBlackBackground
            ) {
                DropdownMenuItem(
                    text = {
                        Text(
                            text = stringResource(R.string.clear_history),
                            color = colors.textColor,
                            // itemTextAppearance del PopupMenu: 16sp
                            fontSize = 16.sp
                        )
                    },
                    onClick = {
                        onMenuOpenChange(false)
                        // mismo diálogo legacy de confirmación que usaba el fragment
                        onClearHistory()
                    }
                )
            }
        }
    }
}

// ----------------------------------------------------------------------------
// Fila del historial (HistoryAdapter + history_result_compact.xml)
// ----------------------------------------------------------------------------

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HistoryRow(
    card: ResultCached,
    viewModel: HistoryViewModel,
    refresh: Int,
    onRefresh: () -> Unit,
    onOpen: (ResultCached) -> Unit
) {
    val colors = QNTheme.colors
    val context = LocalContext.current
    // `refresh` se lee en composición: al desbloquear/censurar se repinta la fila
    val refreshTick = refresh

    // Censura de categorías protegidas con huella, igual que lockedListFor del adapter
    val hidden = lockedListFor(card) != null
    val savedInLibrary = viewModel.getLibraryStates(card).isNotEmpty()

    // El layout original fuerza LTR (android:layoutDirection="ltr"): la portada
    // queda a la izquierda aunque el sistema esté en RTL.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        // LinearLayout 100dp + CardView con margen 2dp, esquina roundedImageRadius (7dp)
        // y fondo boxItemBackground, sin elevación. El margen de 2dp es INTERIOR al total
        // de 100dp: la tarjeta real mide 96dp (padding antes de height invertiría el orden
        // y daría 104dp totales).
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(100.dp)
                .padding(2.dp)
                .clip(RoundedCornerShape(7.dp))
                .background(colors.boxItemBackground)
        ) {
            // Portada: CardView interno de 67.5dp con la esquina redondeada.
            // Click abre la ficha, pulsación larga muestra la vista previa (imageView).
            Box(
                modifier = Modifier
                    .width(67.5.dp)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(7.dp))
                    .borderlessCombinedClick(
                        onClick = {
                            guarded(card, onRefresh) { onOpen(card) }
                        },
                        onLongClick = {
                            guarded(card, onRefresh) { viewModel.showMetadata(card) }
                        }
                    )
            ) {
                // PosterUrlRepair repara URLs muertas de la CDN de FuckNovelpia
                HistorialPoster(
                    url = PosterUrlRepair.repair(card.poster),
                    censored = hidden,
                    modifier = Modifier.fillMaxSize()
                )
            }

            // Texto: el FrameLayout original arranca en 77.5dp (67.5 de portada + 10 de
            // margen) y el LinearLayout del texto deja 160dp a la derecha; aquí los iconos
            // ocupan 155dp en fila, así que 5dp de padding final reproducen el hueco.
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .padding(start = 10.dp, end = 15.dp),
                verticalArrangement = Arrangement.Center
            ) {
                Text(
                    text = if (hidden) {
                        stringResource(R.string.library_lock_hidden_name)
                    } else {
                        card.name
                    },
                    color = colors.textColor,
                    // TextView sin textSize -> 14sp por defecto (no bodyLarge de 16sp)
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    letterSpacing = 0.sp,
                    fontFamily = ProductSansFontFamily,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (!hidden) {
                    // "N Chapters" con el total ACTUAL (currentTotalChapters), igual que el adapter
                    Text(
                        text = "${card.currentTotalChapters} " +
                            stringResource(R.string.read_action_chapters),
                        color = colors.grayTextColor,
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                        letterSpacing = 0.sp,
                        fontFamily = ProductSansFontFamily,
                        // maxLines=3 sin ellipsize en el XML: se corta sin puntos suspensivos
                        maxLines = 3,
                        modifier = Modifier.padding(top = 1.dp)
                    )
                }
            }

            // Acciones a la derecha, como el LinearLayout de iconos: bookmark (40dp),
            // delete (60dp) y play (40dp), todos a escala 0.6 y 5dp de aire tras el play.
            Row(
                modifier = Modifier
                    .fillMaxHeight()
                    .padding(end = 10.dp)
            ) {
                HistoryRowIcon(
                    width = 40.dp,
                    iconRes = if (savedInLibrary) {
                        R.drawable.ic_baseline_bookmark_24
                    } else {
                        R.drawable.ic_baseline_bookmark_border_24
                    },
                    contentDescription = stringResource(R.string.history_save_to_library),
                    tint = colors.textColor,
                    onClick = {
                        guarded(card, onRefresh) {
                            LibraryCategoriesDialog.show(
                                context,
                                viewModel.getLibraryStates(card)
                            ) { states ->
                                viewModel.setLibraryStates(card, states)
                                onRefresh()
                            }
                        }
                    }
                )

                HistoryRowIcon(
                    width = 60.dp,
                    // android:padding="10dp" del ImageView de borrar
                    innerPadding = 10.dp,
                    iconRes = R.drawable.ic_baseline_delete_outline_24,
                    contentDescription = stringResource(R.string.delete),
                    tint = colors.textColor,
                    onClick = {
                        // Quitar del historial (viewModel.deleteAlert -> diálogo legacy)
                        guarded(card, onRefresh) { viewModel.deleteAlert(card) }
                    }
                )

                HistoryRowIcon(
                    width = 40.dp,
                    iconRes = R.drawable.ic_baseline_play_arrow_24,
                    contentDescription = stringResource(R.string.stream_read),
                    tint = colors.textColor,
                    onClick = {
                        // Reproducir (viewModel.stream -> BookDownloader2.stream)
                        guarded(card, onRefresh) { viewModel.stream(card) }
                    }
                )

                // layout_marginRight="5dp" del play dentro del LinearLayout de iconos
                Spacer(Modifier.width(5.dp))
            }
        }
    }
}

/**
 * Icono de acción de la fila: caja de [width] x alto completo con el icono centrado
 * a escala 0.6 (scaleX/scaleY del ImageView original) y ripple sin bordes
 * (selectableItemBackgroundBorderless).
 */
@Composable
private fun HistoryRowIcon(
    width: Dp,
    iconRes: Int,
    contentDescription: String,
    tint: Color,
    onClick: () -> Unit,
    innerPadding: Dp = 0.dp
) {
    Box(
        modifier = Modifier
            .width(width)
            .fillMaxHeight()
            .borderlessClick(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = contentDescription,
            tint = tint,
            // El ImageView original NO amplía el vector: fitCenter sólo reduce, y un
            // drawable que ya cabe se dibuja a su tamaño intrínseco de 24dp
            // (ImageView.configureBounds). Con el scale 0.6 del XML quedan 14.4dp.
            modifier = Modifier
                .padding(innerPadding)
                .size(14.4.dp)
        )
    }
}

/**
 * Portada de la fila: fondo boxItemBackground mientras carga, escala centerCrop
 * (ContentScale.Crop) y, si está censurada, el desenfoque fuerte de
 * setImage(..., censored = true) más el velo library_censor_scrim (censorOverlay).
 */
@Composable
private fun HistorialPoster(
    url: String?,
    censored: Boolean,
    modifier: Modifier = Modifier
) {
    val colors = QNTheme.colors
    val context = LocalContext.current
    // CardView sin cardBackgroundColor en history_result_compact.xml: fondo por defecto
    // de CardView elevada en tema oscuro (Widget.Material3.CardView.Elevated) = #1D1B20
    Box(modifier.background(Color(0xFF1D1B20))) {
        if (url != null) {
            // Las transformaciones van ANTES de build(): build() devuelve un ImageRequest
            // y la extensión transformations sólo existe en el Builder.
            val model = remember(url, censored) {
                val builder = ImageRequest.Builder(context)
                    .data(url)
                    .crossfade(200)
                if (censored) {
                    builder.transformations(
                        BlurTransformation(radius = CensorBlurRadius, scale = CensorBlurScale)
                    )
                }
                builder.build()
            }
            AsyncImage(
                model = model,
                contentDescription = stringResource(R.string.poster_open_source_descript),
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
        if (censored) {
            Box(modifier = Modifier.fillMaxSize().background(CensorScrim))
        }
    }
}

// ----------------------------------------------------------------------------
// Ripple sin bordes (selectableItemBackgroundBorderless del layout original)
// ----------------------------------------------------------------------------

@Composable
private fun Modifier.borderlessClick(onClick: () -> Unit): Modifier {
    val colors = QNTheme.colors
    val interactionSource = remember { MutableInteractionSource() }
    return this.clickable(
        interactionSource = interactionSource,
        indication = ripple(bounded = false, color = colors.textColor),
        onClick = onClick
    )
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Modifier.borderlessCombinedClick(
    onClick: () -> Unit,
    onLongClick: () -> Unit
): Modifier {
    val colors = QNTheme.colors
    val interactionSource = remember { MutableInteractionSource() }
    return this.combinedClickable(
        interactionSource = interactionSource,
        indication = ripple(bounded = false, color = colors.textColor),
        onClick = onClick,
        onLongClick = onLongClick
    )
}

// ----------------------------------------------------------------------------
// Estados
// ----------------------------------------------------------------------------

/** Estado vacío: monke_eating + "Nothing read recently" (history_nothing_holder). */
@Composable
private fun HistoryEmptyState() {
    val colors = QNTheme.colors
    // El ImageView centrado sube 12.5dp (los margins de layout_gravity center se
    // reparten a la mitad) y el TextView baja 12.5dp: separación de 25dp entre centros.
    Box(modifier = Modifier.fillMaxSize()) {
        Image(
            painter = painterResource(R.drawable.monke_eating),
            contentDescription = stringResource(R.string.monke_eating),
            // ImageView 100dp SIN escala: fitCenter no amplía, el vector se dibuja a su
            // tamaño intrínseco de 33x36dp centrado en la caja
            contentScale = ContentScale.None,
            modifier = Modifier
                .align(Alignment.Center)
                .padding(bottom = 25.dp)
                .size(100.dp)
        )
        Text(
            text = stringResource(R.string.nothing_read_recently),
            color = colors.grayTextColor,
            // TextView sin textSize -> 14sp, bold y grayTextColor
            fontSize = 14.sp,
            lineHeight = 20.sp,
            letterSpacing = 0.sp,
            fontFamily = ProductSansFontFamily,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.Center)
                .padding(top = 25.dp)
        )
    }
}

// ----------------------------------------------------------------------------
// Diálogo "Abrir enlace" (showOpenLinkDialog del fragment, en Material3)
// ----------------------------------------------------------------------------

@Composable
private fun OpenLinkDialog(
    viewModel: HistoryViewModel,
    onDismiss: () -> Unit
) {
    val colors = QNTheme.colors
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    var text by rememberSaveable { mutableStateOf("") }

    val openLink: () -> Unit = {
        if (viewModel.openLink(text)) {
            onDismiss()
        } else {
            Toast.makeText(context, R.string.history_open_link_invalid, Toast.LENGTH_SHORT).show()
        }
    }

    // Si hay un enlace http(s) en el portapapeles se rellena, igual que el fragment original
    LaunchedEffect(Unit) {
        val clip = (context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)
            ?.primaryClip?.getItemAt(0)?.text?.toString()?.trim()
        if (clip != null && (clip.startsWith("http://") || clip.startsWith("https://"))) {
            text = clip
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        // dialog__window_background del alertDialogTheme: fondo primaryBlackBackground
        // con esquinas de 10dp (no el surface por defecto de M3). El AlertDialog de
        // AppCompat ocupaba 65%/95% del ancho (windowMinWidthMajor/Minor).
        containerColor = colors.primaryBlackBackground,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth(0.95f),
        title = {
            Text(
                text = stringResource(R.string.history_open_link_title),
                // AlertDialog nativo (AlertDialog.Builder sin tema M3): título del dialog
                // de la plataforma = 20sp regular Roboto
                color = colors.textColor,
                fontFamily = FontFamily.SansSerif,
                fontSize = 20.sp,
                fontWeight = FontWeight.Normal
            )
        },
        text = {
            // EditText de una línea con el subrayado de AppCompat (FrameLayout con
            // padding 20/10/20/0), no un OutlinedTextField M3
            BasicTextField(
                value = text,
                onValueChange = { text = it },
                singleLine = true,
                // EditText con AppEditStyle (android:editTextStyle del tema):
                // google_sans (Product Sans) 14sp
                textStyle = TextStyle(
                    color = colors.textColor,
                    fontSize = 14.sp,
                    fontFamily = AppFontFamily
                ),
                cursorBrush = SolidColor(colors.colorPrimary),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    // EditText de una línea: acción por defecto DONE, que sólo cierra el teclado
                    imeAction = ImeAction.Done
                ),
                keyboardActions = KeyboardActions(onDone = {
                    // igual que el EditText original: el "hecho" del teclado no valida
                    focusManager.clearFocus()
                }),
                decorationBox = { inner ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 20.dp, top = 10.dp, end = 20.dp)
                    ) {
                        Box {
                            if (text.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.history_open_link_hint),
                                    color = colors.grayTextColor,
                                    fontSize = 14.sp,
                                    fontFamily = AppFontFamily
                                )
                            }
                            inner()
                        }
                        Spacer(Modifier.height(4.dp))
                        // Subrayado del editTextBackground de la plataforma: colorControlNormal
                        // (gris del tema), no colorPrimary azul
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(1.dp)
                                .background(colors.grayTextColor)
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            // Botones del AlertDialog nativo con Theme.AlertDialog (MDC): sin MAYÚSCULAS
            // (textAllCaps=false) y tintados con colorPrimary, 14sp Medium del framework
            TextButton(onClick = openLink) {
                Text(
                    text = stringResource(R.string.ok),
                    color = colors.colorPrimary,
                    fontFamily = FontFamily.SansSerif,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 0.089.sp
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(
                    text = stringResource(R.string.cancel),
                    color = colors.colorPrimary,
                    fontFamily = FontFamily.SansSerif,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 0.089.sp
                )
            }
        }
    )
}

// ----------------------------------------------------------------------------
// Censura (misma lógica que HistoryAdapter)
// ----------------------------------------------------------------------------

/** Primera categoría protegida aún bloqueada a la que pertenece la novela, si la hay. */
private fun lockedListFor(item: ResultCached): Int? {
    if (!LibraryLockManager.hasHiddenCategories()) return null
    return LibraryLockManager.firstLockedCategoryFor(LibraryListManager.getNovelLists(item.id))
}

/**
 * Ejecuta [action] salvo que la novela esté censurada: entonces pide la huella
 * y repinta con [onRefresh] (el estado se comprueba al pulsar, no al pintar).
 */
private fun guarded(item: ResultCached, onRefresh: () -> Unit, action: () -> Unit) {
    val listId = lockedListFor(item)
    if (listId == null) {
        action()
        return
    }
    LibraryLockManager.requestUnlock(
        CommonActivity.activity,
        listId,
        LibraryListManager.getLists().firstOrNull { it.id == listId }?.name,
    ) { onRefresh() }
}
