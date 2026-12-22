@file:OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)

package com.lagradost.quicknovel.ui.compose.busqueda

import android.content.res.Configuration
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Text
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.preference.PreferenceManager
import com.lagradost.quicknovel.DataStore.setKey
import com.lagradost.quicknovel.HomePageList
import com.lagradost.quicknovel.MainAPI
import com.lagradost.quicknovel.PROVIDER_ORDER
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.SearchResponse
import com.lagradost.quicknovel.mvvm.Resource
import com.lagradost.quicknovel.ui.compose.AppNav
import com.lagradost.quicknovel.ui.compose.QNTheme
import com.lagradost.quicknovel.ui.compose.common.EmptyState
import com.lagradost.quicknovel.ui.compose.common.ErrorState
import com.lagradost.quicknovel.ui.compose.common.LoadingLine
import com.lagradost.quicknovel.ui.compose.common.LoadingPulse
import com.lagradost.quicknovel.ui.compose.common.PosterImage
import com.lagradost.quicknovel.ui.home.HomeViewModel
import com.lagradost.quicknovel.ui.search.SearchViewModel
import com.lagradost.quicknovel.util.UIHelper.hideKeyboard
import kotlinx.coroutines.launch

// ============================================================================
// Pantalla "Buscar" (migración de SearchFragment + SearchAdapter +
// ParentItemAdapter + HomeChildItemAdapter + BrowseAdapter a Compose).
//
// Comportamiento reproducido del original:
//  - Barra de búsqueda redondeada con lupa, spinner mientras carga y botón de
//    limpiar (search_loading_bar / search_close_btn del SearchView legacy).
//  - Sin búsqueda activa: parrilla de proveedores reordenable manteniendo
//    pulsado (BrowseAdapter con dragEnabled), guardando el orden en
//    PROVIDER_ORDER y abriendo cada proveedor con routeExplorar.
//  - Búsqueda avanzada ("advanced_search" de SharedPreferences): resultados
//    agrupados por proveedor (search_master_recycler), cada grupo con su fila
//    horizontal de tarjetas (home_result_grid) y botón "más info" que abre el
//    bottom sheet con TODOS los resultados del proveedor (loadHomepageList).
//  - Búsqueda normal: parrilla plana intercalada (search_all_recycler).
//  - Click en resultado -> ficha (routeResultado); pulsación larga -> vista
//    previa legacy (viewModel.showMetadata -> MainActivity.loadPreviewPage).
//
// NOTA: en este fork el SearchFragment ya NO tiene filtros de proveedor ni
// selector de densidad (compacta/súper compacta): SearchFiltersDialog solo se
// usa desde MainPageFragment y filter_bottom_sheet.xml /
// search_result_compact.xml / search_result_super_compact.xml son layouts
// muertos sin referencias. Por eso no se inventa aquí UI sin lógica detrás.
// ============================================================================

/** Texto del estado vacío. No existe en strings.xml -> literal en inglés (ver informe). */
private const val NO_RESULTS_TEXT = "No results found"

/** Estado del arrastre para reordenar proveedores (equivalente al ItemTouchHelper de BrowseAdapter). */
private class ProviderDragState {
    var draggingIndex by mutableIntStateOf(-1)
    var dragPoint by mutableStateOf(Offset.Zero)
    val bounds = mutableMapOf<Int, Rect>()
}

@Composable
fun BusquedaScreen(
    /** Consulta con la que llegar ya lanzada (búsqueda por título original / migración). */
    initialQuery: String? = null,
    viewModel: SearchViewModel = viewModel(),
    homeViewModel: HomeViewModel = viewModel()
) {
    val colors = QNTheme.colors
    val context = LocalContext.current
    val view = LocalView.current
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    // Span fijo igual que SearchFragment.fixLayout: 6 en horizontal, 3 en vertical
    val spanCount = if (isLandscape) 6 else 3

    val searchResponse by viewModel.searchResponse.observeAsState()
    val currentSearch by viewModel.currentSearch.observeAsState()
    val providers by homeViewModel.homeApis.observeAsState()

    // Ajuste "advanced_search" (SharedPreferences por defecto, como el fragment original).
    val isAdvancedSearch = remember {
        PreferenceManager.getDefaultSharedPreferences(context)
            .getBoolean("advanced_search", true)
    }

    var query by rememberSaveable { mutableStateOf("") }
    var lastQuery by rememberSaveable { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }

    // Grupo de un proveedor mostrado en el bottom sheet ("mostrar más")
    var expandedGroup by remember { mutableStateOf<HomePageList?>(null) }

    // El original abría el teclado al entrar (SOFT_INPUT_STATE_VISIBLE): FocusRequester
    LaunchedEffect(Unit) { focusRequester.requestFocus() }

    // Consulta inicial (equivalente a SearchFragment ARG_QUERY): llega ya lanzada
    LaunchedEffect(initialQuery) {
        val q = initialQuery?.trim().orEmpty()
        if (q.isNotBlank()) {
            query = q
            lastQuery = q
            viewModel.search(q)
        }
    }

    val submitSearch: (String) -> Unit = { text ->
        lastQuery = text
        // igual que SearchView: al lanzar la búsqueda el teclado se cierra
        hideKeyboard(view)
        viewModel.search(text)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.primaryBlackBackground)
    ) {
        SearchBarRow(
            query = query,
            isLoading = searchResponse is Resource.Loading,
            onQueryChange = { newQuery ->
                query = newQuery
                // mismo listener del SearchView: al vaciar el texto se limpia la búsqueda
                if (newQuery.isEmpty()) viewModel.clearSearch()
            },
            onSubmit = submitSearch,
            onClear = {
                query = ""
                viewModel.clearSearch()
            },
            focusRequester = focusRequester,
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.primaryGrayBackground)
                .statusBarsPadding()
                .padding(10.dp)
        )

        val response = searchResponse

        // Grupos por proveedor: misma transformación que hacía el fragment con currentSearch
        val groups: List<HomePageList> = currentSearch?.map { ongoing ->
            val value = (ongoing.data as? Resource.Success<*>)?.value
            HomePageList(ongoing.apiName, value as? List<SearchResponse> ?: emptyList())
        } ?: emptyList()

        val flatResults: List<SearchResponse> =
            (response as? Resource.Success<*>)?.value as? List<SearchResponse> ?: emptyList()

        when {
            // Sin búsqueda activa: parrilla de proveedores reordenable (BrowseAdapter)
            response == null -> {
                val apiList = providers
                if (apiList == null) {
                    // El RecyclerView original simplemente está vacío mientras carga
                    Box(Modifier.fillMaxSize())
                } else {
                    ProviderGrid(
                        providers = apiList,
                        spanCount = spanCount,
                        onProviderClick = { api ->
                            AppNav.navigate(AppNav.routeExplorar(api.name))
                        },
                        onOrderChanged = { ordered ->
                            // mismo guardado del orden que en Explorar
                            context.setKey(PROVIDER_ORDER, ordered.map { it.name })
                        }
                    )
                }
            }

            // Búsqueda avanzada: resultados separados por proveedor (search_master_recycler)
            isAdvancedSearch -> when {
                groups.isNotEmpty() -> GroupedResults(
                    groups = groups,
                    onOpenResult = { card -> AppNav.navigate(AppNav.routeResultado(card.url, card.apiName)) },
                    onShowMetadata = { card -> viewModel.showMetadata(card) },
                    onMoreInfo = { group -> expandedGroup = group }
                )

                // Igual que el fragment original: mientras carga, en fallo y sin
                // resultados la pantalla simplemente se queda en blanco.
                response is Resource.Loading -> Box(Modifier.fillMaxSize())

                response is Resource.Failure -> Box(Modifier.fillMaxSize())

                else -> Box(Modifier.fillMaxSize())
            }

            // Búsqueda normal: parrilla plana intercalada (search_all_recycler)
            else -> when {
                flatResults.isNotEmpty() -> SearchResultsGrid(
                    items = flatResults,
                    spanCount = spanCount,
                    onOpenResult = { card -> AppNav.navigate(AppNav.routeResultado(card.url, card.apiName)) },
                    onShowMetadata = { card -> viewModel.showMetadata(card) }
                )

                // Igual que el fragment original: mientras carga, en fallo y sin
                // resultados la pantalla simplemente se queda en blanco.
                response is Resource.Loading -> Box(Modifier.fillMaxSize())

                response is Resource.Failure -> Box(Modifier.fillMaxSize())

                else -> Box(Modifier.fillMaxSize())
            }
        }
    }

    // Bottom sheet con TODOS los resultados de un proveedor (SearchFragment.loadHomepageList)
    expandedGroup?.let { group ->
        ProviderResultsSheet(
            list = group,
            spanCount = spanCount,
            onOpenResult = { card -> AppNav.navigate(AppNav.routeResultado(card.url, card.apiName)) },
            onShowMetadata = { card -> viewModel.showMetadata(card) },
            onDismiss = { expandedGroup = null }
        )
    }
}

// ----------------------------------------------------------------------------
// Barra de búsqueda (fragment_search.xml)
// ----------------------------------------------------------------------------

@Composable
private fun SearchBarRow(
    query: String,
    isLoading: Boolean,
    onQueryChange: (String) -> Unit,
    onSubmit: (String) -> Unit,
    onClear: () -> Unit,
    focusRequester: FocusRequester,
    modifier: Modifier = Modifier
) {
    val colors = QNTheme.colors
    Row(
        modifier = modifier
            // píldora redondeada = @drawable/search_background (25dp, iconGrayBackground)
            .clip(RoundedCornerShape(25.dp))
            .background(colors.iconGrayBackground)
            .height(40.dp)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            painter = painterResource(R.drawable.search_icon),
            contentDescription = null,
            tint = colors.white,
            // searchMagIcon.scaleX/Y = 0.65 sobre 24dp ≈ 16dp
            modifier = Modifier.size(16.dp)
        )
        Box(modifier = Modifier.weight(1f).padding(horizontal = 8.dp)) {
            if (query.isEmpty()) {
                Text(
                    text = stringResource(R.string.search_hint),
                    color = colors.grayTextColor,
                    // textAppearanceMediumInverse del SearchAutoComplete
                    fontSize = 18.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                textStyle = TextStyle(color = colors.textColor, fontSize = 18.sp),
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onSubmit(query) }),
                cursorBrush = SolidColor(colors.colorPrimary),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester)
            )
        }
        // search_loading_bar (spinner dentro de la barra) / search_close_btn (limpiar)
        if (isLoading) {
            CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                color = colors.white,
                strokeWidth = 2.dp
            )
        } else if (query.isNotEmpty()) {
            IconActionClose(onClear)
        }
    }
}

@Composable
private fun IconActionClose(onClear: () -> Unit) {
    val colors = QNTheme.colors
    Icon(
        // search_close_btn del SearchView (ic_sharp_clear en el proyecto)
        painter = painterResource(R.drawable.ic_sharp_clear_24),
        contentDescription = "Clear query",
        tint = colors.textColor,
        modifier = Modifier
            .size(20.dp)
            .combinedClickable(onClick = onClear)
    )
}

// ----------------------------------------------------------------------------
// Parrilla de proveedores (BrowseAdapter + browse_list_compact.xml)
// ----------------------------------------------------------------------------

@Composable
private fun ProviderGrid(
    providers: List<MainAPI>,
    spanCount: Int,
    onProviderClick: (MainAPI) -> Unit,
    onOrderChanged: (List<MainAPI>) -> Unit
) {
    // Lista editable local: el arrastre mueve items en caliente, igual que BrowseAdapter
    val items = remember(providers) { providers.toMutableStateList() }
    val dragState = remember { ProviderDragState() }

    LazyVerticalGrid(
        columns = GridCells.Fixed(spanCount),
        modifier = Modifier.fillMaxSize(),
        // home_browselist: solo 5dp lateral, sin padding vertical
        contentPadding = PaddingValues(horizontal = 5.dp)
    ) {
        itemsIndexed(items, key = { _, api -> api.name }) { index, provider ->
            ProviderItem(
                index = index,
                provider = provider,
                dragState = dragState,
                onProviderClick = { onProviderClick(provider) },
                onMove = { from, to -> items.add(to, items.removeAt(from)) },
                onOrderFinished = { onOrderChanged(items.toList()) }
            )
        }
    }
}

@Composable
private fun ProviderItem(
    index: Int,
    provider: MainAPI,
    dragState: ProviderDragState,
    onProviderClick: () -> Unit,
    onMove: (Int, Int) -> Unit,
    onOrderFinished: () -> Unit
) {
    val colors = QNTheme.colors
    // rememberUpdatedState: los callbacks del gesto se crean una sola vez,
    // así el índice leído dentro del gesto siempre es el actual.
    val currentIndex by rememberUpdatedState(index)
    val currentMove by rememberUpdatedState(onMove)
    val currentFinished by rememberUpdatedState(onOrderFinished)

    Column(
        modifier = Modifier
            .padding(2.dp)
            .clip(RoundedCornerShape(5.dp))
            .background(colors.iconGrayBackground)
            .combinedClickable(onClick = onProviderClick)
            .onGloballyPositioned { coords ->
                dragState.bounds[currentIndex] = coords.boundsInWindow()
            }
            .graphicsLayer {
                val dragging = dragState.draggingIndex == index
                scaleX = if (dragging) 1.1f else 1f
                scaleY = if (dragging) 1.1f else 1f
                alpha = if (dragging) 0.85f else 1f
            }
            // Arrastrar manteniendo pulsado (isLongPressDragEnabled del ItemTouchHelper)
            .pointerInput(dragState) {
                detectDragGesturesAfterLongPress(
                    onDragStart = {
                        dragState.draggingIndex = currentIndex
                        dragState.dragPoint =
                            dragState.bounds[currentIndex]?.center ?: Offset.Zero
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        val from = dragState.draggingIndex
                        if (from >= 0) {
                            dragState.dragPoint += dragAmount
                            val target = dragState.bounds.entries
                                .filter { it.key != from }
                                .firstOrNull { it.value.contains(dragState.dragPoint) }
                                ?.key
                            if (target != null && target != from) {
                                currentMove(from, target)
                                dragState.draggingIndex = target
                            }
                        }
                    },
                    onDragEnd = {
                        dragState.draggingIndex = -1
                        currentFinished()
                    },
                    onDragCancel = { dragState.draggingIndex = -1 }
                )
            }
            .padding(vertical = 10.dp, horizontal = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // icono del proveedor sobre su color de fondo (browse_icon_background)
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(2.dp)) // CardView interior sin radio = 2dp
                .background(colorResource(provider.iconBackgroundId))
                .padding(5.dp)
        ) {
            provider.iconId?.let { iconRes ->
                Image(
                    painter = painterResource(iconRes),
                    contentDescription = stringResource(R.string.browse_list_icon),
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        Text(
            text = provider.name,
            color = colors.textColor,
            fontSize = 14.sp,
            textAlign = TextAlign.Center,
            // el TextView original no limita líneas: el nombre envuelve completo
            modifier = Modifier.padding(top = 5.dp)
        )
    }
}

// ----------------------------------------------------------------------------
// Resultados
// ----------------------------------------------------------------------------

/** Parrilla plana de resultados (SearchAdapter + search_result_grid.xml). */
@Composable
private fun SearchResultsGrid(
    items: List<SearchResponse>,
    spanCount: Int,
    onOpenResult: (SearchResponse) -> Unit,
    onShowMetadata: (SearchResponse) -> Unit
) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(spanCount),
        modifier = Modifier.fillMaxSize(),
        // search_all_recycler: 8dp lateral, 5dp arriba, nada abajo
        contentPadding = PaddingValues(start = 8.dp, top = 5.dp, end = 8.dp)
    ) {
        items(items) { item ->
            SearchResultCard(
                item = item,
                onOpen = { onOpenResult(item) },
                onShowMetadata = { onShowMetadata(item) }
            )
        }
    }
}

/** Tarjeta de resultado de la parrilla (search_result_grid.xml). */
@Composable
private fun SearchResultCard(
    item: SearchResponse,
    onOpen: () -> Unit,
    onShowMetadata: () -> Unit
) {
    val colors = QNTheme.colors
    // LinearLayout con margen 2dp; la CardView (solo la portada) lleva marginBottom 2dp
    Column(
        modifier = Modifier
            .padding(2.dp)
            .combinedClickable(
                onClick = onOpen,
                onLongClick = onShowMetadata
            )
    ) {
        // CardView de la portada: fondo primaryGrayBackground y radio 7dp
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 2.dp)
                .clip(RoundedCornerShape(7.dp))
                .background(colors.primaryGrayBackground)
                .aspectRatio(182f / 268f)
        ) {
            PosterImage(item.posterUrl, Modifier.fillMaxSize(), radius = 7.dp)
        }
        // texto DEBAJO de la tarjeta y sin fondo (13sp, minLines 2, centrado)
        Text(
            text = item.name,
            color = colors.textColor,
            fontSize = 13.sp,
            textAlign = TextAlign.Center,
            maxLines = 2,
            minLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(5.dp)
        )
    }
}

/** Resultados agrupados por proveedor (ParentItemAdapter + homepage_parent.xml). */
@Composable
private fun GroupedResults(
    groups: List<HomePageList>,
    onOpenResult: (SearchResponse) -> Unit,
    onShowMetadata: (SearchResponse) -> Unit,
    onMoreInfo: (HomePageList) -> Unit
) {
    val colors = QNTheme.colors
    LazyColumn(modifier = Modifier.fillMaxSize()) {
        items(groups, key = { it.name }) { group ->
            Column {
                // encabezado del proveedor + flecha "más info"
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .combinedClickable(onClick = { onMoreInfo(group) })
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = group.name,
                        color = colors.textColor,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    Icon(
                        painter = painterResource(R.drawable.ic_baseline_arrow_forward_24),
                        contentDescription = stringResource(R.string.home_more_info),
                        tint = colors.white, // el drawable lleva tint #FFFFFF
                        modifier = Modifier.size(30.dp)
                    )
                }
                // fila horizontal de tarjetas pequeñas (HomeChildItemAdapter)
                LazyRow {
                    items(group.list) { item ->
                        SearchChildCard(
                            item = item,
                            onOpen = { onOpenResult(item) },
                            onShowMetadata = { onShowMetadata(item) }
                        )
                    }
                }
            }
        }
    }
}

/** Tarjeta pequeña de la fila de un proveedor (home_result_grid.xml: 114x180 con título encima). */
@Composable
private fun SearchChildCard(
    item: SearchResponse,
    onOpen: () -> Unit,
    onShowMetadata: () -> Unit
) {
    val colors = QNTheme.colors
    // margen 2dp del item FUERA de la tarjeta (CardView fijo de 114x180)
    Box(
        modifier = Modifier
            .padding(2.dp)
            .width(114.dp)
            .height(180.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(colors.primaryBlackBackground)
            .combinedClickable(
                onClick = onOpen,
                onLongClick = onShowMetadata
            )
    ) {
        PosterImage(item.posterUrl, Modifier.fillMaxSize(), radius = 7.dp)
        // title_shadow.xml: degradado transparente -> primaryBlackBackground
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(50.dp)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, colors.primaryBlackBackground)
                    )
                )
        )
        Text(
            text = item.name,
            color = colors.textColor,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(5.dp)
        )
    }
}

// (los placeholders y estados de error se quitaron: el original muestra la pantalla en blanco)

// ----------------------------------------------------------------------------
// Bottom sheet "mostrar más" de un proveedor (home_episodes_expanded.xml)
// ----------------------------------------------------------------------------

@Composable
private fun ProviderResultsSheet(
    list: HomePageList,
    spanCount: Int,
    onOpenResult: (SearchResponse) -> Unit,
    onShowMetadata: (SearchResponse) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = QNTheme.colors
    val sheetState = rememberModalBottomSheetState()
    val scope = rememberCoroutineScope()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        // BottomSheetDialog de la app: rounded_dialog (primaryBlack, 16dp arriba)
        containerColor = colors.primaryBlackBackground,
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .combinedClickable(
                        onClick = {
                            // icono de "arrastrar hacia abajo" del sheet original
                            scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() }
                        }
                    )
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = list.name,
                    color = colors.textColor,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    painter = painterResource(R.drawable.ic_baseline_keyboard_arrow_down_24),
                    contentDescription = stringResource(R.string.home_expanded_hide),
                    tint = colors.white, // tint #FFFFFF del drawable
                    modifier = Modifier.size(30.dp)
                )
            }
            LazyVerticalGrid(
                columns = GridCells.Fixed(spanCount),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp),
                // el AutofitRecyclerView del sheet no tiene paddings
                contentPadding = PaddingValues(0.dp)
            ) {
                items(list.list) { item ->
                    SearchResultCard(
                        item = item,
                        onOpen = { onOpenResult(item) },
                        onShowMetadata = { onShowMetadata(item) }
                    )
                }
            }
        }
    }
}