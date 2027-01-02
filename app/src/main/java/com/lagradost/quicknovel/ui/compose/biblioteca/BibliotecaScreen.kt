@file:OptIn(ExperimentalMaterial3Api::class)

package com.lagradost.quicknovel.ui.compose.biblioteca

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.lagradost.quicknovel.BaseApplication.Companion.getActivity
import com.lagradost.quicknovel.BaseApplication.Companion.getKey
import com.lagradost.quicknovel.BaseApplication.Companion.setKey
import com.lagradost.quicknovel.CommonActivity.activity
import com.lagradost.quicknovel.DOWNLOAD_NORMAL_SORTING_METHOD
import com.lagradost.quicknovel.DOWNLOAD_SETTINGS
import com.lagradost.quicknovel.DOWNLOAD_SORTING_METHOD
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.TTSHelper
import com.lagradost.quicknovel.TTSGlobalState
import com.lagradost.quicknovel.ui.LibraryLockManager
import com.lagradost.quicknovel.ui.compose.QNTheme
import com.lagradost.quicknovel.ui.compose.common.KeepSelectedTabVisible
import com.lagradost.quicknovel.ui.compose.qnColorAttr
import com.lagradost.quicknovel.ui.download.DEFAULT_SORT
import com.lagradost.quicknovel.ui.download.DownloadViewModel
import com.lagradost.quicknovel.ui.download.SortingMethod
import com.lagradost.quicknovel.util.SettingsHelper.getDownloadIsCompact
import kotlinx.coroutines.launch

/**
 * Tipografía de la app (AppTextViewStyle/@font/google_sans del tema XML):
 * todos los TextView acaban usando Product Sans, no la fuente por defecto de Compose.
 */
internal val AppFontFamily = FontFamily(
    Font(R.font.productsans_regular, FontWeight.Normal),
    Font(R.font.productsans_medium, FontWeight.Medium),
    Font(R.font.productsans_bold, FontWeight.Bold),
)

/**
 * Pantalla BIBLIOTECA en Compose (reemplazo de DownloadFragment + ViewpagerAdapter +
 * AnyAdapter). Reproduce exactamente el mismo comportamiento:
 *
 *  - Barra de búsqueda arriba (+ botón de importar epub/pdf) con el filtro "Proveedor: X".
 *  - Pestañas de categorías ABAJO (TabLayout del original) con bloqueo por huella
 *    (LibraryLockManager), velo de censura y chip de desbloqueo.
 *  - Pull-to-refresh con el mismo reparto: en Descargas refresca descargas, en las listas
 *    refresca el progreso de lectura.
 *  - Botón "Ordenar" (FAB) con el bottom sheet de ordenación y la selección compacta/grid.
 *  - Modo selección (Aniyomi) con carrusel inferior de acciones y mini ficha.
 *  - Mini reproductor TTS entre el contenido y las categorías, como en fragment_downloads.xml.
 *
 * La lógica de negocio sigue en DownloadViewModel (no se reescribe nada).
 */
@Composable
fun BibliotecaScreen(providerQuery: String? = null) {
    val colors = QNTheme.colors
    val context = LocalContext.current

    // El ViewModel es el MISMO que usa el fragment legacy (class DownloadViewModel : ViewModel()).
    val viewModel: DownloadViewModel = viewModel()

    val pages by viewModel.pages.observeAsState()
    val currentTab by viewModel.currentTab.observeAsState()
    val lockVersion by viewModel.lockStateVersion.observeAsState()
    val selection by viewModel.selectedNovels.observeAsState()
    val isRefreshing by viewModel.isRefreshing.observeAsState()
    val ttsInfo by TTSGlobalState.info.observeAsState()

    val compactState = remember { mutableStateOf(context.getDownloadIsCompact()) }
    val compact = compactState.value

    // ================= Estado local =================
    val searchText = rememberSaveable { mutableStateOf("") }
    val showSortSheet = remember { mutableStateOf(false) }
    val fabExtended = remember { mutableStateOf(true) }
    // Se incrementa cuando la VM emite por el flujo `refresh` (progreso de lectura recargado):
    // así las tarjetas vuelven a leer los getters de DataStore (lastChapterRead/totalChapters).
    val refreshTick = remember { mutableIntStateOf(0) }
    // Firma de las pestañas reconstruidas por última vez (listas + candados), como el fragment.
    val lastTabSignature = remember {
        mutableStateOf<Pair<List<Pair<Int, String>>, Set<Int>>?>(null)
    }
    val lastSelectedListId = remember { mutableStateOf<Int?>(null) }
    val coroutineScope = rememberCoroutineScope()

    val selectionValue: Set<DownloadViewModel.LibrarySelectionKey> = selection ?: emptySet()
    val selectionActive = selectionValue.isNotEmpty()

    // ================= Pestañas =================
    val downloadsTitle = stringResource(R.string.tab_downloads)
    val pagesValue = pages
    val tabTitles: List<String> = remember(pagesValue, downloadsTitle) {
        if (pagesValue == null) {
            // Antes de que lleguen las páginas se muestran las listas ya cargadas por la VM
            listOf(downloadsTitle) + viewModel.readList.map { it.name }
        } else {
            listOf(downloadsTitle) + pagesValue.drop(1).map { it.title }
        }
    }
    val pageCount = if (pagesValue == null) viewModel.readList.size + 1 else pagesValue.size

    val pagerState = rememberPagerState(initialPage = currentTab ?: 0) { pageCount }

    // ================= Efectos =================

    // Equivalente a onBindingCreated + el primer onResume del fragment.
    LaunchedEffect(Unit) {
        viewModel.loadAllData(true)
        viewModel.reloadLibraryLists()
        LibraryLockManager.reloadFromStorage()
        if (LibraryLockManager.onLibraryEntered()) viewModel.bumpLockState()
        lastTabSignature.value =
            viewModel.readList.map { it.id to it.name } to LibraryLockManager.getLockedIds()
        viewModel.refreshChapterTotalsSilently()
    }

    // Llegada desde la pulsación larga sobre el proveedor de la ficha: el buscador queda
    // relleno con "Proveedor: X" y la biblioteca muestra sólo las novelas de ese proveedor.
    LaunchedEffect(providerQuery) {
        if (!providerQuery.isNullOrBlank()) {
            viewModel.search(providerQuery)
            searchText.value = providerQuery
        }
    }

    // VM -> pager: cuando las páginas (re)llegan, respeta la pestaña guardada en DataStore.
    LaunchedEffect(pagesValue, currentTab) {
        val target = currentTab ?: 0
        if (target != pagerState.currentPage && target in 0 until pageCount) {
            pagerState.scrollToPage(target, 0f)
        }
    }

    // pager -> VM: igual que onPageSelected del fragment (guardar pestaña y re-bloquear
    // las categorías desbloqueadas al salir de una categoría protegida).
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.currentPage }.collect { position ->
            viewModel.switchPage(position)
            val listId = viewModel.listIdForTab(position)
            val previous = lastSelectedListId.value
            lastSelectedListId.value = listId
            if (previous != null && previous != listId && LibraryLockManager.relockAll()) {
                viewModel.bumpLockState()
            }
        }
    }

    // El flujo `refresh` de la VM avisa de que una página refrescó su progreso de lectura.
    LaunchedEffect(Unit) {
        viewModel.refresh.collect { refreshTick.intValue++ }
    }

    // onResume/onPause del fragment: recargar listas y candados, bloqueo automático al
    // salir de la biblioteca, refresco silencioso de totales de capítulos.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    // Igual que fixLayout del fragment: el modo compacto/grid se lee de
                    // nuevo al volver de Ajustes.
                    compactState.value = context.getDownloadIsCompact()
                    viewModel.reloadLibraryLists()
                    LibraryLockManager.reloadFromStorage()
                    if (LibraryLockManager.onLibraryEntered()) viewModel.bumpLockState()
                    val signature =
                        viewModel.readList.map { it.id to it.name } to LibraryLockManager.getLockedIds()
                    if (lastTabSignature.value != null &&
                        lastTabSignature.value?.second != signature.second
                    ) {
                        // Cambiaron los candados: hay que repintar la censura.
                        viewModel.bumpLockState()
                    }
                    lastTabSignature.value = signature
                    viewModel.loadAllData(false)
                    viewModel.refreshChapterTotalsSilently()
                }

                Lifecycle.Event.ON_PAUSE -> {
                    // Igual que un móvil al apagarse: al salir de la biblioteca lo
                    // desbloqueado se vuelve a bloquear (rotación no cuenta como salir).
                    val changingConfigurations =
                        context.getActivity()?.isChangingConfigurations == true
                    if (LibraryLockManager.onLibraryLeft(changingConfigurations)) {
                        viewModel.bumpLockState()
                    }
                }

                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // La pestaña actual es una categoría protegida que sigue bloqueada en esta sesión.
    val currentListId = viewModel.listIdForTab(pagerState.currentPage)
    val tabLocked = currentListId != 0 &&
        LibraryLockManager.isLocked(currentListId) &&
        !LibraryLockManager.isUnlocked(currentListId)

    // "Atrás" sólo limpia la selección mientras haya selección (Aniyomi: action mode).
    BackHandler(enabled = selectionActive) {
        viewModel.clearSelection()
    }

    // ================= Layout =================

    Column(
        Modifier
            .fillMaxSize()
            .background(colors.primaryGrayBackground)
    ) {
        BibliotecaSearchBar(
            query = searchText.value,
            onQueryChange = { text ->
                searchText.value = text
                viewModel.search(text)
            },
            onImport = { viewModel.importEpub() },
        )

        Box(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(colors.primaryBlackBackground)
        ) {
            val pullState = rememberPullToRefreshState()
            // El swipe original marcaba el spinner activo también al entrar en una pestaña
            // cuyo progreso de lectura sigue recargándose (onPageSelected del fragment).
            val showRefreshSpinner =
                isRefreshing == true || pagerState.currentPage in viewModel.activeRefreshTabs
            PullToRefreshBox(
                isRefreshing = showRefreshSpinner,
                onRefresh = {
                    // Igual que el SwipeRefreshLayout: en Descargas refresca descargas
                    // (sin spinner), en las listas el progreso de lectura (con spinner).
                    if (pagerState.currentPage == 0) {
                        viewModel.refresh()
                    } else {
                        viewModel.refreshReadingProgress()
                    }
                },
                state = pullState,
                modifier = Modifier.fillMaxSize(),
                // SwipeRefreshLayout del original: flecha colorPrimary sobre
                // primaryGrayBackground (setColorSchemeColors + progressBackgroundColor).
                // El indicador por defecto de PullToRefreshBox se alinea a TopCenter y
                // él solo se baja con el gesto (offset interno); al sustituirlo por uno
                // propio hay que repetir esa alineación o queda en TopStart (a la
                // izquierda). Alinear a Center lo centra también en VERTICAL y la rueda
                // salía a media pantalla: TopStart no, Center no, TopCenter.
                indicator = {
                    PullToRefreshDefaults.Indicator(
                        modifier = Modifier.align(Alignment.TopCenter),
                        state = pullState,
                        isRefreshing = showRefreshSpinner,
                        containerColor = colors.primaryGrayBackground,
                        color = colors.colorPrimary,
                    )
                },
            ) {
                HorizontalPager(state = pagerState, modifier = Modifier.fillMaxSize()) { pageIndex ->
                    val page = pagesValue?.getOrNull(pageIndex)
                    if (page != null) {
                        BibliotecaPage(
                            page = page,
                            pageIndex = pageIndex,
                            compact = compact,
                            viewModel = viewModel,
                            selection = selectionValue,
                            lockVersion = lockVersion ?: 0,
                            refreshTick = refreshTick.intValue,
                            onScrollDirection = { scrollingDown ->
                                // Igual que el scrollCallback del fragment: al deslizar
                                // hacia abajo el FAB se encoge, hacia arriba se estira.
                                fabExtended.value = !scrollingDown
                            },
                        )
                    }
                }
            }

            // Botón "Ordenar": sólo fuera del modo selección y con la categoría desbloqueada.
            // ExtendedFloatingActionButton REAL del original (material 1.13 + Theme.Material3
            // .Dark): métricas extraídas de la librería compilada del APK anterior:
            //  - minWidth 120dp (mtrl_extended_fab_min_width) y minHeight 56dp
            //    (m3_comp_extended_fab_small_container_height del estilo M3)
            //  - esquinas de 16dp (shapeAppearanceCornerLarge del estilo M3)
            //  - padding horizontal 20dp (mtrl_extended_fab_start/end_padding), icono 24dp
            //    y hueco icono-texto 12dp (mtrl_extended_fab_icon_text_spacing)
            //  - texto LabelLarge 14sp + android:textStyle="bold" del XML del layout
            //  - app:backgroundTint primaryGrayBackground y app:elevation 0dp (plano)
            // Al deslizar hacia abajo el FAB se encoge como el shrink() original: el texto
            // desaparece y queda el icono centrado en el ancho mínimo de 120dp.
            // Se replica a mano y NO con el ExtendedFloatingActionButton de Compose: sus
            // paddings/minSizes internos no coinciden con los del widget y lo deformaban.
            if (!tabLocked && !selectionActive) {
                Surface(
                    onClick = { showSortSheet.value = true },
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 16.dp, bottom = 16.dp),
                    shape = RoundedCornerShape(16.dp),
                    color = colors.primaryGrayBackground,
                    contentColor = colors.textColor,
                    // app:elevation=0dp del XML: el FAB original nunca proyectaba sombra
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
                            painterResource(R.drawable.ic_sort_24dp),
                            contentDescription = stringResource(R.string.mainpage_sort_by_button_text),
                            tint = colors.textColor,
                            // mtrl_extended_fab_icon_size = 24dp
                            modifier = Modifier.size(24.dp),
                        )
                        // shrink()/extend() del original: el texto desaparece al bajar
                        AnimatedVisibility(visible = fabExtended.value) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                // mtrl_extended_fab_icon_text_spacing = 12dp
                                Spacer(Modifier.width(12.dp))
                                Text(
                                    text = stringResource(R.string.mainpage_sort_by_button_text),
                                    // TextAppearance.Material3.LabelLarge (14sp Roboto) del
                                    // estilo real + android:textStyle="bold" del XML
                                    color = colors.textColor,
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 14.sp,
                                )
                            }
                        }
                    }
                }
            }

            // Chip "Desbloquear con la huella": aparece en las categorías protegidas que
            // siguen bloqueadas. El desbloqueo es siempre manual (igual que el fragment).
            if (tabLocked) {
                Row(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 20.dp)
                        // android:elevation="8dp" del TextView original
                        .shadow(elevation = 8.dp, shape = RoundedCornerShape(20.dp), clip = false)
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color(0xE6202022.toInt()))
                        .clickable {
                            LibraryLockManager.requestUnlock(
                                activity,
                                currentListId,
                                viewModel.readList.firstOrNull { it.id == currentListId }?.name,
                            ) {
                                viewModel.bumpLockState()
                            }
                        }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // drawableStart dibuja el icono a su tamaño intrínseco de 24dp
                    Icon(
                        painterResource(R.drawable.ic_fingerprint_24),
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(24.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.library_lock_unlock_chip),
                        // textColor y drawableTint son @color/white literal, no ?attr/white
                        color = Color.White,
                        fontSize = 13.sp,
                        fontFamily = AppFontFamily,
                    )
                }
            }
        }

        // Reproductor TTS entre el contenido y las categorías (posición de fragment_downloads.xml).
        Box(
            Modifier
                .fillMaxWidth()
                .background(colors.primaryBlackBackground)
        ) {
            BibliotecaTtsMiniPlayer(info = ttsInfo)
        }

        // Carrusel inferior del modo selección (Aniyomi).
        LibrarySelectionBar(viewModel = viewModel, selection = selectionValue)

        // Pestañas de categorías (TabLayout al pie del original): pastilla clara de
        // indicador, texto seleccionado oscuro y no seleccionado claro.
        BibliotecaTabRow(
            titles = tabTitles,
            selected = pagerState.currentPage.coerceIn(0, tabTitles.lastIndex.coerceAtLeast(0)),
            pageOffset = pagerState.currentPageOffsetFraction,
            onSelect = { index ->
                // TabLayoutMediator: setCurrentItem(position, false) -> salto INSTANTÁNEO,
                // sin animación de desplazamiento
                coroutineScope.launch { pagerState.scrollToPage(index) }
            },
        )
    }

    // Bottom sheet de ordenación (SortBottomSheetBinding + SortingMethodAdapter del original).
    if (showSortSheet.value) {
        BibliotecaSortSheet(
            isDownloadsPage = pagerState.currentPage == 0,
            onDismiss = { showSortSheet.value = false },
            viewModel = viewModel,
        )
    }
}

/**
 * Barra de búsqueda superior: caja redondeada con lupa, texto "Buscar mis novelas…",
 * botón de limpiar y el "+" de la app original para importar epub/pdf.
 */
@Composable
private fun BibliotecaSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    onImport: () -> Unit,
) {
    val colors = QNTheme.colors
    Box(
        Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(10.dp)
            .height(40.dp)
    ) {
        Row(
            Modifier
                .fillMaxSize()
                .clip(RoundedCornerShape(25.dp))
                .background(colors.iconGrayBackground)
                // Espacio para el botón "+" de la derecha (marginEnd 35dp del original)
                .padding(end = 35.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // search_icon del SearchView original (vector de 850dp): search_mag_icon es un
            // ImageView de 32dp con centerInside -> 32dp, marginLeft 8dp tras los 8dp del
            // edit frame y el paddingStart -10dp del SearchView: centro a 22dp del borde.
            // Con el scale 0.65 del fragment (searchMagIcon.scaleX/Y) queda en 20.8dp.
            Icon(
                painterResource(R.drawable.search_icon),
                contentDescription = null,
                tint = colors.white,
                modifier = Modifier
                    .padding(start = 12.dp)
                    .size(20.dp),
            )
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                modifier = Modifier
                    .weight(1f)
                    // search_src_text: el texto arranca a 46dp (22 + 10 de icono + 8 de
                    // paddingLeft de abc_search_view) y deja 12dp antes de la X
                    .padding(start = 14.dp, end = 12.dp),
                textStyle = TextStyle(
                    color = colors.textColor,
                    // SearchAutoComplete sin textAppearance propio: hereda la del EditText
                    // del tema (textAppearanceMediumInverse) = 18sp, sans-serif del sistema
                    fontSize = 14.sp,
                    fontFamily = AppFontFamily,
                ),
                cursorBrush = SolidColor(colors.colorPrimary),
                singleLine = true,
                decorationBox = { innerTextField ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (query.isEmpty()) {
                            Text(
                                text = stringResource(R.string.search_downloads),
                                color = colors.grayTextColor,
                                // mismo SearchAutoComplete que el texto: 18sp sans-serif
                                fontSize = 14.sp,
                                fontFamily = AppFontFamily,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        innerTextField()
                    }
                },
            )
            if (query.isNotEmpty()) {
                // search_close_btn del SearchView (AppCompat): icono gris del tema con
                // área táctil de ~48dp, no un icono blanco de 20dp
                Box(
                    modifier = Modifier.size(40.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painterResource(R.drawable.ic_sharp_clear_24),
                        contentDescription = null,
                        // search_close_btn del SearchView: colorControlNormal del tema
                        tint = Color(
                            LocalContext.current.qnColorAttr(
                                android.R.attr.colorControlNormal,
                                0xFFCAC4D0.toInt()
                            )
                        ),
                        modifier = Modifier
                            .padding(end = 4.dp)
                            .size(24.dp)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = ripple(bounded = false, color = colors.textColor),
                            ) { onQueryChange("") },
                    )
                }
            }
        }

        // El "+" del buscador (como en la app original): añade un libro a la biblioteca
        // (epub o pdf), la misma acción que la tarjeta de importación de la lista.
        Icon(
            painterResource(R.drawable.ic_baseline_add_24),
            contentDescription = stringResource(R.string.import_epub),
            tint = colors.white,
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .size(40.dp)
                // background=selectableItemBackgroundBorderless del ImageView original
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = ripple(bounded = false, color = colors.textColor),
                    onClick = onImport,
                )
                .padding(8.dp),
        )
    }
}

/**
 * Bottom sheet de ordenación. Replica sort_bottom_sheet.xml ("Ordenar por") y el
 * comportamiento de SortingMethodAdapter: si la opción actual se vuelve a tocar se
 * invierte el orden (item.inverse); el icono muestra la dirección activa.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BibliotecaSortSheet(
    isDownloadsPage: Boolean,
    onDismiss: () -> Unit,
    viewModel: DownloadViewModel,
) {
    val colors = QNTheme.colors
    val sorting: Array<SortingMethod>
    val key: String
    if (isDownloadsPage) {
        sorting = DownloadViewModel.sortingMethods
        key = DOWNLOAD_SORTING_METHOD
    } else {
        sorting = DownloadViewModel.normalSortingMethods
        key = DOWNLOAD_NORMAL_SORTING_METHOD
    }
    val selectedId = remember {
        mutableIntStateOf(getKey<Int>(DOWNLOAD_SETTINGS, key) ?: DEFAULT_SORT)
    }

    ModalBottomSheet(
        // BottomSheetDialog clásico: dim del 60 % de los diálogos, no el 32 % de M3
        scrimColor = Color.Black.copy(alpha = 0.6f),
        onDismissRequest = onDismiss,
        containerColor = colors.primaryBlackBackground,
        // BottomSheetDialog del original: sin asa y con esquinas superiores de 16dp
        // (AppModalStyle -> rounded_dialog).
        dragHandle = null,
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Text(
            text = stringResource(R.string.filter_dialog_sort_by),
            color = colors.textColor,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = AppFontFamily,
            // marginTop 20dp + paddingTop 10dp del título de sort_bottom_sheet.xml
            // y los paddings laterales listPreferredItem de 16dp.
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 30.dp, bottom = 10.dp),
        )
        sorting.forEach { method ->
            val activated = selectedId.intValue == method.id || selectedId.intValue == method.inverse
            val iconRes = when {
                method.inverse == method.id -> R.drawable.ic_baseline_check_24_listview
                selectedId.intValue == method.id -> R.drawable.ic_baseline_arrow_downward_24
                else -> R.drawable.ic_baseline_arrow_upward_24
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    // minHeight listPreferredItemHeightSmall y padding 12dp del estilo
                    // NoCheckLabel usado por sort_bottom_single_choice.xml.
                    .heightIn(min = 48.dp)
                    .clickable {
                        // Igual que SortingMethodAdapter: tocar la opción activa invierte.
                        val newId =
                            if (selectedId.intValue == method.id) method.inverse else method.id
                        selectedId.intValue = newId
                        setKey(DOWNLOAD_SETTINGS, key, newId)
                        viewModel.resortAllData()
                        onDismiss()
                    }
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                // SortingMethodAdapter + estilo CheckLabel: TODA fila lleva drawable pero
                // el drawableTint es el selector check_selection_color — visible SOLO en
                // filas activadas (?attr/textColor #E9EAEE), transparente en el resto.
                Icon(
                    painterResource(iconRes),
                    contentDescription = null,
                    tint = if (activated) colors.textColor else Color.Transparent,
                    modifier = Modifier.size(24.dp),
                )
                // drawablePadding de 20dp del estilo CheckLabel
                Spacer(Modifier.width(20.dp))
                Text(
                    text = stringResource(method.name),
                    color = if (activated) colors.textColor else colors.grayTextColor,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = AppFontFamily,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}

// ============================================================================
// Pestañas de categorías y mini reproductor TTS, copias del TabLayout de
// fragment_downloads.xml y del include tts_mini_player + TTSMiniPlayerBinder.
// ============================================================================

/**
 * Pestañas del TabLayout original (modo scrollable + tabGravity center): se centran
 * cuando caben, se desplazan cuando no; pastilla indicadora blanca de 30dp centrada
 * verticalmente (indicator_background + tabIndicatorColor white) y texto seleccionado
 * oscuro / no seleccionado claro a 14sp (TabNoCaps).
 */
@Composable
private fun BibliotecaTabRow(
    titles: List<String>,
    selected: Int,
    pageOffset: Float = 0f,
    onSelect: (Int) -> Unit,
) {
    val colors = QNTheme.colors
    val scroll = rememberScrollState()
    val density = LocalDensity.current

    // Ancho REAL de cada pestaña, medido sobre la vista ya colocada (onGloballyPositioned).
    // La medición previa con TextMeasurer quedaba corta respecto al render y las categorías
    // se recortaban con «…»; midiendo la pestaña en sí cada Box es wrap_content con
    // minWidth 72dp (igual que el TabLayout: texto + 16dp por lado y
    // design_tab_scrollable_min_width 72dp) y la pastilla usa esos anchos reales.
    val tabWidths = remember(titles) {
        androidx.compose.runtime.mutableStateListOf<Dp>().apply {
            repeat(titles.size) { add(72.dp) }
        }
    }
    // Ancho visible de la tira: para centrar en él la pestaña elegida cuando no caben todas.
    var viewportWidth by remember { mutableStateOf(0.dp) }
    // Posición continua de la página (índice + fracción del swipe): la misma que anima la
    // pastilla, para que la tira siga el gesto a la vez que ella.
    val stripPosition = selected + pageOffset.coerceIn(-1f, 1f)
    // TabLayout original: la tira se desplaza para que la categoría activa quede a la
    // vista (y centrada si cabe) mientras se cambia de página.
    KeepSelectedTabVisible(
        scroll = scroll,
        position = stripPosition,
        tabWidths = tabWidths.toList(),
        viewportWidth = viewportWidth,
    )

    Box(
        Modifier
            .fillMaxWidth()
            .height(40.dp)
            .onGloballyPositioned { coords ->
                with(density) { viewportWidth = coords.size.width.toDp() }
            }
            .background(colors.primaryGrayBackground),
    ) {
        if (titles.isEmpty()) return@Box
        // Contenedor desplazable (paddingHorizontal 5dp del TabLayout). Para que el
        // centrado surta efecto el nodo tiene que ocupar TODO el ancho (fillMaxWidth):
        // wrapContentSize solo centra el contenido DENTRO del tamaño mínimo que le pasan,
        // y la fila exterior le pasa un mínimo de 0, así que sin fillMaxWidth el nodo
        // medía lo mismo que las pestañas y quedaban pegadas a la izquierda aunque
        // sobrara sitio (tabGravity="center" del original).
        Box(
            Modifier
                .fillMaxWidth()
                .wrapContentSize(Alignment.Center)
                .horizontalScroll(scroll)
                .padding(horizontal = 5.dp)
        ) {
            // Pastilla indicadora: 30dp de alto centrada en las pestañas de 40dp; se
            // desliza EN TIEMPO REAL durante el swipe entre páginas (TabLayoutMediator),
            // interpolando posición y anchura entre las pestañas.
            val widths = tabWidths.toList()
            val pos = selected + pageOffset.coerceIn(-1f, 1f)
            val i = pos.toInt().coerceIn(0, widths.lastIndex.coerceAtLeast(0))
            val frac = (pos - pos.toInt()).coerceIn(0f, 1f)
            val wA = widths.getOrElse(i) { 72.dp }
            val wB = widths.getOrElse((i + 1).coerceAtMost(widths.lastIndex)) { 72.dp }
            val pillWidthRaw = wA + (wB - wA) * frac
            val xBefore = widths.take(i).fold(0.dp) { acc, w -> acc + w }
            val pillXRaw = xBefore + wA * frac
            // selectTab() del TabLayout: al tocar una pestaña el indicador se desliza
            // animado (~250ms, deceleración) aunque el pager salte instantáneo. Durante
            // el swipe la pastilla sigue el gesto en tiempo real (valor crudo).
            //
            // La animación NO puede estar corriendo por detrás durante el swipe: con
            // animateDpAsState persiguiendo el objetivo en bruto, al soltar la pastilla
            // volvía al valor atrasado de la animación y tardaba un rato en asentarse
            // (y parecía no reaccionar). Con Animatable se "snappea" en cada frame del
            // swipe y sólo se anima cuando no hay gesto.
            val swiping = pageOffset != 0f
            val animSpec = tween<Dp>(250, easing = FastOutSlowInEasing)
            // Sin claves: el Animatable vive mientras exista la tira (con clave en el valor
            // crudo se recrearía en cada frame y nunca animaría).
            val pillXAnim = remember { Animatable(pillXRaw, Dp.VectorConverter) }
            val pillWidthAnim = remember { Animatable(pillWidthRaw, Dp.VectorConverter) }
            LaunchedEffect(pillXRaw, pillWidthRaw, swiping) {
                if (swiping) {
                    pillXAnim.snapTo(pillXRaw)
                    pillWidthAnim.snapTo(pillWidthRaw)
                } else {
                    launch { pillXAnim.animateTo(pillXRaw, animSpec) }
                    launch { pillWidthAnim.animateTo(pillWidthRaw, animSpec) }
                }
            }
            val pillX = pillXAnim.value
            val pillWidth = pillWidthAnim.value
            Box(
                Modifier
                    .align(Alignment.CenterStart)
                    .offset(x = pillX)
                    .width(pillWidth)
                    .height(30.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(colors.white)
            )

            Row {
                titles.forEachIndexed { index, title ->
                    val isSelected = selected == index
                    // El M3 ripple del tema global se eleva a opacidad completa: al MANTENER
                    // pulsada una pestaña pintaba un bloque sólido que parecía una SEGUNDA
                    // selección junto a la píldora. Como el TabLayout original
                    // (tabRippleColor=textColor limitado a la pestaña), el flash de presión
                    // se dibuja a mano con textColor al 10%.
                    val interaction = remember { MutableInteractionSource() }
                    val pressed by interaction.collectIsPressedAsState()
                    Box(
                        Modifier
                            // wrap_content con mínimo de 72dp: cada pestaña mide lo que
                            // ocupa su texto, como el TextView del TabLayout original
                            .widthIn(min = 72.dp)
                            .height(40.dp)
                            .onGloballyPositioned { coords ->
                                val w = with(density) {
                                    coords.size.width.toFloat().toDp()
                                }
                                if (index < tabWidths.size && tabWidths[index] != w) {
                                    tabWidths[index] = w
                                }
                            }
                            .clickable(
                                interactionSource = interaction,
                                indication = null
                            ) { onSelect(index) },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (pressed) {
                            Box(
                                Modifier
                                    .fillMaxHeight()
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(colors.textColor.copy(alpha = 0.10f))
                            )
                        }
                        Text(
                            text = title,
                            color = if (isSelected) {
                                colors.primaryBlackBackground
                            } else {
                                colors.textColor
                            },
                            fontSize = 14.sp,
                            fontFamily = AppFontFamily,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Mini reproductor TTS de la biblioteca (tts_mini_player.xml incluido en
 * fragment_downloads.xml + TTSMiniPlayerBinder.bind): tarjeta flotante de 56dp con
 * esquinas de 16dp, elevación 8dp y brillo lateral; sin sesión TTS no ocupa nada y
 * al aparecer entra deslizándose desde abajo (220ms), igual que en el fragment.
 */
@Composable
private fun BibliotecaTtsMiniPlayer(info: TTSGlobalState.Info?) {
    val colors = QNTheme.colors
    val context = LocalContext.current

    val density = LocalDensity.current

        AnimatedVisibility(
        visible = info != null,
        // TTSMiniPlayerBinder: entra con translationY de 16dp (220ms) y al ocultar
        // desaparece al instante (isVisible = false).
        enter = fadeIn(tween(220)) + slideInVertically(tween(220)) { with(density) { 16.dp.roundToPx() } },
        exit = ExitTransition.None,
        modifier = Modifier.fillMaxWidth(),
    ) {
        val current = info ?: return@AnimatedVisibility
        Row(
            modifier = Modifier
                .fillMaxWidth()
                // Márgenes del <include> en fragment_downloads.xml: 8dp a los lados y 4dp
                // arriba/abajo, DENTRO del AnimatedVisibility para que sin sesión TTS no
                // quede ningún fantasma (un include gone no ocupa nada).
                .padding(horizontal = 8.dp, vertical = 4.dp)
                .height(56.dp)
                .shadow(elevation = 8.dp, shape = RoundedCornerShape(16.dp), clip = false)
                .clip(RoundedCornerShape(16.dp))
                .background(colors.primaryGrayBackground)
                .clickable { TTSGlobalState.openReader(context) }
                // Brillo sutil de izquierda a derecha (tts_mini_player_sheen)
                .drawBehind {
                    drawRect(
                        Brush.horizontalGradient(
                            listOf(Color(0x22FFFFFF), Color(0x00FFFFFF))
                        )
                    )
                }
                .padding(start = 8.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Portada del libro (ttsMiniPlayerCover) sobre la tarjeta de relleno de 40dp
            Box(
                Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.boxItemBackground),
                contentAlignment = Alignment.Center,
            ) {
                if (current.poster != null) {
                    Image(
                        bitmap = current.poster.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(
                        painterResource(R.drawable.ic_baseline_collections_bookmark_24),
                        contentDescription = null,
                        tint = colors.grayTextColor,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            Column(
                Modifier
                    .weight(1f)
                    .padding(start = 12.dp, end = 4.dp),
            ) {
                Text(
                    text = current.bookTitle,
                    color = colors.textColor,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = AppFontFamily,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val chapter = current.chapterTitle?.asStringNull(context)
                if (!chapter.isNullOrBlank()) {
                    Text(
                        text = chapter,
                        color = colors.grayTextColor,
                        fontSize = 12.sp,
                        fontFamily = AppFontFamily,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 1.dp),
                    )
                }
            }

            MiniPlayerIcon(
                res = R.drawable.ic_baseline_fast_rewind_24,
                desc = stringResource(R.string.tts_mini_player_backward),
                tint = colors.textColor,
                size = 40.dp,
                onClick = { TTSGlobalState.skipBackward() },
            )
            // Botón redondo de play/pausa (tts_mini_player_play_bg: círculo colorPrimary
            // con ripple #40FFFFFF, no el flash opaco global)
            val playInteraction = remember { MutableInteractionSource() }
            val playPressed by playInteraction.collectIsPressedAsState()
            Box(
                Modifier
                    .padding(horizontal = 2.dp)
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(colors.colorPrimary)
                    .clickable(
                        interactionSource = playInteraction,
                        indication = null,
                        onClick = { TTSGlobalState.playPause() }
                    )
                    .then(
                        if (playPressed) Modifier.drawBehind { drawCircle(Color(0x40FFFFFF)) }
                        else Modifier
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painterResource(
                        if (current.status == TTSHelper.TTSStatus.IsRunning) {
                            R.drawable.ic_baseline_pause_24
                        } else {
                            R.drawable.ic_baseline_play_arrow_24
                        }
                    ),
                    contentDescription = stringResource(R.string.tts_mini_player_play_pause),
                    // app:tint="?attr/white": el blanco del tema (negro en LightMode)
                    tint = colors.white,
                    modifier = Modifier.size(24.dp),
                )
            }
            MiniPlayerIcon(
                res = R.drawable.ic_baseline_fast_forward_24,
                desc = stringResource(R.string.tts_mini_player_forward),
                tint = colors.textColor,
                size = 40.dp,
                onClick = { TTSGlobalState.skipForward() },
            )
            MiniPlayerIcon(
                res = R.drawable.ic_baseline_stop_24,
                desc = stringResource(R.string.tts_mini_player_stop),
                tint = colors.grayTextColor,
                // ImageButton de 36dp con padding 9dp: el icono de 24dp se dibuja a 18dp
                size = 36.dp,
                iconSize = 18.dp,
                onClick = { TTSGlobalState.stop() },
            )
        }
    }
}

/** ImageButton del mini reproductor (selectableItemBackgroundBorderless). */
@Composable
private fun MiniPlayerIcon(
    res: Int,
    desc: String,
    tint: Color,
    size: Dp,
    iconSize: Dp = 24.dp,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .size(size)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painterResource(res),
            contentDescription = desc,
            tint = tint,
            modifier = Modifier.size(iconSize),
        )
    }
}
