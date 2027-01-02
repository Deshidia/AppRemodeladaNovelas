package com.lagradost.quicknovel.ui.compose.biblioteca

import android.content.res.Configuration
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.ripple
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.request.transformations
import com.lagradost.quicknovel.BaseApplication.Companion.getKey
import com.lagradost.quicknovel.BookDownloader2
import com.lagradost.quicknovel.BookDownloader2Helper.IMPORT_SOURCE_PDF
import com.lagradost.quicknovel.DOWNLOAD_EPUB_SIZE
import com.lagradost.quicknovel.DownloadState
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.ui.LibraryLockManager
import com.lagradost.quicknovel.ui.UiImage
import com.lagradost.quicknovel.ui.compose.AppNav
import com.lagradost.quicknovel.ui.compose.QNTheme
import com.lagradost.quicknovel.ui.download.DownloadFragment
import com.lagradost.quicknovel.ui.download.DownloadViewModel
import com.lagradost.quicknovel.ui.download.Page
import com.lagradost.quicknovel.util.BlurTransformation
import com.lagradost.quicknovel.util.ResultCached
import com.lagradost.quicknovel.util.UIHelper.hideKeyboard

// ============================================================================
// Tarjetas de la biblioteca (reemplazo Compose de AnyAdapter):
//   - download_result_grid.xml  -> DownloadGridCard / ResultGridCard / ImportFooter(grid)
//   - download_result_compact.xml -> DownloadCompactCard
//   - history_result_compact.xml -> ResultCompactCard
//   - download_import.xml / download_import_card.xml -> ImportFooter
// Incluye censura de categorías protegidas (portada desenfocada + velo) y el
// contorno/distintivo del modo selección (Aniyomi).
// ============================================================================

/** Velo de censura sobre la portada (equivalente a @color/library_censor_scrim). */
private val LibraryCensorScrim = Color(0x99000000.toInt())

/** Fondo del contador de capítulos (equivalente a download_chapterprogress_bg). */
private val ChapterProgressBg = Color(0x80000000.toInt())

/**
 * Interlineado de los TÍTULOS de novela de la biblioteca (y sólo de los títulos):
 * los TextView imageText de download_result_grid.xml / download_result_compact.xml llevan
 * el fontPadding por defecto de Android (includeFontPadding=true), mientras que Compose
 * 1.8 lo apaga y las líneas de un título de 2 quedan MÁS JUNTAS que en la app original.
 * Este estilo sólo se aplica a esos Text; el resto de la app usa la tipografía normal.
 */
internal val LibraryTitleFontPaddingStyle = TextStyle(
    platformStyle = PlatformTextStyle(includeFontPadding = true)
)

/** Atenuado de la portada seleccionada (Aniyomi GRID_SELECTED_COVER_ALPHA). */
private const val SelectedCoverAlpha = 0.76f

/** Portada atenuada mientras un PDF importado se está descargando (AnyAdapter). */
private const val PdfDownloadingAlpha = 0.6f

/** Desenfoque de censura: mismos valores que UIHelper.CENSOR_BLUR_*. */
private const val CensorBlurRadius = 6
private const val CensorBlurScale = 0.125f

/** Un tap sobre una novela censurada pide la huella antes de revelar nada (AnyAdapter). */
internal fun unlockHiddenItem(viewModel: DownloadViewModel, item: Any) {
    LibraryLockManager.requestUnlock(
        com.lagradost.quicknovel.CommonActivity.activity,
        viewModel.hiddenLockedListFor(item),
        viewModel.lockedListName(item),
    ) {
        viewModel.bumpLockState()
    }
}

/** Long-press (Aniyomi, onToggleRangeSelection): entra en el modo selección marcando. */
internal fun onItemLongClick(view: android.view.View, viewModel: DownloadViewModel, item: Any): Boolean {
    view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
    hideKeyboard(view)
    viewModel.toggleRangeSelection(item)
    return true
}

/**
 * Id estable de un item (el mismo esquema de AnyAdapter: el tipo en los bits altos y el id
 * de la novela en los bajos) para que LazyVerticalGrid reconcilie sin reciclar de más.
 */
internal fun stableIdOf(item: Any): Long = when (item) {
    is ResultCached -> (1L shl 32) or (item.id.toLong() and 0xFFFF_FFFFL)
    is DownloadFragment.DownloadDataLoaded -> (2L shl 32) or (item.id.toLong() and 0xFFFF_FFFFL)
    else -> -1L
}

/**
 * Una página del pager (ViewpagerAdapter): LazyVerticalGrid con el mismo reparto de
 * columnas que AutofitRecyclerView (compacto: 1/2 columnas; grid: 3/6 columnas).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun BibliotecaPage(
    page: Page,
    pageIndex: Int,
    compact: Boolean,
    viewModel: DownloadViewModel,
    selection: Set<DownloadViewModel.LibrarySelectionKey>,
    lockVersion: Int,
    refreshTick: Int,
    onScrollDirection: (Boolean) -> Unit,
) {
    val orientation = LocalConfiguration.current.orientation
    val span = if (orientation == Configuration.ORIENTATION_LANDSCAPE) {
        if (compact) 2 else 6
    } else {
        if (compact) 1 else 3
    }
    val gridState = rememberLazyGridState()

    // Altura de portada del original: itemWidth = ancho COMPLETO del recycler / span
    // (incluida su parte del padding), height = itemWidth / 0.68 (AnyAdapter). Con el
    // aspectRatio sobre la celda recortada quedaban ~20dp más bajas.
    val coverHeight =
        (LocalConfiguration.current.screenWidthDp.dp / span) / 0.68f

    // Equivalente al OnScrollListener del ViewpagerAdapter: el FAB se encoge al bajar y
    // se estira al subir.
    LaunchedEffect(gridState) {
        var previous = gridState.firstVisibleItemIndex
        snapshotFlow { gridState.firstVisibleItemIndex }.collect { index ->
            if (index != previous) {
                onScrollDirection(index > previous)
                previous = index
            }
        }
    }

    LazyVerticalGrid(
        columns = GridCells.Fixed(span),
        state = gridState,
        modifier = Modifier.fillMaxSize(),
        // Padding del RecyclerView (viewpager_page.xml: 5dp arriba/lados, 72dp abajo) más
        // el margen de 2dp de cada tarjeta.
        contentPadding = PaddingValues(start = 7.dp, top = 7.dp, end = 7.dp, bottom = 74.dp),
        // Margen de las tarjetas: 2dp por lado (4dp entre tarjetas); en grid el ritmo
        // vertical del original es title paddingBottom 5 + margen 2 del item + margen 2
        // del siguiente = 9dp texto→portada siguiente, así que 4dp también aquí.
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        // CLAVE ÚNICA CON ÍNDICE: el mismo esquema de AnyAdapter (tipo + id) pero con el
        // índice en los bits altos para que una lista con elementos de id repetido o de
        // tipo desconocido (clave -1) nunca lance «Key was already used».
        itemsIndexed(page.items, key = { index, item ->
            (index.toLong() shl 40) or (stableIdOf(item) and 0xFF_FFFF_FFFFL)
        }) { _, item ->
            BibliotecaItem(
                item = item,
                compact = compact,
                coverHeight = coverHeight,
                viewModel = viewModel,
                selection = selection,
                lockVersion = lockVersion,
                refreshTick = refreshTick,
            )
        }
        // El footer de importación sólo está en la pestaña de descargas (footers = 1).
        if (pageIndex == 0) {
            item(key = "biblioteca_import_footer") {
                ImportFooter(compact, coverHeight) { viewModel.importEpub() }
            }
        }
    }
}

/**
 * Dispatcher de tarjetas: elige layout según tipo de item y vista compacta/grid, tal y
 * como hacía AnyAdapter.onCreateCustomContent.
 */
@Composable
internal fun BibliotecaItem(
    item: Any,
    compact: Boolean,
    coverHeight: Dp,
    viewModel: DownloadViewModel,
    selection: Set<DownloadViewModel.LibrarySelectionKey>,
    lockVersion: Int,
    refreshTick: Int,
) {
    // lockVersion sólo invalida la composición: el estado de censura se consulta aquí,
    // igual que AnyAdapter lo consultaba en cada bind (notifyCensorshipChanged).
    val hidden = remember(item, lockVersion) { viewModel.isItemHidden(item) }
    val selected = viewModel.selectionKeyOf(item)?.let { it in selection } == true
    when (item) {
        is DownloadFragment.DownloadDataLoaded ->
            if (compact) {
                DownloadCompactCard(item, hidden, selected, viewModel, refreshTick)
            } else {
                DownloadGridCard(item, hidden, selected, viewModel, refreshTick, coverHeight)
            }

        is ResultCached ->
            if (compact) {
                ResultCompactCard(item, hidden, selected, viewModel, refreshTick)
            } else {
                ResultGridCard(item, hidden, selected, viewModel, refreshTick, coverHeight)
            }
    }
}

/**
 * Portada de tarjeta: envuelve AsyncImage (Coil3) con el desenfoque de censura y el velo
 * cuando la novela pertenece a una categoría protegida aún bloqueada. Equivale a
 * UIHelper.setImage(image, censored = hidden) + censorOverlay del layout.
 */
@Composable
internal fun BibliotecaPoster(image: UiImage?, censored: Boolean, modifier: Modifier = Modifier) {
    val colors = QNTheme.colors
    val context = LocalContext.current
    // Sin fondo propio: el CardView que la envuelve (primaryGrayBackground en la parrilla
    // de descargas, boxItemBackground en la lista compacta) es el placeholder real.
    Box(modifier) {
        when (image) {
            is UiImage.Image -> {
                val model = remember(image.url, censored) {
                    // Las transformaciones van ANTES de build(): build() devuelve un
                    // ImageRequest y la extensión transformations sólo existe en el Builder.
                    val builder = ImageRequest.Builder(context)
                        .data(image.url)
                        .crossfade(200) // crossfade(200) del ImageLoader original
                    if (censored) {
                        builder.transformations(
                            BlurTransformation(radius = CensorBlurRadius, scale = CensorBlurScale)
                        )
                    }
                    builder.build()
                }
                AsyncImage(
                    model = model,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            is UiImage.Bitmap -> {
                val model = remember(image.bitmap, censored) {
                    val builder = ImageRequest.Builder(context)
                        .data(image.bitmap)
                    if (censored) {
                        builder.transformations(
                            BlurTransformation(radius = CensorBlurRadius, scale = CensorBlurScale)
                        )
                    }
                    builder.build()
                }
                AsyncImage(
                    model = model,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            is UiImage.Drawable -> {
                Icon(
                    painterResource(image.resId),
                    contentDescription = null,
                    tint = colors.grayTextColor,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            null -> Unit
        }
        if (censored) {
            Box(Modifier.matchParentSize().background(LibraryCensorScrim))
        }
    }
}

/** Contorno + distintivo de check de una tarjeta seleccionada (Aniyomi). */
@Composable
private fun BoxScope.SelectionOverlay() {
    val colors = QNTheme.colors
    Box(
        Modifier
            .matchParentSize()
            .border(androidx.compose.foundation.BorderStroke(2.5.dp, colors.colorAccent), RoundedCornerShape(7.dp))
    )
    Box(
        Modifier
            .align(Alignment.TopEnd)
            .padding(4.dp)
            .size(22.dp)
            .clip(CircleShape)
            .background(colors.colorAccent),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painterResource(R.drawable.ic_baseline_check_24),
            contentDescription = stringResource(R.string.select_chapter),
            tint = Color.White,
            modifier = Modifier.size(14.dp),
        )
    }
}

/** Barra de progreso determinada (progressTint y fondo = colorPrimary, como el layout). */
@Composable
private fun DeterminateBar(fraction: Float, modifier: Modifier = Modifier) {
    val colors = QNTheme.colors
    Box(modifier, contentAlignment = Alignment.CenterStart) {
        Box(Modifier.fillMaxSize().background(colors.colorPrimary))
        Box(
            Modifier
                .fillMaxHeight()
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .background(colors.colorPrimary)
        )
    }
}

/** Barra indeterminada (reemplazo del ContentLoadingProgressBar en modo indeterminado):
 *  el framework sólo dibuja el segmento deslizante tintado colorPrimary, SIN pista
 *  detrás (progressBackgroundTint no llega a verse en indeterminado). */
@Composable
private fun IndeterminateBar(modifier: Modifier = Modifier) {
    val colors = QNTheme.colors
    val transition = rememberInfiniteTransition(label = "indeterminate")
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            // ciclo del indeterminado del framework ≈1000ms
            animation = tween(1000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "indeterminateProgress",
    )
    BoxWithConstraints(modifier) {
        val barWidth = maxWidth * 0.35f
        Box(
            Modifier
                .fillMaxHeight()
                .width(barWidth)
                .offset(x = (maxWidth + barWidth) * progress - barWidth)
                .background(colors.colorPrimary)
        )
    }
}

/** Drawable del botón de estado de descarga (igual que AnyAdapter.setImageResource).
 *  IsPending devuelve null: en su lugar se dibuja el spinner (download_update_loading). */
private fun downloadStateIconRes(state: DownloadState): Int? = when (state) {
    DownloadState.IsDownloading -> R.drawable.ic_baseline_pause_24
    DownloadState.IsPaused -> R.drawable.netflix_play
    DownloadState.IsStopped -> R.drawable.ic_baseline_autorenew_24
    DownloadState.IsFailed -> R.drawable.ic_baseline_autorenew_24
    DownloadState.IsDone -> R.drawable.ic_baseline_check_24
    DownloadState.IsPending -> null // nunca se dibuja: spinner en su lugar
    DownloadState.Nothing -> R.drawable.ic_baseline_autorenew_24
}

private fun downloadStateDescription(state: DownloadState) = when (state) {
    DownloadState.IsDone -> "Done"
    DownloadState.IsDownloading -> "Pause"
    DownloadState.IsPaused -> "Resume"
    DownloadState.IsFailed -> "Re-Download"
    DownloadState.IsStopped -> "Update"
    DownloadState.IsPending -> "Pending"
    DownloadState.Nothing -> "Update"
}

private fun downloadStateClick(state: DownloadState, item: DownloadFragment.DownloadDataLoaded, viewModel: DownloadViewModel) {
    when (state) {
        DownloadState.IsDownloading -> viewModel.pause(item)
        DownloadState.IsPaused -> viewModel.resume(item)
        DownloadState.IsPending -> Unit
        else -> viewModel.refreshCard(item) // esto también reanuda el pdf importado
    }
}

/** Capítulos nuevos "+N" desde el último epub generado (igual que AnyAdapter). */
@Composable
private fun rememberNewChapters(item: DownloadFragment.DownloadDataLoaded, refreshTick: Int): Long {
    val epubSize = remember(item.id, refreshTick) {
        getKey<Int>(DOWNLOAD_EPUB_SIZE, item.id.toString()) ?: 0
    }
    return item.downloadedCount - epubSize
}

/**
 * Tarjeta GRID de una novela descargada (download_result_grid.xml): portada con proporción
 * de libro, botón continuar, spinner mientras espera y badge "+N". El tap abre el lector.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DownloadGridCard(
    item: DownloadFragment.DownloadDataLoaded,
    hidden: Boolean,
    selected: Boolean,
    viewModel: DownloadViewModel,
    refreshTick: Int,
    coverHeight: Dp,
) {
    val colors = QNTheme.colors
    val context = LocalContext.current
    val view = LocalView.current

    val showDownloadLoading = item.state == DownloadState.IsPending
    val isPdfDownloading =
        item.apiName == IMPORT_SOURCE_PDF && item.downloadedTotal != item.downloadedCount
    val newChapters = rememberNewChapters(item, refreshTick)
    val coverAlpha = when {
        selected -> SelectedCoverAlpha
        isPdfDownloading -> PdfDownloadingAlpha
        else -> 1f
    }

    Column(Modifier.fillMaxWidth()) {
        Box(
            Modifier
                .fillMaxWidth()
                // coverHeight = itemWidth / 0.68 con el ancho COMPLETO del recycler
                .height(coverHeight)
                .clip(RoundedCornerShape(7.dp))
                .background(colors.primaryGrayBackground)
                .combinedClickable(
                    interactionSource = remember { MutableInteractionSource() },
                    // foreground=?android:attr/selectableItemBackgroundBorderless del CardView:
                    // ripple circular SIN recorte (desborda las esquinas de 7dp)
                    indication = ripple(bounded = false, color = colors.textColor),
                    onClick = {
                        when {
                            hidden -> unlockHiddenItem(viewModel, item)
                            viewModel.hasSelection -> viewModel.toggleSelection(item)
                            else -> {
                                if (item.apiName == IMPORT_SOURCE_PDF &&
                                    item.downloadedCount < item.downloadedTotal
                                ) {
                                    BookDownloader2.preloadPartialImportedPdf(item, context)
                                    if (item.state != DownloadState.IsDownloading &&
                                        item.state != DownloadState.IsPaused
                                    ) {
                                        viewModel.refreshCard(item)
                                    }
                                }
                                viewModel.readEpub(item)
                            }
                        }
                    },
                    onLongClick = { onItemLongClick(view, viewModel, item) },
                )
        ) {
            BibliotecaPoster(
                image = item.image,
                censored = hidden,
                modifier = Modifier.fillMaxSize().alpha(coverAlpha),
            )

            if (newChapters > 0 && !showDownloadLoading && !item.isImported && !hidden) {
                Text(
                    // imageTextMore: fondo download_add_bg y texto @color/textColor LITERAL
                    // (a diferencia del compacto, que usa ?attr/colorPrimary)
                    text = "+$newChapters ",
                    color = Color(0xFFE9EAEE),
                    fontSize = 14.sp,
                    fontFamily = AppFontFamily,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(5.dp)
                        .alpha(0.8f)
                        .clip(RoundedCornerShape(7.dp))
                        .background(colors.primaryBlackBackground)
                        .padding(3.dp),
                )
            }

            if (showDownloadLoading || isPdfDownloading) {
                // download_update_loading: spinner blanco de 25dp sobre download_add_bg
                // (fondo primaryBlackBackground redondeado) con padding 3dp.
                Box(
                    Modifier
                        .align(Alignment.TopStart)
                        .padding(5.dp)
                        .size(25.dp)
                        .clip(RoundedCornerShape(7.dp))
                        .background(colors.primaryBlackBackground)
                        .padding(3.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(19.dp),
                        color = Color.White,
                        strokeWidth = 2.5.dp,
                    )
                }
            }

            if (item.generating) {
                IndeterminateBar(
                    // marginBottom -7dp del layout: sobresale 7dp por debajo y la CardView
                    // recorta la parte que sobra.
                    Modifier
                        .align(Alignment.BottomCenter)
                        .offset(y = 7.dp)
                        .fillMaxWidth()
                        .height(15.dp),
                )
            }

            if (!hidden) {
                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .padding(5.dp)
                        .alpha(0.8f)
                        .size(32.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(colors.colorPrimary)
                        // resume_button_bg: ripple blanco al 20% (@color/whiteRipple) sobre
                        // colorPrimary, acotado al botón
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = ripple(color = Color(0x33FFFFFF)),
                        ) { viewModel.readEpub(item) },
                    contentAlignment = Alignment.Center,
                ) {
                    // resumeReading: ImageView 32dp con padding 6dp y SIN scaleType ->
                    // fitCenter: el vector de 24dp se dibuja en la caja de contenido (20dp)
                    Icon(
                        painterResource(R.drawable.ic_baseline_play_arrow_24),
                        contentDescription = stringResource(R.string.stream_read),
                        tint = Color.White,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            if (selected) {
                SelectionOverlay()
            }
        }

        Text(
            text = if (hidden) {
                stringResource(R.string.library_lock_hidden_name)
            } else {
                item.name
            },
            color = colors.textColor,
            fontSize = 13.sp,
            fontFamily = AppFontFamily,
            // includeFontPadding del TextView original (sólo títulos de biblioteca)
            style = LibraryTitleFontPaddingStyle,
            textAlign = TextAlign.Center,
            maxLines = 2,
            minLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                // CardView marginBottom 2dp + title paddingTop 5dp = 7dp de hueco
                .padding(start = 5.dp, top = 7.dp, end = 5.dp, bottom = 5.dp),
        )
    }
}

/**
 * Tarjeta GRID de una novela de las listas (download_result_grid.xml con ResultCached):
 * sin controles de descarga, con contador de lectura y botón de streaming.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ResultGridCard(
    item: ResultCached,
    hidden: Boolean,
    selected: Boolean,
    viewModel: DownloadViewModel,
    refreshTick: Int,
    coverHeight: Dp,
) {
    val colors = QNTheme.colors
    val view = LocalView.current

    // Estos getters leen el almacén en el momento del bind: se re-lee cuando la página
    // refresca su progreso de lectura (refreshTick).
    val progressText = remember(item.id, refreshTick) {
        "${item.lastChapterRead}/${item.currentTotalChapters}"
    }

    Column(Modifier.fillMaxWidth()) {
        Box(
            Modifier
                .fillMaxWidth()
                // coverHeight = itemWidth / 0.68 con el ancho COMPLETO del recycler
                .height(coverHeight)
                .clip(RoundedCornerShape(7.dp))
                .background(colors.primaryGrayBackground)
                // download_result_grid.xml: selectableItemBackgroundBorderless (ripple
                // circular SIN recortar a la tarjeta)
                .combinedClickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = ripple(bounded = false, color = colors.textColor),
                    onClick = {
                        when {
                            hidden -> unlockHiddenItem(viewModel, item)
                            viewModel.hasSelection -> viewModel.toggleSelection(item)
                            else -> {
                                hideKeyboard(view)
                                AppNav.navigate(AppNav.routeResultado(item.source, item.apiName))
                            }
                        }
                    },
                    onLongClick = { onItemLongClick(view, viewModel, item) },
                )
        ) {
            BibliotecaPoster(
                image = item.image,
                censored = hidden,
                modifier = Modifier
                    .fillMaxSize()
                    .alpha(if (selected) SelectedCoverAlpha else 1f),
            )

            if (!hidden) {
                Text(
                    text = progressText,
                    color = Color.White,
                    // El XML no define textSize: los TextView por defecto usan 14sp
                    fontSize = 14.sp,
                    fontFamily = AppFontFamily,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(5.dp)
                        .alpha(0.8f)
                        .clip(RoundedCornerShape(8.dp))
                        .background(ChapterProgressBg)
                        .padding(4.dp),
                )

                Box(
                    Modifier
                        .align(Alignment.BottomEnd)
                        .padding(5.dp)
                        .alpha(0.8f)
                        .size(32.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(colors.colorPrimary)
                        // resume_button_bg: ripple blanco al 20% (@color/whiteRipple)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = ripple(color = Color(0x33FFFFFF)),
                        ) { viewModel.stream(item) },
                    contentAlignment = Alignment.Center,
                ) {
                    // resumeReading: ImageView 32dp con padding 6dp y SIN scaleType ->
                    // fitCenter: el vector de 24dp se dibuja en la caja de contenido (20dp)
                    Icon(
                        painterResource(R.drawable.ic_baseline_play_arrow_24),
                        contentDescription = stringResource(R.string.stream_read),
                        tint = Color.White,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            if (selected) {
                SelectionOverlay()
            }
        }

        Text(
            text = if (hidden) {
                stringResource(R.string.library_lock_hidden_name)
            } else {
                item.name
            },
            color = colors.textColor,
            fontSize = 13.sp,
            fontFamily = AppFontFamily,
            // includeFontPadding del TextView original (sólo títulos de biblioteca)
            style = LibraryTitleFontPaddingStyle,
            textAlign = TextAlign.Center,
            maxLines = 2,
            minLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                // CardView marginBottom 2dp + title paddingTop 5dp = 7dp de hueco
                .padding(start = 5.dp, top = 7.dp, end = 5.dp, bottom = 5.dp),
        )
    }
}

/**
 * Tarjeta COMPACTA de una novela descargada (download_result_compact.xml): portada 67.5dp,
 * título, progreso "x/total - ETA", barra de progreso inferior y botón de estado.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DownloadCompactCard(
    item: DownloadFragment.DownloadDataLoaded,
    hidden: Boolean,
    selected: Boolean,
    viewModel: DownloadViewModel,
    refreshTick: Int,
) {
    val colors = QNTheme.colors
    val context = LocalContext.current
    val view = LocalView.current

    // downloadHolder desaparece con censura o cuando un epub/pdf importado está completo.
    val downloadHolderGone = hidden ||
        (item.isImported && (item.apiName != IMPORT_SOURCE_PDF || item.downloadedTotal == item.downloadedCount))
    val newChapters = rememberNewChapters(item, refreshTick)
    val isPdfDownloading =
        item.apiName == IMPORT_SOURCE_PDF && item.downloadedTotal != item.downloadedCount
    val coverAlpha = when {
        selected -> SelectedCoverAlpha
        isPdfDownloading -> PdfDownloadingAlpha
        else -> 1f
    }

    Box(
        Modifier
            .fillMaxWidth()
            .height(100.dp)
            // La CardView del layout recorta el contenido a sus esquinas de 7dp: la barra
            // de progreso asoma 5dp por debajo (marginBottom negativo) y se ve recortada.
            .clip(RoundedCornerShape(7.dp))
    ) {
        Row(
            Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(7.dp))
                .background(colors.boxItemBackground)
                // download_result_compact.xml: la CardView NO tiene foreground, así que
                // la fila compacta no muestra ripple al pulsar (solo la portada tiene
                // su propio feedback en grid); indication = null lo replica.
                .combinedClickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {
                        when {
                            hidden -> unlockHiddenItem(viewModel, item)
                            viewModel.hasSelection -> viewModel.toggleSelection(item)
                            else -> {
                                if (item.apiName == IMPORT_SOURCE_PDF &&
                                    item.downloadedCount < item.downloadedTotal
                                ) {
                                    BookDownloader2.preloadPartialImportedPdf(item, context)
                                }
                                viewModel.readEpub(item)
                            }
                        }
                    },
                    onLongClick = { onItemLongClick(view, viewModel, item) },
                )
        ) {
            // Portada (67.5dp del original) con velo de censura. Igual que el imageView del
            // layout compacto: el tap abre la FICHA (no el lector), salvo epub/pdf importados
            // que no tienen página web.
            Box(
                Modifier
                    .width(67.5.dp)
                    .fillMaxHeight()
                    // La CardView interior redondea las 4 esquinas de la mini portada
                    .clip(RoundedCornerShape(7.dp))
                    .combinedClickable(
                        interactionSource = remember { MutableInteractionSource() },
                        // android:foreground=selectableItemBackgroundBorderless del layout
                        indication = ripple(bounded = false, color = colors.textColor),
                        onClick = {
                            when {
                                hidden -> unlockHiddenItem(viewModel, item)
                                viewModel.hasSelection -> viewModel.toggleSelection(item)
                                !item.isImported -> AppNav.navigate(
                                    AppNav.routeResultado(item.source, item.apiName)
                                )
                            }
                        },
                        onLongClick = { onItemLongClick(view, viewModel, item) },
                    )
            ) {
                BibliotecaPoster(
                    image = item.image,
                    censored = hidden,
                    modifier = Modifier.fillMaxSize().alpha(coverAlpha),
                )
            }

            // Texto: título + "count/total - ETA". En el layout el texto va de 77.5dp
            // (67.5 de portada + 10) hasta card right − 130dp (marginEnd 10 del
            // ConstraintLayout + el holder de 120dp).
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .padding(start = 10.dp, end = 10.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = if (hidden) {
                        stringResource(R.string.library_lock_hidden_name)
                    } else {
                        item.name
                    },
                    color = colors.textColor,
                    fontSize = 14.sp,
                    fontFamily = AppFontFamily,
                    // includeFontPadding del TextView original (sólo títulos de biblioteca)
                    style = LibraryTitleFontPaddingStyle,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!hidden) {
                    Text(
                        text = "${item.downloadedCount}/${item.downloadedTotal}" +
                            if (item.ETA == "") "" else " - ${item.ETA}",
                        color = colors.grayTextColor,
                        fontSize = 14.sp,
                        fontFamily = AppFontFamily,
                        maxLines = 3,
                        modifier = Modifier.padding(top = 1.dp),
                    )
                }
            }

            // Botón de estado + "+N" capítulos nuevos. El holder original termina 10dp
            // antes del borde de la tarjeta (marginEnd 10 del ConstraintLayout).
            if (!downloadHolderGone) {
                Box(Modifier.width(120.dp).fillMaxHeight().padding(end = 10.dp)) {
                    if (newChapters > 0 && !hidden) {
                        Text(
                            // imageTextMore: marginEnd 50dp dentro del holder que termina
                            // 10dp antes del borde de la tarjeta.
                            text = "+$newChapters ",
                            color = colors.colorPrimary,
                            fontSize = 14.sp,
                            fontFamily = AppFontFamily,
                            maxLines = 1,
                            textAlign = TextAlign.End,
                            modifier = Modifier
                                .align(Alignment.CenterStart)
                                .fillMaxWidth()
                                .padding(end = 50.dp),
                        )
                    }
                    Row(
                        Modifier.align(Alignment.CenterEnd),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.width(60.dp).fillMaxHeight(), contentAlignment = Alignment.Center) {
                            if (item.state == DownloadState.IsPending && !hidden) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    color = Color.White,
                                    strokeWidth = 2.5.dp,
                                )
                            }
                            val stateIconRes = downloadStateIconRes(item.state)
                            if (!hidden && stateIconRes != null) {
                                Box(
                                    // El ImageView original ocupa 60dp x 100dp enteros
                                    Modifier
                                        .fillMaxSize()
                                        // background=selectableItemBackgroundBorderless del XML
                                        .clickable(
                                            interactionSource = remember { MutableInteractionSource() },
                                            indication = ripple(bounded = false, color = colors.textColor),
                                        ) { downloadStateClick(item.state, item, viewModel) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        painterResource(stateIconRes),
                                        contentDescription = downloadStateDescription(item.state),
                                        tint = colors.textColor,
                                        // fitCenter no amplía: los vectores de 24dp quedan a
                                        // 24 x 0.6 = 14.4dp; netflix_play (850dp) sí se reduce
                                        // a la caja de 40dp y queda en 40 x 0.6 = 24dp.
                                        modifier = Modifier.size(
                                            if (item.state == DownloadState.IsPaused) 24.dp else 14.4.dp
                                        ),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Barra de progreso inferior (marginStart 60dp del original; el marginBottom -5dp
        // se replica con offset y la recorta el clip de la tarjeta).
        if (!hidden && (item.generating || item.downloadedCount < item.downloadedTotal)) {
            val barModifier = Modifier
                .align(Alignment.BottomStart)
                .offset(y = 5.dp)
                .padding(start = 60.dp)
                .fillMaxWidth()
                .height(15.dp)
            if (item.generating) {
                IndeterminateBar(barModifier)
            } else {
                val fraction =
                    if (item.downloadedTotal > 0) {
                        item.downloadedCount.toFloat() / item.downloadedTotal
                    } else {
                        0f
                    }
                val animated by animateFloatAsState(
                    targetValue = fraction.coerceIn(0f, 1f),
                    animationSpec = tween(durationMillis = 500, easing = LinearOutSlowInEasing),
                    label = "downloadProgress",
                )
                DeterminateBar(animated, barModifier)
            }
        }

        if (selected) {
            SelectionOverlay()
        }
    }
}

/**
 * Tarjeta COMPACTA de una novela de las listas (history_result_compact.xml tal y como la
 * usaba AnyAdapter): título, progreso de lectura y acciones de borrar/leer por streaming.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ResultCompactCard(
    item: ResultCached,
    hidden: Boolean,
    selected: Boolean,
    viewModel: DownloadViewModel,
    refreshTick: Int,
) {
    val colors = QNTheme.colors
    val context = LocalContext.current
    val view = LocalView.current

    val chaptersText = remember(item.id, refreshTick) {
        "${item.lastChapterRead}/${item.currentTotalChapters} " +
            context.getString(R.string.read_action_chapters)
    }

    Box(Modifier.fillMaxWidth().height(96.dp)) {
        // El layout history_result_compact mide 100dp pero la CardView interior tiene
        // margen de 2dp por lado: la tarjeta real es de 96dp de alto.
        Row(
            Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(7.dp))
                .background(colors.boxItemBackground)
                // history_result_compact.xml: el CardView es clickable pero SIN foreground
                // (AnyAdapter pincha backgroundCard): al pulsar el texto/iconos no hay
                // ripple; el ripple borderless existe SOLO sobre la portada (imageView)
                .combinedClickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = {
                        when {
                            hidden -> unlockHiddenItem(viewModel, item)
                            viewModel.hasSelection -> viewModel.toggleSelection(item)
                            else -> {
                                hideKeyboard(view)
                                AppNav.navigate(AppNav.routeResultado(item.source, item.apiName))
                            }
                        }
                    },
                    onLongClick = { onItemLongClick(view, viewModel, item) },
                )
        ) {
            Box(
                Modifier
                    .width(67.5.dp)
                    .fillMaxHeight()
                    // La CardView interior redondea las 4 esquinas de la mini portada
                    .clip(RoundedCornerShape(7.dp))
                    // imageView del XML: foreground selectableItemBackgroundBorderless ->
                    // ripple borderless opaco (colorControlHighlight=textColor) al pulsarla
                    .combinedClickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = ripple(color = colors.textColor, bounded = false),
                        onClick = {
                            when {
                                hidden -> unlockHiddenItem(viewModel, item)
                                viewModel.hasSelection -> viewModel.toggleSelection(item)
                                else -> {
                                    hideKeyboard(view)
                                    AppNav.navigate(AppNav.routeResultado(item.source, item.apiName))
                                }
                            }
                        },
                        onLongClick = { onItemLongClick(view, viewModel, item) },
                    )
            ) {
                BibliotecaPoster(
                    image = item.image,
                    censored = hidden,
                    modifier = Modifier
                        .fillMaxSize()
                        .alpha(if (selected) SelectedCoverAlpha else 1f),
                )
            }

            // Texto: el LinearLayout original cierra 160dp antes del borde de
            // history_open_btt (que ya termina 10dp antes de la tarjeta): los iconos
            // (40+60+45dp) dejan un hueco de 15dp con el texto.
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .padding(start = 10.dp, end = 25.dp),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    text = if (hidden) {
                        stringResource(R.string.library_lock_hidden_name)
                    } else {
                        item.name
                    },
                    color = colors.textColor,
                    fontSize = 14.sp,
                    fontFamily = AppFontFamily,
                    // includeFontPadding del TextView original (sólo títulos de biblioteca)
                    style = LibraryTitleFontPaddingStyle,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!hidden) {
                    Text(
                        text = chaptersText,
                        color = colors.grayTextColor,
                        fontSize = 14.sp,
                        fontFamily = AppFontFamily,
                        maxLines = 3,
                        modifier = Modifier.padding(top = 1.dp),
                    )
                }
            }

            Row(
                Modifier
                    .fillMaxHeight()
                    // history_open_btt termina 10dp antes del borde de la tarjeta
                    // (layout_marginEnd=10dp del XML)
                    .padding(end = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // Iconos tal y como quedaban al reutilizar el layout del historial:
                // marcador estático, papelera y play, cada uno en su slot del layout
                // (40dp / 60dp / 40dp). El fitCenter del XML amplía el vector de 24dp al
                // cuadro y el scale 0.6 del ImageView lo deja en 24dp visuales.
                Box(Modifier.width(40.dp), contentAlignment = Alignment.Center) {
                    Icon(
                        painterResource(R.drawable.ic_baseline_bookmark_border_24),
                        contentDescription = stringResource(R.string.history_save_to_library),
                        tint = colors.textColor,
                        // fitCenter no amplía: vector de 24dp x scale 0.6 del ImageView = 14.4dp
                        modifier = Modifier.size(14.4.dp),
                    )
                }
                if (!hidden) {
                    Box(Modifier.width(60.dp), contentAlignment = Alignment.Center) {
                        Icon(
                            painterResource(R.drawable.ic_baseline_delete_outline_24),
                            contentDescription = stringResource(R.string.delete),
                            tint = colors.textColor,
                            // fitCenter no amplía: 24dp x 0.6 = 14.4dp
                            modifier = Modifier
                                .size(14.4.dp)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = ripple(bounded = false, color = colors.textColor),
                                ) { viewModel.deleteAlert(item) },
                        )
                    }
                    Box(Modifier.width(40.dp), contentAlignment = Alignment.Center) {
                        Icon(
                            painterResource(R.drawable.ic_baseline_play_arrow_24),
                            contentDescription = stringResource(R.string.stream_read),
                            tint = colors.textColor,
                            // fitCenter no amplía: 24dp x 0.6 = 14.4dp
                            modifier = Modifier
                                .size(14.4.dp)
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = ripple(bounded = false, color = colors.textColor),
                                ) { viewModel.stream(item) },
                        )
                    }
                    // marginRight 5dp del history_play
                    Spacer(Modifier.width(5.dp))
                }
            }
        }

        if (selected) {
            SelectionOverlay()
        }
    }
}

/**
 * Footer de importación (download_import.xml compacto / download_import_card.xml en grid).
 * Mismo gesto que la tarjeta original: abre el selector de epub/pdf.
 */
@Composable
private fun ImportFooter(compact: Boolean, coverHeight: Dp, onClick: () -> Unit) {
    val colors = QNTheme.colors
    if (compact) {
        Box(
            Modifier
                .fillMaxWidth()
                .height(50.dp)
                .clip(RoundedCornerShape(7.dp))
                .background(colors.boxItemBackground)
                // CardView con foreground selectableItemBackgroundBorderless (unbounded)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = ripple(color = colors.textColor, bounded = false),
                    onClick = onClick
                ),
            contentAlignment = Alignment.CenterStart,
        ) {
            // imageView: ImageView de 30dp (50dp - 2 x margin 10dp); fitCenter no amplía,
            // así que el vector se queda a sus 24dp
            Icon(
                painterResource(R.drawable.ic_baseline_add_24),
                contentDescription = stringResource(R.string.import_epub),
                tint = colors.textColor,
                modifier = Modifier
                    .padding(start = 10.dp)
                    .size(24.dp),
            )
            Text(
                text = stringResource(R.string.import_epub),
                // TextView sin textColor en download_import.xml -> ?attr/textColor del tema
                // (styles.xml android:textColor), no el color secundario
                color = colors.textColor,
                fontSize = 16.sp,
                fontFamily = AppFontFamily,
                modifier = Modifier.padding(start = 50.dp),
            )
        }
    } else {
        Column(Modifier.fillMaxWidth()) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(coverHeight)
                    // El CardView original mide EXACTAMENTE coverHeight y separa 2dp
                    // (layout_marginBottom) hasta el texto
                    .clip(RoundedCornerShape(7.dp))
                    .background(colors.primaryGrayBackground)
                    // foreground selectableItemBackgroundBorderless (unbounded)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = ripple(color = colors.textColor, bounded = false),
                        onClick = onClick
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(R.drawable.ic_baseline_add_24),
                    contentDescription = null,
                    tint = colors.textColor,
                    // ImageView de 40dp con fitCenter: el vector de 24dp cabe y no se amplía
                    modifier = Modifier.size(24.dp),
                )
            }
            Text(
                text = stringResource(R.string.import_epub),
                color = colors.textColor,
                fontSize = 13.sp,
                fontFamily = AppFontFamily,
                textAlign = TextAlign.Center,
                maxLines = 2,
                minLines = 2,
                overflow = TextOverflow.Ellipsis,
                // paddingTop 7dp = los 2dp de margen del CardView + los 5dp del texto
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 5.dp, top = 7.dp, end = 5.dp, bottom = 5.dp),
            )
        }
    }
}
