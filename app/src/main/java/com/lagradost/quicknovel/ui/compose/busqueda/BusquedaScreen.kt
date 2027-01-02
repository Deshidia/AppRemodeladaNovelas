@file:OptIn(ExperimentalFoundationApi::class, ExperimentalMaterial3Api::class)

package com.lagradost.quicknovel.ui.compose.busqueda

import android.content.res.Configuration
import androidx.appcompat.R as AppCompatR
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.ripple
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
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
import com.lagradost.quicknovel.ui.compose.AppFontFamily
import com.lagradost.quicknovel.ui.compose.QNTheme
import com.lagradost.quicknovel.ui.compose.qnColorAttr
import com.lagradost.quicknovel.ui.compose.common.EmptyState
import com.lagradost.quicknovel.ui.compose.common.ErrorState
import com.lagradost.quicknovel.ui.compose.common.LoadingLine
import com.lagradost.quicknovel.ui.compose.common.LoadingPulse
import com.lagradost.quicknovel.ui.compose.common.PosterImage
import com.lagradost.quicknovel.ui.compose.common.ProviderDragGrid
import com.lagradost.quicknovel.ui.compose.common.rememberOrderedProviders
import com.lagradost.quicknovel.ui.compose.biblioteca.LibraryTitleFontPaddingStyle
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
    // Altura de la portada igual que el AutofitRecyclerView original:
    // itemWidth = ancho del recycler (CON sus paddings de 8dp incluidos) / columnas,
    // coverHeight = itemWidth / 0.68.
    val coverHeight: Dp = configuration.screenWidthDp.dp / spanCount / 0.68f

    val searchResponse by viewModel.searchResponse.observeAsState()
    val currentSearch by viewModel.currentSearch.observeAsState()
    // Orden re-aplicado desde PROVIDER_ORDER al (re)entrar: el homeApis del ViewModel
    // es lazy y sobrevive entre pestañas (saveState/restoreState), igual que en Explorar
    val providers = rememberOrderedProviders(
        homeViewModel.homeApis.observeAsState().value
    )

    // Ajuste "advanced_search" (SharedPreferences por defecto, como el fragment original).
    // SearchFragment además FORZABA el modo avanzado (agrupado por proveedor) cuando se
    // abría con una query pre-cargada (startQuery != null).
    val isAdvancedSearch = remember(initialQuery) {
        initialQuery != null ||
            PreferenceManager.getDefaultSharedPreferences(context)
                .getBoolean("advanced_search", true)
    }

    var query by rememberSaveable { mutableStateOf("") }
    var lastQuery by rememberSaveable { mutableStateOf("") }
    val focusRequester = remember { FocusRequester() }

    // Grupo de un proveedor mostrado en el bottom sheet ("mostrar más")
    var expandedGroup by remember { mutableStateOf<HomePageList?>(null) }

    // El original ponía SOFT_INPUT_STATE_VISIBLE en la ventana, pero el foco al mostrar el
    // fragment iba al RecyclerView de proveedores (focusableInTouchMode), NO al SearchView:
    // el teclado NO se abría al entrar a la pestaña, solo al tocar el campo. No pedimos
    // foco programático (con FocusRequester+show() el teclado salta al entrar = regresión).
    // Si la búsqueda llega ya lanzada (ARG_QUERY), el fragment escondía el teclado.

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

        // El RecyclerView del fragment original NO se vacía mientras carga ni en fallo:
        // los resultados anteriores (stale) siguen en pantalla hasta que llega el Success.
        val lastFlat = remember { mutableStateOf<List<SearchResponse>>(emptyList()) }
        val lastGroups = remember { mutableStateOf<List<HomePageList>>(emptyList()) }
        SideEffect {
            if (flatResults.isNotEmpty()) lastFlat.value = flatResults
            if (groups.isNotEmpty()) lastGroups.value = groups
        }
        val shownFlat = if (flatResults.isNotEmpty()) flatResults else lastFlat.value
        val shownGroups = if (groups.isNotEmpty()) groups else lastGroups.value

        when {
            // Sin búsqueda activa: parrilla de proveedores reordenable (BrowseAdapter)
            response == null -> {
                val apiList = providers
                if (apiList == null) {
                    // El RecyclerView original simplemente está vacío mientras carga
                    Box(Modifier.fillMaxSize())
                } else {
                    ProviderDragGrid(
                        apis = apiList,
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
                shownGroups.isNotEmpty() -> GroupedResults(
                    groups = shownGroups,
                    onOpenResult = { card -> AppNav.navigate(AppNav.routeResultado(card.url, card.apiName)) },
                    onShowMetadata = { card -> viewModel.showMetadata(card) },
                    onMoreInfo = { group -> expandedGroup = group }
                )
            // (las claves de los grupos van indexadas dentro de GroupedResults: dos
            // proveedores pueden compartir nombre y LazyColumn no admite claves repetidas)

                // Primera carga sin datos previos: pantalla en blanco, como el original
                else -> Box(Modifier.fillMaxSize())
            }

            // Búsqueda normal: parrilla plana intercalada (search_all_recycler)
            else -> when {
                shownFlat.isNotEmpty() -> SearchResultsGrid(
                    items = shownFlat,
                    spanCount = spanCount,
                    coverHeight = coverHeight,
                    onOpenResult = { card -> AppNav.navigate(AppNav.routeResultado(card.url, card.apiName)) },
                    onShowMetadata = { card -> viewModel.showMetadata(card) }
                )

                // Primera carga sin datos previos: pantalla en blanco, como el original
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
// Barra de búsqueda (fragment_search.xml): SearchView con el frame interior
// insetado 30dp del borde derecho (marginEnd=30dp) donde viven la X de limpiar
// y el spinner de carga.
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
            .height(40.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // search_icon: SearchView con paddingStart -10dp y hueco de 32dp
        // (search_mag_icon: 32dp + marginLeft 8dp tras los 8dp del edit frame):
        // el icono 24dp a escala 0.65 queda centrado a 22dp del borde izquierdo
        Icon(
            painter = painterResource(R.drawable.search_icon),
            contentDescription = null,
            tint = colors.white,
            modifier = Modifier
                .offset(x = 12.dp)
                .size(20.dp)
        )
        Box(modifier = Modifier.weight(1f).padding(start = 14.dp)) {
            if (query.isEmpty()) {
                Text(
                    text = stringResource(R.string.search_hint),
                    color = colors.grayTextColor,
                    // El hint y el texto viven en el MISMO SearchAutoComplete: la
                    // textAppearance del tema M3 (textAppearanceSubtitle1 ->
                    // MaterialComponents.Subtitle1) = sans-serif (Roboto) 16sp
                    fontFamily = FontFamily.Default,
                    fontSize = 16.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                textStyle = TextStyle(
                    color = colors.textColor,
                    fontFamily = FontFamily.Default,
                    fontSize = 16.sp
                ),
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    imeAction = ImeAction.Search,
                    // el SearchView de AppCompat imponía textNoSuggestions
                    autoCorrectEnabled = false
                ),
                keyboardActions = KeyboardActions(onSearch = { onSubmit(query) }),
                // abc_text_cursor_material: cursor BLANCO de 2dp, siempre
                cursorBrush = SolidColor(Color.White),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester)
            )
        }
        // abc_search_view.xml: search_close_btn = 24dp + padding 8dp a cada lado, al final
        // del search_edit_frame (margin 8dp) -> su centro queda a 30+8+8+12 = 58dp del
        // borde derecho de la píldora. El spinner (hijo del SearchView, marginStart -35dp
        // sobre un ancho de píldora-30dp) centra a 55dp: slot distinto, 3dp a la derecha.
        Box(
            modifier = Modifier
                .padding(end = 38.dp)
                .size(40.dp),
            contentAlignment = Alignment.Center
        ) {
            if (isLoading) {
                CircularProgressIndicator(
                    modifier = Modifier
                        .offset(x = 3.dp)
                        .size(20.dp),
                    color = colors.white,
                    // Widget.AppCompat.ProgressBar: aro blanco de ≈4dp de grosor
                    strokeWidth = 4.dp
                )
            } else if (query.isNotEmpty()) {
                IconActionClose(onClear)
            }
        }
    }
}

@Composable
private fun IconActionClose(onClear: () -> Unit) {
    Icon(
        // search_close_btn del SearchView (abc_ic_clear_material = 24dp); el tint del
        // icono original es colorControlNormal (attr de appcompat, se resuelve contra
        // el tema: #CAC4D0 en oscuro, #49454F en claro), no un color fijo
        painter = painterResource(R.drawable.ic_sharp_clear_24),
        contentDescription = "Clear query",
        tint = Color(
            LocalContext.current.qnColorAttr(
                AppCompatR.attr.colorControlNormal,
                0xFFCAC4D0.toInt()
            )
        ),
        modifier = Modifier
            .size(24.dp)
            .combinedClickable(onClick = onClear)
    )
}

// ----------------------------------------------------------------------------
// Resultados
// ----------------------------------------------------------------------------

/** Parrilla plana de resultados (SearchAdapter + search_result_grid.xml). */
@Composable
private fun SearchResultsGrid(
    items: List<SearchResponse>,
    spanCount: Int,
    coverHeight: Dp,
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
                coverHeight = coverHeight,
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
    coverHeight: Dp,
    onOpen: () -> Unit,
    onShowMetadata: () -> Unit
) {
    val colors = QNTheme.colors
    // LinearLayout con margen 2dp; SOLO la portada es clicable (SearchAdapter: el click
    // y el long-click están en el imageView, el título es inerte). El ripple era el
    // foreground borderless de la CardView (unbounded, colorControlHighlight opaco).
    Column(
        modifier = Modifier.padding(2.dp)
    ) {
        // CardView de la portada: fondo primaryGrayBackground y radio 7dp.
        // La altura la fijaba el AutofitRecyclerView: itemWidth / 0.68 con el ancho
        // COMPLETO del recycler (incluidos sus paddings), no el ancho de la celda.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 2.dp)
                .height(coverHeight)
                .clip(RoundedCornerShape(7.dp))
                .background(colors.primaryGrayBackground)
                .combinedClickable(
                    interactionSource = remember { MutableInteractionSource() },
                    // SearchAdapter pincha SOLO el ImageView: el CardView nunca llega a
                    // pressed y el foreground ripple nunca se ve -> sin ripple aqui
                    indication = null,
                    onClick = onOpen,
                    onLongClick = onShowMetadata
                )
        ) {
            PosterImage(
                item.posterUrl,
                Modifier.fillMaxSize(),
                radius = 7.dp,
                placeholderColor = colors.primaryGrayBackground
            )
        }
        // texto DEBAJO de la tarjeta y sin fondo (13sp, minLines 2, centrado).
        // imageText es match_parent con gravity=center: hace falta fillMaxWidth o los
        // títulos cortos quedan pegados a la izquierda. Y el TextView no define
        // lineHeight: sin este estilo el Text hereda el lineHeight 24sp de bodyLarge
        // y las dos líneas de un título quedan mucho más separadas que en el original.
        Text(
            text = item.name,
            color = colors.textColor,
            fontSize = 13.sp,
            fontFamily = AppFontFamily,
            // includeFontPadding del TextView original (mismo caso que los títulos de biblioteca)
            style = LibraryTitleFontPaddingStyle,
            textAlign = TextAlign.Center,
            maxLines = 2,
            minLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .padding(5.dp)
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
        // CLAVE ÚNICA CON ÍNDICE: dos proveedores pueden llamarse igual (misma API en dos
        // idiomas activos) y LazyColumn lanza «Key was already used» con claves repetidas.
        itemsIndexed(groups, key = { index, group -> "#$index-${group.name}" }) { _, group ->
            Column {
                // encabezado del proveedor + flecha "más info"
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        // selectableItemBackgroundBorderless del XML: ripple circular sin bordes
                        .combinedClickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = ripple(bounded = false, color = colors.textColor),
                            onClick = { onMoreInfo(group) }
                        )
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
                        // ImageView de 30dp de ancho con match_parent de alto: el vector de
                        // 24dp se dibuja con fitCenter a 24dp, su borde derecho queda a
                        // 5dp (marginEnd) + 3dp (centrado en la caja de 30) = 8dp del borde
                        modifier = Modifier
                            .padding(end = 8.dp)
                            .size(24.dp)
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
                interactionSource = remember { MutableInteractionSource() },
                // home_result_grid.xml: el ImageView lleva su PROPIO
                // android:foreground=?selectableItemBackgroundBorderless (y no
                // duplicateParentState), y es él quien recibe el click -> ripple
                // circular sin bordes sobre la tarjeta al pulsarla
                indication = ripple(bounded = false, color = colors.textColor),
                onClick = onOpen,
                onLongClick = onShowMetadata
            )
    ) {
        PosterImage(
            item.posterUrl,
            Modifier.fillMaxSize(),
            radius = 7.dp,
            placeholderColor = colors.primaryBlackBackground
        )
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
            // home_result_grid.xml usa @color/textColor (NO ?attr): #E9EAEE fijo incluso
            // en modo claro — el propio XML lo documenta
            color = Color(0xFFE9EAEE),
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            fontFamily = AppFontFamily,
            // TextView sin lineHeight ni letterSpacing (ver SearchResultCard)
            style = LibraryTitleFontPaddingStyle,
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
internal fun ProviderResultsSheet(
    list: HomePageList,
    spanCount: Int,
    onOpenResult: (SearchResponse) -> Unit,
    onShowMetadata: (SearchResponse) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = QNTheme.colors
    val sheetState = rememberModalBottomSheetState(
        // BottomSheetDialog: abría en peek (wrap_content) y se estiraba arrastrando
        skipPartiallyExpanded = false
    )
    val scope = rememberCoroutineScope()

    ModalBottomSheet(
        // BottomSheetDialog clásico: dim del 60 % de los diálogos, no el 32 % de M3
        scrimColor = Color.Black.copy(alpha = 0.6f),
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        dragHandle = null, // el sheet original no tenía handle de arrastre
        // BottomSheetDialog de la app: rounded_dialog (primaryBlack, 16dp arriba)
        containerColor = colors.primaryBlackBackground,
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    // selectableItemBackgroundBorderless del XML: ripple circular sin bordes
                    .combinedClickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = ripple(bounded = false, color = colors.textColor),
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
                    // ImageView 30dp con match_parent: el vector 24dp se dibuja a 24dp
                    // (fitCenter), borde derecho a 8dp del borde (marginEnd 5 + centrado 3)
                    modifier = Modifier
                        .padding(end = 8.dp)
                        .size(24.dp)
                )
            }
            LazyVerticalGrid(
                columns = GridCells.Fixed(spanCount),
                modifier = Modifier
                    .fillMaxWidth(),
                // el AutofitRecyclerView del sheet no tiene paddings
                contentPadding = PaddingValues(0.dp)
            ) {
                items(list.list) { item ->
                    SearchResultCard(
                        item = item,
                        // mismo cálculo de altura: ancho del sheet ≈ ancho de pantalla
                        coverHeight = LocalConfiguration.current.screenWidthDp.dp / spanCount / 0.68f,
                        onOpen = { onOpenResult(item) },
                        onShowMetadata = { onShowMetadata(item) }
                    )
                }
            }
        }
    }
}