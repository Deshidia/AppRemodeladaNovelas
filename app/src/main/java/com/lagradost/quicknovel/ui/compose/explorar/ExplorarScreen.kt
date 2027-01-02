package com.lagradost.quicknovel.ui.compose.explorar

import android.content.res.Configuration
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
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
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.viewmodel.compose.viewModel
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.crossfade
import com.lagradost.quicknovel.MainActivity
import com.lagradost.quicknovel.PageFilterGroup
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.SearchFilter
import com.lagradost.quicknovel.SearchFilterType
import com.lagradost.quicknovel.SearchResponse
import com.lagradost.quicknovel.mvvm.Resource
import com.lagradost.quicknovel.ui.UiImage
import com.lagradost.quicknovel.ui.compose.AppNav
import com.lagradost.quicknovel.ui.compose.AppFontFamily
import com.lagradost.quicknovel.ui.compose.common.LoadingPulse
import com.lagradost.quicknovel.ui.compose.QNTheme
import com.lagradost.quicknovel.ui.compose.biblioteca.LibraryTitleFontPaddingStyle
import com.lagradost.quicknovel.ui.compose.qnColorAttr
import com.lagradost.quicknovel.ui.mainpage.MainPageViewModel
import com.lagradost.quicknovel.ui.search.SearchFiltersDialog
import com.lagradost.quicknovel.util.Apis
import com.lagradost.quicknovel.util.SingleSelectionHelper.showDialog
import com.lagradost.quicknovel.util.UIHelper.hideKeyboard
import com.lagradost.quicknovel.widget.FilterCarouselView
import com.lagradost.quicknovel.widget.RankingFilterView

/**
 * EXPLORAR — migración de [com.lagradost.quicknovel.ui.mainpage.MainPageFragment].
 *
 * Reproduce la pestaña de un proveedor: barra superior con volver + buscador + abrir en
 * navegador, fila de desplegables General/Orden/Tag, desplegables propios del proveedor
 * (MainAPI.pageFilterGroups: RankingFilterView o FilterCarouselView nativos, tal como los
 * construye el fragment) y grid de novelas 3 columnas retrato / 6 apaisado con scroll
 * infinito y pulsación larga para la vista previa.
 *
 * El argumento [url] es en realidad el nombre del proveedor (MainPageFragment.newInstance
 * recibía "apiName"); si viene vacío se usa el primer proveedor con página principal activa.
 * Los valores 0 de [mainCategory]/[orderBy]/[tag] significan "primera opción del proveedor",
 * igual que los getInt(..., 0) del fragment original.
 */
@Composable
fun ExplorarScreen(url: String, mainCategory: Int = 0, orderBy: Int = 0, tag: Int = 0) {
    val colors = QNTheme.colors
    val context = LocalContext.current
    val viewModel: MainPageViewModel = viewModel()

    // El "url" de la ruta es el nombre del proveedor; vacío = modo por defecto del fragment
    // (el primer proveedor con página principal entre los idiomas activos).
    val apiName = remember(url) {
        if (url.isBlank()) {
            val langs = Apis.getApiProviderLangSettings()
            Apis.apis.firstOrNull { it.hasMainPage && langs.contains(it.lang) }?.name ?: url
        } else {
            url
        }
    }

    // Inicializa el ViewModel con los argumentos de la ruta (init ya es idempotente: hasInit).
    LaunchedEffect(apiName) {
        viewModel.init(apiName, mainCategory, orderBy, tag)
    }

    val cards by viewModel.currentCards.observeAsState()
    val loadingMore by viewModel.loadingMoreItems.observeAsState()
    val inSearch by viewModel.isInSearch.observeAsState()
    val currentMainCategory by viewModel.currentMainCategory.observeAsState()
    val currentOrderBy by viewModel.currentOrderBy.observeAsState()
    val currentTag by viewModel.currentTag.observeAsState()
    val filters by viewModel.currentFilters.observeAsState()

    val isSearching = inSearch == true
    val gridState = rememberLazyGridState()
    val spanCount = if (LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE) 6 else 3

    // Texto del buscador (el SearchView del fragment original conservaba el texto)
    var query by rememberSaveable { mutableStateOf("") }

    // ===== cabecera colapsable (scroll|enterAlways de las tres filas de la AppBar) =====
    // La barra del buscador, la fila de desplegables y la de filtros se esconden 1:1 al
    // scrollear hacia arriba y reaparecen con cualquier gesto hacia abajo.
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

    // Lista viva mientras hay una petición de "cargar más" en curso (equivale al isLoading
    // del scroll listener original; se libera cuando loadingMoreItems vuelve a false).
    var pendingLoadMore by remember { mutableStateOf(false) }
    LaunchedEffect(loadingMore) {
        if (loadingMore == false) pendingLoadMore = false
    }

    // Última posición visible: para replicar el chequeo dy > 0 del onScrolled original
    var lastLoadScrollIndex by remember { mutableStateOf(0) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.primaryBlackBackground)
    ) {
        // =================== cabecera colapsable ===================
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .layout { measurable, constraints ->
                    // como el AppBarLayout original: al colapsar libera su alto para la
                    // lista (scroll|enterAlways) desplazándose fuera de la pantalla
                    val p = measurable.measure(constraints)
                    headerHeightPx = p.height.toFloat()
                    val dy = headerOffsetPx.toInt().coerceAtMost(0)
                    layout(p.width, (p.height + dy).coerceAtLeast(0)) {
                        p.place(0, dy)
                    }
                }
                // (el offset ya lo aplica el place() de arriba; sumar graphicsLayer aquí
                // duplicaba la velocidad del colapso respecto al AppBarLayout original)
        ) {
        // =================== barra superior: volver + buscador + navegador ===================
        // (fragment_mainpage.xml: LinearLayout mainpage_toolbar, bg primaryGrayBackground,
        // padding 10dp, centrado verticalmente)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.primaryGrayBackground)
                .statusBarsPadding()
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // search_back: ImageView de 35dp con 5dp de padding y ripple sin borde
            ToolbarIcon(
                iconRes = R.drawable.ic_baseline_arrow_back_24,
                contentDescription = stringResource(R.string.change_providers_descript),
                onClick = {
                    if (isSearching) viewModel.switchToMain() else AppNav.goBack()
                }
            )

            // Campo de búsqueda redondeado (search_background: radio 25dp + iconGrayBackground)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 5.dp)
                    .height(40.dp)
                    .clip(RoundedCornerShape(25.dp))
                    .background(colors.iconGrayBackground)
            ) {
                // El SearchView interior mide 30dp de alto y deja 30dp a la derecha
                // para search_browse
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(end = 30.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // search_icon (tint ?attr/white): en el SearchView original el hueco del
                    // icono es search_mag_icon (32dp con marginLeft 8dp, tras paddingStart
                    // -10dp y marginLeft 8dp del frame) escalado 0.65 -> tinta de ≈16dp con
                    // centro a 22dp del borde; el texto arranca a 46dp (-10+8+8+32+8)
                    Icon(
                        painter = painterResource(R.drawable.search_icon),
                        contentDescription = null,
                        tint = colors.white,
                        modifier = Modifier
                            .padding(start = 12.dp)
                            .size(21.dp)
                    )

                    Box(modifier = Modifier.weight(1f)) {
                        if (query.isEmpty()) {
                            // queryHint original: "Search <apiName>…". El hint y el texto viven
                            // en el MISMO SearchAutoComplete: textAppearance del tema M3
                            // (textAppearanceSubtitle1 -> MaterialComponents.Subtitle1) =
                            // sans-serif (Roboto) 16sp, sin la fuente google_sans del tema
                            Text(
                                text = "${stringResource(R.string.search)} $apiName…",
                                color = colors.grayTextColor,
                                fontFamily = FontFamily.Default,
                                fontSize = 16.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .padding(start = 13.dp, end = 8.dp, top = 10.dp, bottom = 10.dp)
                            )
                        }
                        BasicTextField(
                            value = query,
                            onValueChange = { query = it },
                            // SearchAutoComplete: Roboto 16sp (textAppearanceSubtitle1), NO
                            // la fontFamily google_sans del tema (el estilo explicito gana)
                            textStyle = TextStyle(
                                color = colors.textColor,
                                fontFamily = FontFamily.Default,
                                fontSize = 16.sp
                            ),
                            // abc_text_cursor_material: cursor BLANCO de 2dp, siempre
                            cursorBrush = SolidColor(Color.White),
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(
                                onSearch = { viewModel.search(query) }
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 13.dp, end = 8.dp, top = 10.dp, bottom = 10.dp)
                        )
                    }

                    // abc_search_view.xml: la X (24dp + 8dp de padding a cada lado) cierra el
                    // search_edit_frame, que lleva margin 8dp -> centro a 30+8+8+12 = 58dp
                    // del borde derecho de la píldora.
                    Box(
                        modifier = Modifier
                            .padding(end = 8.dp)
                            .alpha(if (query.isNotEmpty() && cards !is Resource.Loading) 1f else 0f)
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_sharp_clear_24),
                            contentDescription = null,
                            // tint del search_close_btn del SearchView: colorControlNormal
                            // del tema (no fijo, cambia con el modo claro)
                            tint = Color(
                                LocalContext.current.qnColorAttr(
                                    android.R.attr.colorControlNormal,
                                    0xFFCAC4D0.toInt()
                                )
                            ),
                            modifier = Modifier
                                .clickable(enabled = query.isNotEmpty()) { query = "" }
                                .padding(horizontal = 8.dp)
                                .size(24.dp)
                        )
                    }
                }

                // Abrir la página actual del proveedor en el navegador (search_browse:
                // 35dp con 5dp de padding y 5dp de margen al borde)
                ToolbarIcon(
                    iconRes = R.drawable.ic_baseline_public_24,
                    contentDescription = stringResource(R.string.open_in_browser),
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 5.dp),
                    onClick = { viewModel.openInBrowser() }
                )

                // search_loading_bar: hijo extra del SearchView con marginStart -35dp:
                // su centro cae ≈55dp antes del borde derecho de la píldora (5dp a la
                // derecha de la X, que centra a 50dp)
                if (cards is Resource.Loading) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterEnd)
                            .offset(x = (-45).dp)
                            .size(20.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            color = colors.white,
                            // Widget.AppCompat.ProgressBar: aro blanco de ≈4dp de grosor
                            strokeWidth = 4.dp
                        )
                    }
                }
            }
        }

        // El contenido necesita el repo del ViewModel ya inicializado (cards deja de ser
        // null en cuanto init() lanza la primera carga). Mientras tanto, la cabecera se
        // queda solo con la barra del buscador y el resto vacío, igual que el fragment
        // antes de la primera observación. Sin esta guarda, los desplegables de abajo
        // tocan viewModel.api con el repo aún sin inicializar y la app crashea en la
        // primera composición (UninitializedPropertyAccessException).
        if (cards == null) {
            return@Column
        }

        // =================== fila de desplegables General / Orden / Tag ===================
        // (mainpage_sortby_holder: solo si el proveedor trae listas y no estamos buscando)
        val hasLegacySpinners = viewModel.api.mainCategories.isNotEmpty() ||
                viewModel.api.orderBys.isNotEmpty() ||
                viewModel.api.tags.isNotEmpty()

        if (!isSearching && hasLegacySpinners) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .background(colors.primaryGrayBackground),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val generalPair = currentMainCategory?.let { viewModel.api.mainCategories.getOrNull(it) }
                val orderPair = currentOrderBy?.let { viewModel.api.orderBys.getOrNull(it) }
                val tagPair = currentTag?.let { viewModel.api.tags.getOrNull(it) }

                if (generalPair != null) {
                    DropdownButton(
                        label = generalPair.first,
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 10.dp),
                        onClick = {
                            context.showDialog(
                                viewModel.api.mainCategories.map { it.first },
                                viewModel.currentMainCategory.value ?: -1,
                                context.getString(R.string.filter_dialog_general),
                                true,
                                {}
                            ) { selection -> viewModel.setMainCategory(selection) }
                        }
                    )
                }
                if (orderPair != null) {
                    DropdownButton(
                        label = orderPair.first,
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 10.dp),
                        onClick = {
                            context.showDialog(
                                viewModel.api.orderBys.map { it.first },
                                viewModel.currentOrderBy.value ?: -1,
                                context.getString(R.string.filter_dialog_order_by),
                                true,
                                {}
                            ) { selection -> viewModel.setOrderBy(selection) }
                        }
                    )
                }
                if (tagPair != null) {
                    DropdownButton(
                        label = tagPair.first,
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 10.dp),
                        onClick = {
                            context.showDialog(
                                viewModel.api.tags.map { it.first },
                                viewModel.currentTag.value ?: -1,
                                context.getString(R.string.filter_dialog_genre),
                                true,
                                {}
                            ) { selection -> viewModel.setTag(selection) }
                        }
                    )
                }
            }
        }

        // ============== desplegables propios del proveedor (pageFilterGroups) ==============
        // (mainpage_filter_holder: RankingFilterView nativo o carrusel de chips, la misma
        // decisión de MainPageFragment; los elegidores siguen siendo los diálogos legacy)
        if (!isSearching && viewModel.api.pageFilterGroups.isNotEmpty()) {
            val mainApi = viewModel.mainApi
            val groups = mainApi.pageFilterGroups
            val values = filters.orEmpty()

            // Ranobes declara los apartados «range» y «sort» de una sola elección: en vez
            // del carrusel genérico, el bloque «ranking-filter» de la web en nativo.
            val rangeFilter =
                mainApi.searchFilters.firstOrNull { it.key == "range" && it.type == SearchFilterType.SINGLE }
            val sortFilter =
                mainApi.searchFilters.firstOrNull { it.key == "sort" && it.type == SearchFilterType.SINGLE }
            val hasRanking = rangeFilter != null && sortFilter != null

            // El género convive con el ranking en el proveedor: desplegable aparte, debajo
            // del ranking y con su contador de opciones elegidas.
            val genreGroup = groups.firstOrNull { group ->
                group.filters.any { it.key == "genre" }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(colors.primaryGrayBackground)
                    .padding(start = 8.dp, top = 5.dp, end = 8.dp, bottom = 5.dp)
            ) {
                if (hasRanking) {
                    RankingFilterBlock(
                        rangeFilter = rangeFilter!!,
                        sortFilter = sortFilter!!,
                        values = values,
                        onSetFilters = { viewModel.setPageFilters(it) }
                    )

                    genreGroup?.let { group ->
                        val count = group.filters.sumOf { values[it.key].orEmpty().size }
                        GenreFilterChip(
                            label = if (count == 0) group.label else "${group.label} ($count)",
                            modifier = Modifier.padding(top = 4.dp),
                            onClick = {
                                SearchFiltersDialog.showGroup(
                                    context,
                                    mainApi,
                                    group,
                                    viewModel.currentFilters.value.orEmpty()
                                ) { newValues -> viewModel.setPageFilters(newValues) }
                            }
                        )
                    }
                } else if (genreGroup == null) {
                    // Proveedor con apartados propios pero sin el ranking (p. ej. NovelUpdates):
                    // carrusel de UNA fila con un chip por apartado + «Restablecer filtros».
                    FilterCarouselBlock(
                        groups = groups,
                        values = values,
                        onSetFilters = { viewModel.setPageFilters(it) },
                        onOpenGroup = { group ->
                            SearchFiltersDialog.showGroup(
                                context,
                                mainApi,
                                group,
                                viewModel.currentFilters.value.orEmpty()
                            ) { newValues -> viewModel.setPageFilters(newValues) }
                        }
                    )
                } else {
                    // Sin ranking pero con grupo de género: el fragment solo muestra el
                    // desplegable del género (el carrusel no se crea).
                    val group = genreGroup
                    val count = group.filters.sumOf { values[it.key].orEmpty().size }
                    GenreFilterChip(
                        label = if (count == 0) group.label else "${group.label} ($count)",
                        onClick = {
                            SearchFiltersDialog.showGroup(
                                context,
                                mainApi,
                                group,
                                viewModel.currentFilters.value.orEmpty()
                            ) { newValues -> viewModel.setPageFilters(newValues) }
                        }
                    )
                }
            }
        }
        } // fin de la cabecera colapsable

        // El contenido necesita el repo del ViewModel ya inicializado (cards deja de ser null
        // en cuanto init() lanza la primera carga). Mientras tanto, el área queda vacía como
        // el RecyclerView del fragment antes de la primera observación.
        val data = cards
        if (data == null) {
            Box(modifier = Modifier.fillMaxSize())
            return@Column
        }

        when (data) {
            is Resource.Loading -> {
                // Estado de carga inicial: el fragment oculta la lista (mainpageList.isInvisible)
                // y deja solo el spinner del buscador (search_loading_bar).
                Box(modifier = Modifier.fillMaxSize())
            }

            is Resource.Failure -> {
                // mainpage_loading_error: en el XML era layout_gravity="center" del
                // CoordinatorLayout COMPLETO, es decir centrado en TODA la pantalla con la
                // barra colapsable encima; el contenido Compose empieza tras la cabecera,
                // así que se sube media cabecera para volver al centro real.
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { translationY = -headerHeightPx / 2f }
                ) {
                    MainpageError(
                        message = data.errorString,
                        onRetry = {
                            // la misma load(0, ...) que repite la carga de la página 1
                            viewModel.load(
                                0,
                                viewModel.currentMainCategory.value,
                                viewModel.currentOrderBy.value,
                                viewModel.currentTag.value
                            )
                        },
                        onOpenInBrowser = { viewModel.openInBrowser() }
                    )
                }
            }

            is Resource.Success -> {
                val value = data.value
                if (value.items.isEmpty()) {
                    // El fragment original deja el área vacía, sin mensaje de "no data"
                    Box(modifier = Modifier.fillMaxSize())
                } else {
                    // Una nueva lista completa (pages == 1) vuelve arriba, como el
                    // scrollToPosition(0) del fragment.
                    LaunchedEffect(value.id) {
                        if (value.pages == 1) gridState.scrollToItem(0)
                    }

                    // Alto de la portada: MainAdapter usa (resView.itemWidth / 0.68), donde
                    // itemWidth es el ANCHO COMPLETO del RecyclerView dividido por columnas
                    // (AutofitRecyclerView no descuenta su padding), así que la portada es
                    // más alta que el ratio 0.68 de su propia columna.
                    val coverHeight =
                        (LocalConfiguration.current.screenWidthDp.toFloat() / spanCount /
                                CARD_ASPECT_RATIO).dp

                    // Scroll infinito: al ver el último item se pide la página siguiente
                    // con el mismo load(null, ...) del fragment original. El onScrolled del
                    // MainPageFragment exige dy > 0 (solo gesto hacia abajo): replicamos
                    // esa condición para no encadenar páginas con la lista quieta.
                    val lastVisibleIndex = gridState.layoutInfo.visibleItemsInfo
                        .lastOrNull()?.index ?: -1
                    val totalItems = gridState.layoutInfo.totalItemsCount
                    LaunchedEffect(lastVisibleIndex, value.id, loadingMore) {
                        val scrolledDown = lastVisibleIndex > lastLoadScrollIndex
                        lastLoadScrollIndex = lastVisibleIndex
                        if (scrolledDown &&
                            !isSearching &&
                            loadingMore != true &&
                            !pendingLoadMore &&
                            totalItems > 0 &&
                            lastVisibleIndex >= totalItems - 1
                        ) {
                            pendingLoadMore = true
                            viewModel.load(
                                null,
                                viewModel.currentMainCategory.value,
                                viewModel.currentOrderBy.value,
                                viewModel.currentTag.value
                            )
                        }
                    }

                    LazyVerticalGrid(
                        columns = GridCells.Fixed(spanCount),
                        state = gridState,
                        // paddingStart/End 8dp y paddingTop 5dp del AutofitRecyclerView
                        // (clipToPadding false); el margen de 2dp lo aporta cada item
                        contentPadding = PaddingValues(
                            start = 8.dp,
                            top = 5.dp,
                            end = 8.dp,
                            bottom = 0.dp
                        ),
                        modifier = Modifier
                            .fillMaxSize()
                            .nestedScroll(enterAlways)
                    ) {
                        items(value.items) { item ->
                            NovelaCard(item = item, coverHeight = coverHeight)
                        }

                        // Footer "cargando más" (LoadingBottomBinding del MainAdapter, con la
                        // misma altura de portada que fija su backgroundCard). En el original
                        // holder.view.root.isVisible = loadingItems: cuando no carga el item
                        // queda GONE (altura 0), la lista termina al ras de la última novela.
                        item {
                            if (loadingMore == true) {
                                LoadingPulse(
                                    modifier = Modifier
                                        // loading_bottom.xml: margen raíz 2dp + card
                                        // marginBottom 2dp = 4dp de aire inferior
                                        .padding(start = 2.dp, top = 2.dp, end = 2.dp, bottom = 4.dp)
                                        .fillMaxWidth()
                                        .height(coverHeight),
                                    radius = 7.dp
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Relación ancho/alto de la portada (itemWidth / 0.68 en MainAdapter; crop 182/268). */
private const val CARD_ASPECT_RATIO = 0.68f

/** Radio de las tarjetas (@dimen/roundedImageRadius). */
private const val CARD_RADIUS = 7

/**
 * Icono de la barra: réplica de los ImageView de 35dp con padding 5dp y
 * ?selectableItemBackgroundBorderless de fragment_mainpage.xml (ripple circular sin borde).
 */
@Composable
private fun ToolbarIcon(
    iconRes: Int,
    contentDescription: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val colors = QNTheme.colors
    val interaction = remember { MutableInteractionSource() }
    Box(
        modifier = modifier
            .size(35.dp)
            .clickable(
                interactionSource = interaction,
                indication = ripple(bounded = false),
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = contentDescription,
            tint = colors.iconColor,
            modifier = Modifier.size(25.dp)
        )
    }
}

/**
 * Tarjeta del grid: réplica de search_result_grid.xml (el layout que usa MainAdapter) —
 * portada a sangre con esquinas redondeadas de 7dp sobre ?attr/primaryGrayBackground y el
 * nombre DEBAJO de la portada (13sp, 2 líneas fijas, centrado, 5dp de padding); el item
 * lleva margen 2dp como el LinearLayout raíz del layout.
 * Click en la portada -> ficha (routeResultado); pulsación larga -> vista previa (popup legacy).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NovelaCard(item: SearchResponse, coverHeight: Dp) {
    val colors = QNTheme.colors
    val context = LocalContext.current
    val view = LocalView.current
    Column(modifier = Modifier.padding(2.dp)) {
        // backgroundCard: CardView con radio 7dp y fondo primaryGrayBackground; el click
        // y su ripple van solo sobre la portada (ImageView), como en el adapter.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(coverHeight)
                .clip(RoundedCornerShape(CARD_RADIUS.dp))
                .background(colors.primaryGrayBackground)
                .combinedClickable(
                    interactionSource = remember { MutableInteractionSource() },
                    // El click original va SOLO sobre el ImageView (MainAdapter), cuyo
                    // CardView nunca llega a estado pressed: sin ripple visible en el
                    // original, asi que aqui tampoco (indication = null)
                    indication = null,
                    onClick = { AppNav.navigate(AppNav.routeResultado(item.url, item.apiName)) },
                    onLongClick = {
                        hideKeyboard(view)
                        MainActivity.loadPreviewPage(item)
                    }
                )
        ) {
            // setImage(item.image) del adapter: UiImage con la url y sus cabeceras;
            // Bitmap y Drawable (iconos de proveedor) también se pintaban (UIHelper.setImage)
            when (val img = item.image) {
                is UiImage.Image -> {
                    val model = remember(img.url, img.headers) {
                        val builder = ImageRequest.Builder(context)
                            .data(img.url)
                            // el ImageLoader original usaba crossfade(200)
                            .crossfade(200)
                        builder.httpHeaders(
                            // mismas cabeceras que UiImage.setImage -> loadImage
                            NetworkHeaders.Builder().apply {
                                img.headers?.forEach { (name, value) -> set(name, value) }
                            }.build()
                        )
                        builder.build()
                    }
                    AsyncImage(
                        model = model,
                        contentDescription = stringResource(R.string.poster_descript),
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                }

                is UiImage.Bitmap -> Image(
                    bitmap = img.bitmap.asImageBitmap(),
                    contentDescription = stringResource(R.string.poster_descript),
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )

                is UiImage.Drawable -> Image(
                    painter = painterResource(img.resId),
                    contentDescription = stringResource(R.string.poster_descript),
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )

                null -> Unit
            }
        }

        // imageText: DEBAJO de la portada (no encima) — 13sp, minLines 2, centrado, 5dp.
        // El 7dp superior son los 2dp del card marginBottom + 5dp de padding del texto.
        // TextView sin lineHeight ni letterSpacing: sin este estilo el Text hereda el
        // lineHeight 24sp de bodyLarge y las 2 líneas quedan más separadas que el original.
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
                .padding(top = 7.dp, start = 5.dp, end = 5.dp, bottom = 5.dp)
        )
    }
}

/**
 * Desplegable de la fila General/Orden/Tag (estilo @style/DropdownButton del fork:
 * texto 15sp ?attr/textColor con la flecha blanca justo después del texto, como el
 * drawableEndCompat del TextView; ripple sin borde, 40dp de alto, padding 5dp).
 */
@Composable
private fun DropdownButton(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val colors = QNTheme.colors
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = modifier
            .height(40.dp)
            .clickable(
                interactionSource = interaction,
                indication = ripple(bounded = false),
                onClick = onClick
            )
            .padding(5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = colors.textColor,
            fontSize = 15.sp
        )
        Icon(
            painter = painterResource(R.drawable.arrow_drop_down_24px),
            contentDescription = null,
            tint = colors.white,
            modifier = Modifier.size(24.dp)
        )
    }
}

/**
 * Chip de género junto al ranking: réplica de view_page_filter_spinner.xml — el mismo
 * @style/DropdownButton pero ancho propio, sin márgenes laterales y con 12dp de
 * padding lateral.
 */
@Composable
private fun GenreFilterChip(
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val colors = QNTheme.colors
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = modifier
            .height(40.dp)
            .clickable(
                interactionSource = interaction,
                indication = ripple(bounded = false),
                onClick = onClick
            )
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            color = colors.textColor,
            fontSize = 15.sp
        )
        Icon(
            painter = painterResource(R.drawable.arrow_drop_down_24px),
            contentDescription = null,
            tint = colors.white,
            modifier = Modifier.size(24.dp)
        )
    }
}

/**
 * Bloque «ranking-filter» nativo (RankingFilterView) envuelto en AndroidView, exactamente
 * como lo construye MainPageFragment para proveedores con los filtros SINGLE «range» y
 * «sort» (p. ej. Ranobes). El widget conserva su look original: solo se le conectan las
 * señales y se repinta con los valores elegidos (observe(currentFilters) del fragment).
 */
@Composable
private fun RankingFilterBlock(
    rangeFilter: SearchFilter,
    sortFilter: SearchFilter,
    values: Map<String, List<String>>,
    onSetFilters: (Map<String, List<String>>) -> Unit
) {
    val context = LocalContext.current
    val currentValues by rememberUpdatedState(values)
    val currentOnSetFilters by rememberUpdatedState(onSetFilters)

    val view = remember {
        RankingFilterView(context).apply {
            onRangeSelected = { value ->
                currentOnSetFilters(currentValues + ("range" to listOf(value)))
            }
            onSortSelected = { value ->
                currentOnSetFilters(currentValues + ("sort" to listOf(value)))
            }
        }
    }

    AndroidView(factory = { view }, modifier = Modifier.fillMaxWidth())

    LaunchedEffect(values) {
        view.setData(
            ranges = rangeFilter.options.map { option ->
                val (title, small) = RankingFilterView.splitLabel(option.label)
                RankingFilterView.RankingOption(option.value, title, small)
            },
            sorts = sortFilter.options.map { option ->
                RankingFilterView.RankingOption(option.value, option.label)
            },
            sortLabel = sortFilter.label,
            selectedRange = values["range"]?.firstOrNull { it.isNotBlank() },
            selectedSort = values["sort"]?.firstOrNull { it.isNotBlank() },
            defaultRange = rangeFilter.defaultValue,
            defaultSort = sortFilter.defaultValue,
        )
    }
}

/**
 * Carrusel de filtros nativo (FilterCarouselView) envuelto en AndroidView, con las mismas
 * filas que construye MainPageFragment.categoryRows: un chip por apartado con el número de
 * opciones elegidas entre paréntesis y al final el chip «Restablecer filtros». El widget
 * repinta en sitio al cambiar los valores, sin saltar ni perder el scroll.
 */
@Composable
private fun FilterCarouselBlock(
    groups: List<PageFilterGroup>,
    values: Map<String, List<String>>,
    onSetFilters: (Map<String, List<String>>) -> Unit,
    onOpenGroup: (PageFilterGroup) -> Unit
) {
    val context = LocalContext.current
    val currentGroups by rememberUpdatedState(groups)
    val currentOnSetFilters by rememberUpdatedState(onSetFilters)
    val currentOnOpenGroup by rememberUpdatedState(onOpenGroup)

    val carousel = remember {
        FilterCarouselView(context).apply {
            onChipTapped = { chip ->
                when {
                    chip.isAction && chip.key == FilterCarouselView.ACTION_RESET ->
                        currentOnSetFilters(emptyMap())

                    !chip.isAction -> currentGroups
                        .firstOrNull { it.filters.first().key == chip.key }
                        ?.let { group -> currentOnOpenGroup(group) }
                }
            }
        }
    }

    AndroidView(factory = { carousel }, modifier = Modifier.fillMaxWidth())

    LaunchedEffect(values) {
        carousel.setRows(categoryRows(currentGroups, carousel.context, values))
    }
}

/**
 * La fila única del carrusel: un chip por apartado del proveedor, resaltado y con el
 * número de opciones elegidas entre paréntesis mientras lleve alguna, y al final el
 * chip «Restablecer filtros». Igual que MainPageFragment.categoryRows.
 */
private fun categoryRows(
    groups: List<PageFilterGroup>,
    context: android.content.Context,
    values: Map<String, List<String>>,
): List<FilterCarouselView.Row> {
    val chips = groups.map { group ->
        // El Y/O («combinar con») es cómo se combinan, no una elección: no cuenta.
        val count = group.filters
            .filter { it.type == SearchFilterType.MULTI }
            .sumOf { values[it.key].orEmpty().size }
        FilterCarouselView.Chip(
            key = group.filters.first().key,
            value = null,
            label = if (count == 0) group.label else "${group.label} ($count)",
            state = if (count == 0) {
                FilterCarouselView.STATE_OFF
            } else {
                FilterCarouselView.STATE_ON
            },
        )
    }
    return listOf(
        FilterCarouselView.Row(
            id = "apartados",
            label = null,
            chips = chips + FilterCarouselView.Chip(
                key = FilterCarouselView.ACTION_RESET,
                value = null,
                label = context.getString(R.string.search_filters_reset),
                isAction = true,
            ),
        )
    )
}

/**
 * mainpage_loading_error de fragment_mainpage.xml: columna centrada con el botón blanco
 * «Retry connection…» (@style/WhiteButton + icono autorenew), el negro «Open In Browser»
 * (@style/BlackButton + icono public) y el texto del error debajo.
 */
@Composable
private fun MainpageError(
    message: String,
    onRetry: () -> Unit,
    onOpenInBrowser: () -> Unit
) {
    val colors = QNTheme.colors
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        // @style/WhiteButton: fondo ?attr/textColor, texto/icono iconGrayBackground
        ErrorButton(
            text = stringResource(R.string.reload_error),
            iconRes = R.drawable.ic_baseline_autorenew_24,
            background = colors.textColor,
            content = colors.iconGrayBackground,
            stroke = colors.iconGrayBackground,
            modifier = Modifier.padding(5.dp),
            onClick = onRetry
        )
        // @style/BlackButton: fondo ?attr/iconGrayBackground, texto/icono textColor
        ErrorButton(
            text = stringResource(R.string.open_in_browser),
            iconRes = R.drawable.ic_baseline_public_24,
            background = colors.iconGrayBackground,
            content = colors.textColor,
            stroke = colors.textColor,
            modifier = Modifier.padding(5.dp),
            onClick = onOpenInBrowser
        )
        Text(
            text = message,
            color = colors.textColor,
            fontSize = 14.sp, // TextView sin textSize del XML original = 14sp
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(5.dp)
        )
    }
}

/**
 * MaterialButton de @style/NiceButton (40dp de alto, radio 4dp, 15sp en negrita, icono de
 * 20dp al inicio del texto con 8dp de separación, mínimo 200dp y margen 5dp) con el fondo,
 * la tinta y el borde de WhiteButton/BlackButton.
 */
@Composable
private fun ErrorButton(
    text: String,
    iconRes: Int,
    background: Color,
    content: Color,
    stroke: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Row(
        modifier = modifier
            .widthIn(min = 200.dp)
            .height(40.dp)
            .clip(RoundedCornerShape(4.dp))
            // NiceButton no define strokeWidth y MaterialButton trae 0 por defecto:
            // los botones del original NO tenian borde (strokeColor era decorativo,
            // solo aplicado en estado focused por outline_drawable_less)
            .background(background)
            .clickable(onClick = onClick)
            .padding(horizontal = 5.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            tint = content,
            modifier = Modifier.size(20.dp)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = text,
            color = content,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold
        )
    }
}
