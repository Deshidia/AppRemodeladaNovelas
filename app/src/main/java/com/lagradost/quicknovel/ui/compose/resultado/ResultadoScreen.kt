package com.lagradost.quicknovel.ui.compose.resultado

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lagradost.quicknovel.ui.compose.AppFontFamily
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LiveData
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import com.lagradost.quicknovel.DownloadProgressState
import com.lagradost.quicknovel.DownloadState
import com.lagradost.quicknovel.LoadResponse
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.StreamResponse
import com.lagradost.quicknovel.UserReview
import com.lagradost.quicknovel.mvvm.Resource
import com.lagradost.quicknovel.ui.LibraryCategoriesDialog
import com.lagradost.quicknovel.ui.LibraryListManager
import com.lagradost.quicknovel.ui.compose.QNTheme
import com.lagradost.quicknovel.ui.search.SearchViewModel
import com.lagradost.quicknovel.ui.compose.common.KeepSelectedTabVisible
import com.lagradost.quicknovel.ui.compose.common.LoadingLine
import com.lagradost.quicknovel.ui.compose.common.LoadingPulse
import com.lagradost.quicknovel.ui.result.ChapterFilterMethodType
import com.lagradost.quicknovel.ui.result.ResultViewModel
import com.lagradost.quicknovel.util.UIHelper
import kotlinx.coroutines.launch
import java.util.BitSet

/**
 * Pantalla "Resultado": la ficha de novela migrada de ResultFragment a Compose.
 *
 * Reutiliza [ResultViewModel] tal cual (una instancia propia por entrada del backstack,
 * igual que el fragment con viewModels()), los helpers legacy para diálogos y el menú de
 * descargas, y AppNav para navegar. La lógica de negocio NO está aquí: vive en el
 * ViewModel y en los objetos que ya existían.
 */

/** Id de la pestaña "Sustituir" (0 = Novela, 1 = Reseñas, 2 = Relacionado, 3 = Capítulos). */
private const val TAB_REPLACE = 4

/** Id de la pestaña "Capítulos" (mismo valor que los ids del TabLayout del fragment). */
private const val TAB_CHAPTERS = 3

/**
 * Entrada de la pantalla. [startAction] se guardaba en los argumentos del fragment
 * (newInstance) pero el fragment original NUNCA lo leía y ningún caller pasa un valor
 * distinto de 0, así que aquí se respeta igual: no cambia el comportamiento inicial.
 */
@Composable
fun ResultadoScreen(url: String, apiName: String, startAction: Int = 0) {
    val colors = QNTheme.colors
    // ViewModel propio de esta entrada del backstack (la actividad usa otra instancia
    // para su popup de vista previa; cada pantalla con la suya es lo correcto)
    val viewModel: ResultViewModel = viewModel()
    // ViewModel de búsqueda: solo para abrir las obras del autor (ver resultadoOpenAuthorWorks)
    val searchViewModel: SearchViewModel = viewModel()
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }

    // carga inicial (igual que onBindingCreated: solo si aún no hay nada cargado)
    LaunchedEffect(url, apiName) {
        if (viewModel.loadResponse.value == null) {
            viewModel.initState(apiName, url)
        }
    }

    // app oficial: con capítulos seleccionados, "atrás" limpia la selección;
    // sin selección, atrás sale de la ficha con el flujo normal de navegación
    val selection by viewModel.selectedChapters.observeAsState()
    BackHandler(enabled = selection?.isEmpty == false) {
        viewModel.clearChapterSelection()
    }

    // onResume del fragment: al volver del lector se repinta el estado de leído y se
    // vuelven a leer las listas de biblioteca (por si otra pantalla las cambió)
    var resumeTick by remember { mutableIntStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                if (viewModel.isResume) {
                    viewModel.isResume = false
                    resumeTick++ // fuerza recomposición de las filas de capítulos
                }
                viewModel.refreshReadStates()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val loadResponse by viewModel.loadResponse.observeAsState()

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.primaryBlackBackground)
    ) {
        when (val res = loadResponse) {
            null, is Resource.Loading -> {
                // El fragment OCULTA resultPosterBlur en Loading y Failure (isVisible=false
                // en ambos branches del observer): durante la carga y el error NO hay banda.
                ResultadoLoadingSkeleton()
                ResultadoBackButton(fade = 1f)
            }

            is Resource.Failure -> {
                ResultadoErrorLayout(
                    message = res.errorString,
                    onRetry = { viewModel.initState(apiName, url) },
                    onOpenInBrowser = { viewModel.openInBrowser() }
                )
                ResultadoBackButton(fade = 1f)
            }

            is Resource.Success -> ResultadoContent(
                viewModel = viewModel,
                searchViewModel = searchViewModel,
                res = res.value,
                resumeTick = resumeTick
            )
        }
    }
}

/**
 * LiveData puede reenviar el MISMO objeto mutado (BookDownloader2 emite su
 * DownloadProgressState editándolo in place, y ResultViewModel añade reseñas a la misma
 * ArrayList) y observeAsState salta los valores iguales al anterior: este tick crece en
 * cada dispatch para forzar recomposición, el equivalente del notifyDataSetChanged que
 * hacía el fragment.
 */
@Composable
private fun <T> liveDataTick(liveData: LiveData<T>): Int {
    var tick by remember { mutableIntStateOf(0) }
    DisposableEffect(liveData) {
        val observer = Observer<T> { _ -> tick++ }
        liveData.observeForever(observer)
        onDispose { liveData.removeObserver(observer) }
    }
    return tick
}

/**
 * Contenido con la ficha cargada: banner desenfocado, tarjeta de acciones y pestañas,
 * contenido según la pestaña, cabecera flotante que se desvanece al hacer scroll, cruz
 * de cierre y barra de selección múltiple de capítulos.
 */
@Composable
private fun ResultadoContent(
    viewModel: ResultViewModel,
    searchViewModel: SearchViewModel,
    res: LoadResponse,
    resumeTick: Int,
) {
    val colors = QNTheme.colors
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val density = LocalDensity.current

    val listState = rememberLazyListState()

    // El título de la cabecera se despliega al tocarlo (resultTitle del fragment); se
    // guarda fuera de la cabecera porque ella se desmonta al hacer scroll.
    var titleExpanded by rememberSaveable(res.name) { mutableStateOf(false) }

    // ==== estados observados (los mismos LiveData que observaba el fragment) ====
    val currentTabIndex by viewModel.currentTabIndex.observeAsState()
    val currentTabPosition by viewModel.currentTabPosition.observeAsState()
    val chapters by viewModel.chapters.observeAsState()
    val selection by viewModel.selectedChapters.observeAsState()
    val readStates by viewModel.readStates.observeAsState()
    val replacements by viewModel.replacements.observeAsState()
    val marksTick by viewModel.chapterReadMarksChanged.observeAsState()
    val namesTick by viewModel.chapterNamesChanged.observeAsState()

    // LiveData con objetos mutados in place: se leen por valor junto a un tick
    val downloadTick = liveDataTick(viewModel.downloadState)
    // COPIA por cada tick: BookDownloader2 cambia los campos de ESTE mismo objeto y el
    // ViewModel reemite la misma instancia. Con el strong skipping del compilador de
    // Compose los parámetros inestables se comparan por identidad, así que las filas de
    // capítulos y la pestaña Novela recibían siempre el mismo objeto y se saltaban su
    // recomposición: el "x/y", las barras de progreso, el botón de descarga y el
    // spinner del capítulo activo se quedaban congelados durante la descarga.
    // Una copia nueva en cada tick rompe esa igualdad y obliga a repintarlos.
    val downloadState: DownloadProgressState? = viewModel.downloadState.value?.copy()
    val reviewsTick = liveDataTick(viewModel.reviews)
    val reviews: Resource<ArrayList<UserReview>>? = viewModel.reviews.value

    // observe(downloadState) del fragment: al terminar la descarga con el filtro
    // "Descargado" activo se vuelve a ordenar la lista para incluir los nuevos
    LaunchedEffect(downloadTick) {
        val progressState = viewModel.downloadState.value ?: return@LaunchedEffect
        if (progressState.state == DownloadState.IsDone &&
            viewModel.chapterFilterMethodType == ChapterFilterMethodType.Downloaded
        ) {
            viewModel.reorderChapters()
        }
    }

    // versión agregada para repintar filas de capítulo (equivale a los notifyDataSetChanged
    // por chapterReadMarksChanged / chapterNamesChanged / onResume del fragment)
    val refreshTick = (marksTick ?: 0) + (namesTick ?: 0) + resumeTick

    // ==== pestañas (mismas reglas que newState del fragment) ====
    val tabs = remember(res) {
        buildList {
            add(0) // Novela
            if (viewModel.repo?.hasReviews == true) add(1)
            if (!res.related.isNullOrEmpty()) add(2)
            if (res is StreamResponse && res.data.isNotEmpty()) add(TAB_CHAPTERS)
            add(TAB_REPLACE)
        }
    }
    val tabIndex = currentTabIndex ?: 0
    val tabPosition = currentTabPosition ?: 0
    // La píldora y los textos de las pestañas se derivan SIEMPRE del id de la pestaña
    // activa (la misma fuente que decide el contenido), no de la posición LiveData por
    // separado: así el indicador nunca puede quedar en una pestaña distinta a la visible
    // (con el TabLayout de material, posición e id podían desincronizarse un frame).
    val selectedTabPosition = tabs.indexOf(tabIndex).takeIf { it >= 0 } ?: tabPosition

    // restaurar la pestaña guardada (el fragment buscaba la pestaña por id, no por posición)
    LaunchedEffect(Unit) {
        val target = viewModel.currentTabIndex.value ?: 0
        if (target != 0) {
            tabs.indexOf(target).takeIf { it >= 0 }?.let { viewModel.switchTab(target, it) }
        }
    }

    // las reglas "Sustituir" se cargan al llegar la ficha (viewModel.loadReplacements)
    LaunchedEffect(res) {
        viewModel.loadReplacements(res.name)
    }

    // app oficial: al salir de la pestaña de capítulos se limpia la selección
    LaunchedEffect(tabIndex) {
        if (tabIndex != TAB_CHAPTERS && viewModel.isSelectingChapters()) {
            viewModel.clearChapterSelection()
        }
    }

    // carga paginada de reseñas al llegar al final de la lista (como el scroll listener
    // del NestedScrollView). lastRequestedTotal evita repetir la petición mientras la
    // última no trajo nada nuevo.
    val lastVisibleIndex by remember {
        derivedStateOf {
            listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
        }
    }
    var lastRequestedTotal by remember { mutableIntStateOf(-1) }
    LaunchedEffect(lastVisibleIndex, tabIndex) {
        if (tabIndex != 1) return@LaunchedEffect
        val total = listState.layoutInfo.totalItemsCount
        if (total > 0 && lastVisibleIndex >= total - 2 && total != lastRequestedTotal) {
            lastRequestedTotal = total
            viewModel.loadMoreReviews()
        }
    }

    // ==== desvanecimientos por scroll (result_info_header y result_back) ====
    val headerFadeRangePx = with(density) { 170.dp.toPx() }
    val backFadeRangePx = with(density) { 140.dp.toPx() }

    // Alto de la pestaña Novela medido: para replicar updateScrollHeight() del fragment,
    // que daba a result_novel_holder un paddingBottom = pantalla - tarjeta de descarga,
    // de modo que el scroll SIEMPRE puede consumir el hueco de la cabecera y desvanecerla
    var novelTabHeightPx by remember { mutableIntStateOf(0) }
    // alto del bloque de la tarjeta por encima del contenido de la pestaña (fila de
    // acciones + pestañas): updateScrollHeight() del fragment restaba la TARJETA COMPLETA
    // (binding.resultDownloadCard.height), no solo el contenido de la pestaña
    var cardTopHeightPx by remember { mutableIntStateOf(0) }
    val screenHpx = with(density) {
        LocalConfiguration.current.screenHeightDp.dp.toPx()
    }
    val scrollYpx by remember {
        derivedStateOf {
            if (listState.firstVisibleItemIndex == 0) {
                listState.firstVisibleItemScrollOffset
            } else {
                Int.MAX_VALUE
            }
        }
    }
    val headerFade = if (scrollYpx == Int.MAX_VALUE) 0f
    else (1f - scrollYpx / headerFadeRangePx).coerceIn(0f, 1f)
    val backFade = if (scrollYpx == Int.MAX_VALUE) 0f
    else (1f - scrollYpx / backFadeRangePx).coerceIn(0f, 1f)

    Box(modifier = Modifier.fillMaxSize()) {
        // banda desenfocada de fondo (result_poster_blur), fija tras el contenido
        ResultadoBanner(
            image = res.image,
            modifier = Modifier.align(Alignment.TopCenter)
        )

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize()
        ) {
            // hueco superior donde flota la cabecera de la ficha (result_empty_view).
            // El fragment NO dejaba este View en 170dp secos: en onViewCreated hacía
            // resultEmptyView.topMargin += statusBarHeight (ResultFragment.kt ~1181), así
            // que el contenido empezaba a statusbar + 170dp y la cabecera flotante (que
            // baja statusbar + 10dp de margen y mide 150dp) conservaba su hueco de 10dp
            // sobre la tarjeta. Sin este statusBarsPadding la tarjeta sube un statusbar y
            // el texto "Último capítulo..." de la cabecera roza/solapa la tarjeta.
            item { Spacer(modifier = Modifier.statusBarsPadding().height(170.dp)) }

            // tarjeta de acciones + pestañas (result_download_card con @drawable/white_card:
            // primaryBlackBackground y esquinas superiores de 15dp sobre la banda desenfocada)
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .onSizeChanged { cardTopHeightPx = it.height }
                        .clip(RoundedCornerShape(topStart = 15.dp, topEnd = 15.dp))
                        .background(colors.primaryBlackBackground)
                ) {
                    ResultadoActionRow(
                        viewModel = viewModel,
                        readStates = readStates ?: emptySet(),
                        activity = activity
                    )
                    if (tabs.size > 1) {
                        ResultadoTabsRow(
                            tabs = tabs,
                            selectedPosition = selectedTabPosition,
                            onSelect = { id, position -> viewModel.switchTab(id, position) }
                        )
                    }
                }
            }

            when (tabIndex) {
                0 -> item {
                    Box(modifier = Modifier.fillMaxWidth().background(colors.primaryBlackBackground)) {
                        ResultadoNovelTab(
                            viewModel = viewModel,
                            searchViewModel = searchViewModel,
                            res = res,
                            downloadState = downloadState,
                            onContentMeasured = { novelTabHeightPx = it }
                        )
                    }
                }

                1 -> {
                    val reviewsState = reviews
                    if (reviewsState is Resource.Loading) {
                        item {
                            Box(modifier = Modifier.fillMaxWidth().background(colors.primaryBlackBackground)) {
                                ResultadoReviewsLoading()
                            }
                        }
                    } else {
                        val reviewsList: List<UserReview> =
                            if (reviewsState is Resource.Success) {
                                reviewsState.value
                            } else {
                                emptyList()
                            }
                        // sin estado vacío: el RecyclerView del fragment se quedaba en blanco
                        items(reviewsList) { review ->
                            Box(modifier = Modifier.fillMaxWidth().background(colors.primaryBlackBackground)) {
                                ResultadoReviewCard(
                                    review = review,
                                    // el RecyclerView está dentro de result_scroll_padding (10dp)
                                    modifier = Modifier.padding(horizontal = 10.dp)
                                )
                            }
                        }
                    }
                }

                2 -> item {
                    Box(modifier = Modifier.fillMaxWidth().background(colors.primaryBlackBackground)) {
                        ResultadoRelatedTab(related = res.related)
                    }
                }

                TAB_CHAPTERS -> {
                    item {
                        Box(modifier = Modifier.fillMaxWidth().background(colors.primaryBlackBackground)) {
                            ResultadoChaptersHeader(
                                viewModel = viewModel,
                                chapters = chapters
                            )
                        }
                    }
                    // paddingTop 5dp de chapter_list (fragment_result.xml)
                    item {
                        Box(modifier = Modifier.fillMaxWidth().background(colors.primaryBlackBackground)) {
                            Spacer(modifier = Modifier.height(5.dp))
                        }
                    }
                    val chaptersList: List<com.lagradost.quicknovel.ChapterData> =
                        chapters ?: emptyList()
                    // CLAVE ÚNICA: algunos proveedores devuelven capítulos con la misma URL
                    // repetida y LazyColumn lanza «Key was already used» al componer la pestaña
                    // (crash al abrir la ficha). El RecyclerView original aceptaba duplicados
                    // sin problema, así que la clave lleva el índice para ser única.
                    itemsIndexed(
                        chaptersList,
                        key = { index, chapter -> "#$index-${chapter.url}" }
                    ) { _, chapter ->
                        Box(modifier = Modifier.fillMaxWidth().background(colors.primaryBlackBackground)) {
                            ResultadoChapterRow(
                                viewModel = viewModel,
                                chapter = chapter,
                                selection = selection ?: BitSet(),
                                downloadState = downloadState,
                                refreshTick = refreshTick
                            )
                        }
                    }
                }

                TAB_REPLACE -> item {
                    Box(modifier = Modifier.fillMaxWidth().background(colors.primaryBlackBackground)) {
                        ResultadoReplaceTab(
                            viewModel = viewModel,
                            rules = replacements ?: emptyList()
                        )
                    }
                }
            }

            // aire al final del contenido. En la pestaña Novela el fragment original
            // ponía paddingBottom = pantalla - TARJETA COMPLETA (updateScrollHeight:
            // displayMetrics.heightPixels - binding.resultDownloadCard.height): con synopsis
            // corta el contenido igual supera la pantalla y la cabecera puede desvanecerse.
            // La tarjeta completa = fila de acciones + pestañas (cardTopHeightPx) + el
            // contenido de la pestaña (novelTabHeightPx); restar SOLO el contenido dejaba
            // ~145dp de aire de más al final de la ficha.
            item {
                Box(modifier = Modifier.fillMaxWidth().background(colors.primaryBlackBackground)) {
                    if (tabIndex == 0) {
                        val padDp = with(density) {
                            (screenHpx - novelTabHeightPx - cardTopHeightPx)
                                .coerceAtLeast(0f).toDp()
                        }
                        Spacer(modifier = Modifier.height(padDp))
                    } else {
                        Spacer(modifier = Modifier.height(24.dp))
                    }
                }
            }
        }

        // cabecera flotante (result_info_header): se desvanece al hacer scroll
        if (headerFade > 0f) {
            val statusText = res.status?.resource?.let { stringResource(it) }
            val cachedTotal = viewModel.storedTotalChapterCount() ?: 0
            val latestText = when {
                res !is StreamResponse -> null
                res.data.isNotEmpty() ->
                    stringResource(R.string.latest_format, res.data.last().name)
                cachedTotal <= 0 -> stringResource(R.string.no_chapters)
                // hay total guardado pero no se pudo cargar la lista: se oculta la línea
                else -> null
            }
            ResultadoInfoHeader(
                poster = res.image,
                title = res.name,
                // 19b7725: result_author mostraba el PROVEEDOR de la novela (repo.name),
                // no res.author; su pulsación larga abre la biblioteca filtrada por él
                provider = viewModel.repo?.name,
                status = statusText,
                latest = latestText,
                fade = headerFade,
                titleExpanded = titleExpanded,
                onTitleExpandedChange = { titleExpanded = it },
                onPosterClick = {
                    // la imagen se abre a pantalla completa al tocar la portada
                    res.image?.let { img ->
                        UIHelper.showImage(activity, img)
                    }
                },
                onTitleLongPress = {
                    // pulsación larga: buscar esta novela en otros proveedores por su
                    // título original (permite migrar)
                    resultadoSearchByOriginalTitle(activity, viewModel, res)
                },
                onProviderLongPress = {
                    // pulsación larga en el proveedor: biblioteca filtrada por él
                    viewModel.repo?.name?.let { provider ->
                        resultadoOpenLibraryFilteredByProvider(activity, provider)
                    }
                },
                modifier = Modifier.align(Alignment.TopCenter)
            )
        }

        // cruz de cierre (result_back)
        ResultadoBackButton(
            fade = backFade,
            modifier = Modifier.align(Alignment.TopEnd)
        )

        // barra de selección múltiple de capítulos (chapter_select_bar)
        val currentSelection = selection ?: BitSet()
        if (!currentSelection.isEmpty) {
            ResultadoChapterSelectionBar(
                viewModel = viewModel,
                selection = currentSelection,
                modifier = Modifier.align(Alignment.BottomCenter)
            )
        }

        // botón flotante de reseñas (reviews_fab): solo en esa pestaña, aparece al hacer scroll
        if (tabIndex == 1) {
            val fabRangePx = with(density) { 50.dp.toPx() }
            val fabAlpha = if (scrollYpx == Int.MAX_VALUE) 1f
            else (scrollYpx / fabRangePx).coerceIn(0f, 1f)
            if (fabAlpha > 0f) {
                val scope = rememberCoroutineScope()
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .navigationBarsPadding()
                        .padding(16.dp)
                        .alpha(fabAlpha)
                        // ExtendedFAB M3: píldora de 56dp con icono centrado (16dp de
                        // padding) y esquinas de 16dp, no un cuadrado de 48dp
                        .height(56.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(colors.primaryBlackBackground)
                        .clickable {
                            // vuelve arriba de la lista de reseñas (reviews_fab del fragment)
                            scope.launch { listState.animateScrollToItem(0) }
                        }
                        .padding(16.dp)
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_baseline_arrow_upward_24),
                        contentDescription = stringResource(R.string.reviews_to_top),
                        tint = colors.textColor,
                        modifier = Modifier.size(24.dp)
                    )
                }
            }
        }
    }
}

/**
 * Fila de acciones de la tarjeta (views_and_rating): Añadir a biblioteca (con el diálogo
 * legacy de categorías), Abrir en el navegador y Compartir.
 *
 * En el XML: result_scroll_padding aporta 10dp de padding superior y el CardView
 * views_and_rating añade 10dp de marginTop → 20dp por encima; 10dp por los lados.
 */
@Composable
private fun ResultadoActionRow(
    viewModel: ResultViewModel,
    readStates: Set<Int>,
    activity: android.app.Activity?,
) {
    val colors = QNTheme.colors
    val listName = LibraryListManager.describe(readStates)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            // 10dp de result_scroll_padding + 10dp de marginTop de views_and_rating
            .padding(start = 10.dp, end = 10.dp, top = 20.dp)
            .height(75.dp)
            .clip(RoundedCornerShape(15.dp))
            .background(colors.iconGrayBackground)
    ) {
        Row(
            modifier = Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ResultadoIconTextButton(
                text = listName ?: stringResource(R.string.bookmark),
                icon = {
                    Icon(
                        painter = painterResource(
                            if (listName == null) {
                                R.drawable.ic_baseline_bookmark_border_24
                            } else {
                                R.drawable.ic_baseline_bookmark_24
                            }
                        ),
                        contentDescription = null,
                        // drawableTint="?attr/white" del estilo TextButton
                        tint = colors.white,
                        modifier = Modifier.size(24.dp)
                    )
                },
                onClick = {
                    // mismo flujo: diálogo de categorías y luego bookmarkOrAskMigration
                    // (que pregunta duplicar/migrar si viene de la búsqueda por título original)
                    if (activity != null) {
                        LibraryCategoriesDialog.show(
                            activity,
                            viewModel.readStates.value ?: emptySet()
                        ) { states ->
                            viewModel.bookmarkOrAskMigration(states)
                        }
                    }
                },
                modifier = Modifier.weight(1f)
            )
            ResultadoIconTextButton(
                text = stringResource(R.string.open_in_browser),
                icon = {
                    Icon(
                        painter = painterResource(R.drawable.ic_baseline_public_24),
                        contentDescription = null,
                        tint = colors.white,
                        modifier = Modifier.size(24.dp)
                    )
                },
                onClick = { viewModel.openInBrowser() },
                modifier = Modifier.weight(1f)
            )
            ResultadoIconTextButton(
                text = stringResource(R.string.result_share),
                icon = {
                    Icon(
                        painter = painterResource(R.drawable.ic_outline_share_24),
                        contentDescription = null,
                        tint = colors.white,
                        modifier = Modifier.size(24.dp)
                    )
                },
                onClick = { viewModel.share() },
                modifier = Modifier.weight(1f)
            )
        }
    }
}

/** Título del recurso de cada pestaña por su id (novel / reviews / related / chapters / replace). */
private fun tabTitle(id: Int): Int = when (id) {
    0 -> R.string.novel
    1 -> R.string.reviews
    2 -> R.string.related
    TAB_CHAPTERS -> R.string.read_action_chapters
    else -> R.string.replace_tab
}

/**
 * Pestañas de la ficha, equivalentes al TabLayout del fragment: píldora blanca detrás del
 * texto de la pestaña seleccionada (Theme.Widget.Tabs con indicator_background).
 *
 * Igual que el TabLayout: 40dp de alto, modo scrollable con tabGravity="start" (tabMinWidth
 * 72dp), texto de 14sp (TabNoCaps: google_sans, sin mayúsculas) con 16dp por lado, indicador
 * de 30dp alto con radio 16dp (indicator_background) centrado.
 *
 * Está dibujado a mano (no M3 Tab) por dos motivos:
 *  1. El TabLayout original vive dentro de result_scroll_padding (10dp) y añade su propio
 *     paddingHorizontal de 5dp: la primera pestaña queda a 15dp del borde.
 *  2. El M3 Tab pinta un ripple/state layer propio a opacidad completa (el tema global
 *     eleva las alphas a 1f): al MANTENER pulsada una pestaña aparecía un bloque sólido
 *     encima que parecía una SEGUNDA selección junto a la píldora blanca. Aquí el único
 *     feedback de presión es un flash sutil de textColor al 10%, como en la barra inferior.
 */
@Composable
private fun ResultadoTabsRow(
    tabs: List<Int>,
    selectedPosition: Int,
    onSelect: (Int, Int) -> Unit,
) {
    val colors = QNTheme.colors
    val scroll = rememberScrollState()
    val density = LocalDensity.current

    // Ancho REAL de cada pestaña medido sobre la vista colocada (wrap_content con
    // minWidth 72dp = texto + 16dp por lado, igual que el TabLayout con tabMinWidth)
    val tabWidths = remember(tabs) {
        mutableStateListOf<Dp>().apply { repeat(tabs.size) { add(72.dp) } }
    }
    // Ancho visible de la tira: para desplazarla y que la pestaña activa quede a la vista.
    var viewportWidth by remember { mutableStateOf(0.dp) }
    // TabLayout original: con 5 pestañas (72dp mínimo cada una) la tira no cabe en una
    // pantalla de 360dp; el TabLayout desplazaba la fila para mostrar la pestaña elegida
    // y aquí, sin esto, al pasar a "Capítulos" o "Sustituir" la píldora quedaba fuera.
    KeepSelectedTabVisible(
        scroll = scroll,
        position = selectedPosition.toFloat(),
        tabWidths = tabWidths.toList(),
        viewportWidth = viewportWidth,
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            // result_scroll_padding (10dp) + paddingHorizontal del TabLayout (5dp)
            .padding(horizontal = 10.dp)
            .padding(top = 10.dp)
            .height(40.dp)
            .onGloballyPositioned { coords ->
                viewportWidth = with(density) { coords.size.width.toDp() }
            }
    ) {
        if (tabs.isEmpty()) return@Box
        // tabGravity="start": la fila empieza a la izquierda y se desplaza si no cabe
        Box(
            modifier = Modifier
                .horizontalScroll(scroll)
                .padding(horizontal = 5.dp)
        ) {
            // Píldora indicadora (indicator_background): 30dp de alto centrada en las
            // pestañas de 40dp; se desliza animada al cambiar de pestaña (~250ms,
            // igual que el deslizamiento del indicador del TabLayout).
            val widths = tabWidths.toList()
            val index = selectedPosition.coerceIn(0, widths.lastIndex.coerceAtLeast(0))
            val pillXRaw = widths.take(index).fold(0.dp) { acc, w -> acc + w }
            val pillWRaw = widths.getOrElse(index) { 72.dp }
            val animSpec = tween<Dp>(250, easing = FastOutSlowInEasing)
            val pillX by animateDpAsState(pillXRaw, animSpec, label = "tabPillX")
            val pillW by animateDpAsState(pillWRaw, animSpec, label = "tabPillW")
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .offset(x = pillX)
                    .width(pillW)
                    .height(30.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(colors.white)
            )

            Row {
                tabs.forEachIndexed { position, id ->
                    val isSelected = position == selectedPosition
                    val interaction = remember { MutableInteractionSource() }
                    val pressed by interaction.collectIsPressedAsState()
                    Box(
                        modifier = Modifier
                            .widthIn(min = 72.dp)
                            .height(40.dp)
                            .onGloballyPositioned { coords ->
                                val w = with(density) { coords.size.width.toFloat().toDp() }
                                if (position < tabWidths.size && tabWidths[position] != w) {
                                    tabWidths[position] = w
                                }
                            }
                            .clickable(
                                interactionSource = interaction,
                                // sin ripple de material: el flash de presión se dibuja a mano
                                indication = null
                            ) { onSelect(id, position) },
                        contentAlignment = Alignment.Center
                    ) {
                        // tabRippleColor=textColor del estilo, limitado a la pestaña y sutil:
                        // una pestaña pulsada NUNCA parece una segunda selección
                        if (pressed) {
                            Box(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(colors.textColor.copy(alpha = 0.10f))
                            )
                        }
                        Text(
                            text = stringResource(tabTitle(id)),
                            color = if (isSelected) {
                                colors.primaryBlackBackground
                            } else {
                                colors.textColor
                            },
                            // TabNoCaps: sin mayúsculas y con la fuente de la app
                            fontFamily = AppFontFamily,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Normal,
                            maxLines = 1,
                            // tabPaddingStart/End del estilo Theme.Widget.Tabs: 16dp
                            modifier = Modifier.padding(horizontal = 16.dp)
                        )
                    }
                }
            }
        }
    }
}

/**
 * Pantalla de carga (result_loading): esqueleto con la misma secuencia que el shimmer del
 * fragment (loading_downloads + loading_line + píldoras de 40dp + grupos de líneas),
 * con líneas de 15dp y separaciones de 15dp (loading_margin).
 */
@Composable
private fun ResultadoLoadingSkeleton() {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(start = 15.dp, end = 15.dp, top = 40.dp)
    ) {
        // 1. loading_downloads: póster 100x140 (loading_poster, radio 3dp) + columna
        //    (15dp izq, 50dp dcha) centrada con loading_line y loading_line_short (120dp);
        //    cada línea con marginBottom 15dp
        Column(modifier = Modifier.padding(bottom = 15.dp)) {
            Row {
                LoadingPulse(
                    modifier = Modifier
                        .width(100.dp)
                        .height(140.dp),
                    radius = 3.dp
                )
                Column(
                    modifier = Modifier
                        .padding(start = 15.dp, end = 50.dp)
                        .align(Alignment.CenterVertically),
                ) {
                    LoadingLine(modifier = Modifier.padding(bottom = 15.dp))
                    LoadingLine(modifier = Modifier.width(120.dp).padding(bottom = 15.dp))
                }
            }
        }
        // 2. loading_line
        LoadingLine(modifier = Modifier.padding(bottom = 15.dp))
        // 3. dos mitades, cada una con una loading_line_short (120dp) centrada
        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                LoadingLine(modifier = Modifier.width(120.dp).padding(bottom = 15.dp))
            }
            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.Center) {
                LoadingLine(modifier = Modifier.width(120.dp).padding(bottom = 15.dp))
            }
        }
        Spacer(modifier = Modifier.height(20.dp))
        // 4. loading_line_short2 (70dp) + 20dp + loading_line_short2 (70dp)
        Row {
            LoadingLine(modifier = Modifier.width(70.dp).padding(bottom = 15.dp))
            Spacer(modifier = Modifier.width(20.dp))
            LoadingLine(modifier = Modifier.width(70.dp).padding(bottom = 15.dp))
        }
        Spacer(modifier = Modifier.height(20.dp))
        // 5. grupo de líneas del XML: line + line + line_short(120) + View20 + short2(70)
        //    + line + line + line_short(120) + View20
        LoadingLine(modifier = Modifier.padding(bottom = 15.dp))
        LoadingLine(modifier = Modifier.padding(bottom = 15.dp))
        LoadingLine(modifier = Modifier.width(120.dp).padding(bottom = 15.dp))
        Spacer(modifier = Modifier.height(20.dp))
        LoadingLine(modifier = Modifier.width(70.dp).padding(bottom = 15.dp))
        LoadingLine(modifier = Modifier.padding(bottom = 15.dp))
        LoadingLine(modifier = Modifier.padding(bottom = 15.dp))
        LoadingLine(modifier = Modifier.width(120.dp).padding(bottom = 15.dp))
        Spacer(modifier = Modifier.height(20.dp))
        // 6. loading_line final + fila de dos tarjetas de 40dp (card1 marginEnd 5dp y
        //    card2 marginStart 5dp = 10dp de hueco entre ellas)
        LoadingLine(modifier = Modifier.padding(bottom = 15.dp))
        Row {
            LoadingPulse(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 5.dp, bottom = 15.dp)
                    .height(40.dp),
                radius = 3.dp
            )
            LoadingPulse(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 5.dp, bottom = 15.dp)
                    .height(40.dp),
                radius = 3.dp
            )
        }
        // 7. tarjeta ancha final de 40dp
        LoadingPulse(
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 15.dp)
                .height(40.dp),
            radius = 3.dp
        )
    }
}

/**
 * Pantalla de error (result_loading_error): botón de recargar (viewModel.initState, igual
 * que result_reload_connectionerror, un WhiteButton con icono de recargar y minWidth
 * 200dp), botón de abrir en el navegador (result_reload_connection_open_in_browser, un
 * BlackButton) y el mensaje del fallo DEBAJO de ambos, como en el XML.
 */
@Composable
private fun ResultadoErrorLayout(
    message: String,
    onRetry: () -> Unit,
    onOpenInBrowser: () -> Unit,
) {
    val colors = QNTheme.colors
    // result_loading_error: LinearLayout wrap_content con layout_gravity=center en el
    // CoordinatorLayout — centrado SIN padding exterior (los 5dp son margen de cada botón)
    Column(
        modifier = Modifier.fillMaxSize(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        // result_reload_connectionerror: WhiteButton con minWidth 200dp y margen 5dp
        ResultadoPrimaryButton(
            text = stringResource(R.string.reload_error),
            iconRes = R.drawable.ic_baseline_autorenew_24,
            onClick = onRetry,
            modifier = Modifier
                .widthIn(min = 200.dp)
                .padding(5.dp)
        )
        // result_reload_connection_open_in_browser: BlackButton con minWidth 200dp
        ResultadoSecondaryButton(
            text = stringResource(R.string.open_in_browser),
            iconRes = R.drawable.ic_baseline_public_24,
            onClick = onOpenInBrowser,
            modifier = Modifier
                .widthIn(min = 200.dp)
                .padding(5.dp)
        )
        // result_error_text: textColor por defecto (14sp), centrado, margen 5dp
        Text(
            text = message,
            color = colors.textColor,
            fontSize = 14.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(5.dp)
        )
    }
}
