package com.lagradost.quicknovel.ui.compose

import androidx.appcompat.app.AlertDialog
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.material3.ripple
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.lagradost.quicknovel.BookDownloader2Helper.IMPORT_SOURCE
import com.lagradost.quicknovel.BookDownloader2Helper.IMPORT_SOURCE_PDF
import android.widget.Toast
import com.lagradost.quicknovel.CommonActivity
import com.lagradost.quicknovel.LoadResponse
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.TTSGlobalState
import com.lagradost.quicknovel.mvvm.Resource
import com.lagradost.quicknovel.StreamResponse
import com.lagradost.quicknovel.ui.LibraryCategoriesDialog
import com.lagradost.quicknovel.ui.LibraryListManager
import com.lagradost.quicknovel.ui.UiImage
import com.lagradost.quicknovel.ui.compose.ajustes.AjustesScreen
import com.lagradost.quicknovel.ui.compose.biblioteca.BibliotecaScreen
import com.lagradost.quicknovel.ui.compose.busqueda.BusquedaScreen
import com.lagradost.quicknovel.ui.compose.common.LoadingLine
import com.lagradost.quicknovel.ui.compose.common.LoadingPulse
import com.lagradost.quicknovel.ui.compose.common.LoadingPoster
import com.lagradost.quicknovel.ui.compose.common.TtsMiniPlayer
import com.lagradost.quicknovel.ui.compose.explorar.ExplorarScreen
import com.lagradost.quicknovel.ui.compose.explorar.InicioScreen
import com.lagradost.quicknovel.ui.compose.historial.HistorialScreen
import com.lagradost.quicknovel.ui.compose.resultado.ResultadoPrimaryButton
import com.lagradost.quicknovel.ui.compose.resultado.ResultadoScreen
import com.lagradost.quicknovel.ui.compose.resultado.ResultadoSecondaryButton
import com.lagradost.quicknovel.ui.download.DownloadFragment
import com.lagradost.quicknovel.ui.result.NovelMigration
import com.lagradost.quicknovel.ui.result.ResultViewModel
import com.lagradost.quicknovel.util.SettingsHelper.getRating
import com.lagradost.quicknovel.util.UIHelper.html
// ============================================================================
// Shell principal de la app en Compose. Sustituye a activity_main.xml
// (BottomNavigationView + NavHostFragment + mini reproductor TTS + popup de
// vista previa), conservando exactamente la misma estética y comportamientos.
// ============================================================================

/** Rutas de las pestañas SIN el patrón de query (para comprobar la actual). */
private val TAB_ROUTES = setOf(
    AppNav.ROUTE_BIBLIOTECA,
    AppNav.ROUTE_BUSQUEDA,
    AppNav.ROUTE_HISTORIAL,
    AppNav.ROUTE_AJUSTES,
    AppNav.ROUTE_INICIO,
)

/** El item activo de la barra para la ruta actual (sin query: "biblioteca"). */
private fun String?.tabName(): String? = this?.substringBefore('?')?.takeIf { it in TAB_ROUTES }

@Composable
fun QuickNovelApp(
    /** ViewModel de la actividad (ámbito único) que alimenta el popup de vista previa. */
    previewViewModel: ResultViewModel,
) {
    val colors = QNTheme.colors
    val navController = rememberNavController()

    // Puente de navegación para código no-Compose (providers, downloaders, helpers...)
    DisposableEffect(Unit) {
        AppNav.controller = navController
        onDispose { AppNav.controller = null }
    }

    val currentEntry by navController.currentBackStackEntryAsState()
    val currentTab = currentEntry?.destination?.route.tabName()
    // Explorar (MainPageFragment) era un destino del NavHost: la barra inferior
    // sigue visible y el item marcado se mantiene en la última pestaña usada.
    val onExplorar = currentEntry?.destination?.route?.startsWith("explorar") == true
    var lastTab by rememberSaveable { mutableStateOf(AppNav.ROUTE_BIBLIOTECA) }
    if (currentTab != null) lastTab = currentTab
    val showBottomBar = currentTab != null || onExplorar
    // En la biblioteca el reproductor va dentro de la propia pantalla (encima de las
    // categorías), igual que hacía fragment_downloads.xml.
    val onLibraryScreen = currentTab == AppNav.ROUTE_BIBLIOTECA

    // Estado global del TTS; en biblioteca esta tarjeta se oculta (la muestra la pantalla).
    val ttsInfo by TTSGlobalState.info.observeAsState()
    // ¿El mini reproductor del SHELL está visible? (en biblioteca lo pinta la propia
    // pantalla). En la ficha/resultado la barra inferior desaparece pero el mini
    // player del shell seguía viéndose anclado al fondo, igual que el original.
    val miniPlayerVisible = ttsInfo != null && !onLibraryScreen

    Scaffold(
        containerColor = colors.primaryBlackBackground,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        bottomBar = {
            if (showBottomBar) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    if (!onLibraryScreen) {
                        TtsMiniPlayer(
                            info = ttsInfo,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp)
                                .padding(bottom = 4.dp)
                        )
                    }
                    MainBottomBar(currentTab = currentTab ?: lastTab)
                }
            }
        }
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                // nav_host_fragment del original: marginBottom 4dp SOLO mientras el mini
                // reproductor está VISIBLE (layout_goneMarginBottom=0dp: sin TTS, sin margen).
                // Con la barra inferior oculta (ficha de novela) el original NO apilaba el
                // mini player encima del contenido: el nav_host quedaba constraintado a su
                // parte superior, así que el contenido se inseta 56dp (tarjeta) + 4dp.
                .padding(bottom = when {
                    showBottomBar && miniPlayerVisible -> 4.dp
                    !showBottomBar && miniPlayerVisible -> 60.dp
                    else -> 0.dp
                })
        ) {
            AppNavHost(navController)
            // En la ficha (resultado) la barra inferior desaparecía pero el mini
            // player del shell seguía anclado al fondo (marginBottom 4dp, original).
            if (!showBottomBar && !onLibraryScreen) {
                TtsMiniPlayer(
                    info = ttsInfo,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp)
                        .padding(bottom = 4.dp)
                )
            }
        }
    }

    // Popup de vista previa (equivalente a loadPopup + bottom_preview.xml)
    PreviewPopup(previewViewModel)
}

/**
 * Barra inferior: réplica del BottomNavigationView original (M2/M3): 70dp de alto,
 * fondo primaryGrayBackground, solo iconos (labelVisibilityMode unlabeled),
 * item marcado teñido de colorPrimary y el resto de grayTextColor (item_select_color),
 * píldora indicadora activa de colorPrimary al 10% detrás del icono marcado
 * (itemActiveIndicatorColor del MainActivity original) y ripple colorPrimary 10%.
 */
@Composable
private fun MainBottomBar(currentTab: String?) {
    val colors = QNTheme.colors
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(70.dp)
            .background(colors.primaryGrayBackground)
    ) {
        BottomTabItem(
            selected = currentTab == AppNav.ROUTE_BIBLIOTECA,
            onClick = { AppNav.navigateTab(AppNav.ROUTE_BIBLIOTECA) },
            iconRes = R.drawable.ic_baseline_collections_bookmark_24,
            contentDescription = stringResource(R.string.title_download),
            iconSize = 24.dp,
            modifier = Modifier.weight(1f)
        )
        // El BottomNavigationView original dibuja TODOS los iconos a 24dp (sin
        // app:itemIconSize). El vector search_icon de 850dp se ve algo más pequeño
        // porque su contenido ocupa ~68% del viewport, exactamente como el original.
        BottomTabItem(
            selected = currentTab == AppNav.ROUTE_BUSQUEDA,
            onClick = { AppNav.navigateTab(AppNav.ROUTE_BUSQUEDA) },
            iconRes = R.drawable.search_icon,
            contentDescription = stringResource(R.string.title_search),
            iconSize = 24.dp,
            modifier = Modifier.weight(1f)
        )
        BottomTabItem(
            selected = currentTab == AppNav.ROUTE_HISTORIAL,
            onClick = { AppNav.navigateTab(AppNav.ROUTE_HISTORIAL) },
            iconRes = R.drawable.ic_baseline_history_24,
            contentDescription = stringResource(R.string.title_history),
            iconSize = 24.dp,
            modifier = Modifier.weight(1f)
        )
        BottomTabItem(
            selected = currentTab == AppNav.ROUTE_AJUSTES,
            onClick = { AppNav.navigateTab(AppNav.ROUTE_AJUSTES) },
            iconRes = R.drawable.ic_outline_settings_24,
            contentDescription = stringResource(R.string.title_settings),
            iconSize = 24.dp,
            modifier = Modifier.weight(1f)
        )
    }
}

/** Item de la barra inferior: píldora activa colorPrimary@10% detrás del icono
 *  marcado + flash de presión colorPrimary@10% limitado a la celda (itemRippleColor:
 *  un ripple BOUNDED de colorPrimary al 10%; el ripple global opaco no aplica aquí). */
@Composable
private fun BottomTabItem(
    selected: Boolean,
    onClick: () -> Unit,
    iconRes: Int,
    contentDescription: String,
    iconSize: Dp,
    modifier: Modifier = Modifier
) {
    val colors = QNTheme.colors
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    Box(
        modifier = modifier
            .fillMaxHeight()
            .clickable(
                interactionSource = interaction,
                indication = null, // el flash de presión se dibuja a mano (10% fijo)
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        // itemActiveIndicatorColor = colorPrimary@10%: píldora 64x32dp detrás del icono activo
        if (selected) {
            Box(
                modifier = Modifier
                    .size(width = 64.dp, height = 32.dp)
                    .clip(RoundedCornerShape(percent = 50))
                    .background(colors.colorPrimary.copy(alpha = 0.10f))
            )
        }
        // itemRippleColor = colorPrimary@10% limitado a la celda: flash de presión
        if (pressed) {
            Box(
                modifier = Modifier
                    .size(width = 64.dp, height = 32.dp)
                    .clip(RoundedCornerShape(percent = 50))
                    .background(colors.colorPrimary.copy(alpha = 0.10f))
            )
        }
        Icon(
            painter = painterResource(iconRes),
            contentDescription = contentDescription,
            // item_select_color: checked -> colorPrimary, sin marcar -> grayTextColor
            tint = if (selected) colors.colorPrimary else colors.grayTextColor,
            modifier = Modifier.size(iconSize)
        )
    }
}

/** NavHost principal: mismas pantallas que tenía mobile_navigation.xml. */
@Composable
private fun AppNavHost(navController: androidx.navigation.NavHostController) {
    NavHost(
        navController = navController,
        startDestination = AppNav.ROUTE_BIBLIOTECA,
        modifier = Modifier.fillMaxSize()
    ) {
        // Biblioteca (antiguo DownloadFragment). providerQuery llega desde
        // MainActivity.navigate(R.id.navigation_download, ...) con ARG_PROVIDER_QUERY.
        composable(
            route = "biblioteca?providerQuery={providerQuery}",
            arguments = listOf(
                navArgument("providerQuery") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                }
            )
        ) { entry ->
            BibliotecaScreen(
                providerQuery = entry.arguments?.getString("providerQuery")
            )
        }
        // Buscar (antiguo SearchFragment). query llega desde MainActivity.navigate(
        // R.id.navigation_search, ...) cuando se busca por título original (migración).
        composable(
            route = "busqueda?query={query}",
            arguments = listOf(
                navArgument("query") {
                    type = NavType.StringType
                    nullable = true
                    defaultValue = null
                }
            )
        ) { entry ->
            BusquedaScreen(
                initialQuery = entry.arguments?.getString("query")
            )
        }
        composable(AppNav.ROUTE_HISTORIAL) { HistorialScreen() }
        composable(AppNav.ROUTE_AJUSTES) { AjustesScreen() }
        composable(AppNav.ROUTE_INICIO) { InicioScreen() }

        // Explorar (antiguo MainPageFragment): url + mainCategory/orderBy/tag
        composable(
            route = AppNav.ROUTE_EXPLORAR,
            arguments = listOf(
                navArgument(AppNav.ARG_URL) { type = NavType.StringType },
                navArgument(AppNav.ARG_MAIN_CATEGORY) { type = NavType.IntType; defaultValue = 0 },
                navArgument(AppNav.ARG_ORDER_BY) { type = NavType.IntType; defaultValue = 0 },
                navArgument(AppNav.ARG_TAG) { type = NavType.IntType; defaultValue = 0 },
            )
        ) { entry ->
            ExplorarScreen(
                url = entry.arguments?.getString(AppNav.ARG_URL) ?: "",
                mainCategory = entry.arguments?.getInt(AppNav.ARG_MAIN_CATEGORY) ?: 0,
                orderBy = entry.arguments?.getInt(AppNav.ARG_ORDER_BY) ?: 0,
                tag = entry.arguments?.getInt(AppNav.ARG_TAG) ?: 0,
            )
        }

        // Ficha de novela (antiguo ResultFragment): url + apiName + startAction
        composable(
            route = AppNav.ROUTE_RESULTADO,
            arguments = listOf(
                navArgument(AppNav.ARG_URL) { type = NavType.StringType },
                navArgument(AppNav.ARG_API_NAME) { type = NavType.StringType },
                navArgument(AppNav.ARG_START_ACTION) { type = NavType.IntType; defaultValue = 0 },
            )
        ) { entry ->
            ResultadoScreen(
                url = entry.arguments?.getString(AppNav.ARG_URL) ?: "",
                apiName = entry.arguments?.getString(AppNav.ARG_API_NAME) ?: "",
                startAction = entry.arguments?.getInt(AppNav.ARG_START_ACTION) ?: 0,
            )
        }
    }
}

// ============================================================================
// Popup de vista previa: migra bottom_preview.xml + los observers de
// MainActivity (loadResponse / readStates / downloadState) a Compose.
// ============================================================================

@OptIn(
    ExperimentalFoundationApi::class,
    ExperimentalLayoutApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class
)
@Composable
private fun PreviewPopup(viewModel: ResultViewModel) {
    val colors = QNTheme.colors
    val response by viewModel.loadResponse.observeAsState()
    val readStates by viewModel.readStates.observeAsState(emptySet())
    val downloadState by viewModel.downloadState.observeAsState()

    val res = when (val res = response) {
        null -> return

        is Resource.Failure -> {
            // Aviso con la causa (si la trae) y cierre, igual que el observer original
            LaunchedEffect(res) {
                res.errorString.takeIf { it.isNotBlank() }?.let { CommonActivity.showToast(it, Toast.LENGTH_LONG) }
                    ?: CommonActivity.showToast(R.string.error_loading_novel)
                viewModel.clear()
            }
            return
        }

        else -> res
    }

    // UNA sola hoja para el esqueleto de carga y para el contenido. Antes cada estado
    // componía su propio ModalBottomSheet (dos ramas del `when`): al pasar de
    // "cargando" a "cargado" la hoja se desmontaba y la nueva volvía a deslizarse
    // desde abajo, con un parpadeo que el BottomSheetDialog original no tenía (la
    // misma ventana cambiaba el contenido en sitio).
    ModalBottomSheet(
        onDismissRequest = { viewModel.clear() },
        // BottomSheetDialog de la app: sin tirador (dragHandle) y con el dim
        // ~60% de los diálogos clásicos, no el 32% de M3
        dragHandle = null,
        scrimColor = Color.Black.copy(alpha = 0.6f),
        // BottomSheetDialog de la app: rounded_dialog (primaryBlack, 16dp arriba)
        containerColor = colors.primaryBlackBackground,
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
    ) {
        when (res) {
            is Resource.Failure -> Unit

            is Resource.Loading -> {
                // Esqueleto de carga (resultview_preview_loading)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        // bottom_preview.xml: la fila del esqueleto lleva márgenes 16/16/16
                        // y SIN margen inferior (el margen va en el pulso de abajo)
                        .padding(top = 16.dp, start = 16.dp, end = 16.dp)
                ) {
                    LoadingPoster()
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 10.dp),
                        // loading_line.xml: marginBottom 15dp entre líneas
                        verticalArrangement = Arrangement.spacedBy(15.dp)
                    ) {
                        LoadingLine()
                        LoadingLine(short = true)
                        LoadingLine()
                        LoadingLine()
                        LoadingLine()
                    }
                }
                LoadingPulse(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 16.dp, start = 16.dp, end = 16.dp, bottom = 15.dp)
                        .height(26.dp),
                    // loading_bottom.xml del popup: radio loading_radius (3dp)
                    radius = 3.dp
                )
            }

            is Resource.Success<LoadResponse> -> {
            val d = res.value
            val context = LocalContext.current
            val haptics = LocalHapticFeedback.current
            val isImport = viewModel.apiName == IMPORT_SOURCE || viewModel.apiName == IMPORT_SOURCE_PDF
            val hasDownload = (downloadState?.progress ?: 0) > 0

                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                        // Portada clicable (resultview_preview_poster, radio roundedImageRadius)
                        PreviewPoster(
                            image = d.downloadImage(),
                            modifier = Modifier
                                .size(width = 88.dp, height = 138.dp)
                                .clip(RoundedCornerShape(7.dp))
                                .clickable {
                                    AppNav.navigate(
                                        AppNav.routeResultado(d.url, viewModel.apiName)
                                    )
                                    viewModel.clear()
                                }
                        )

                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .height(138.dp)
                                .clipToBounds()
                                .padding(start = 10.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                // Título: el TextView original SIEMPRE reserva marginEnd 25dp
                                // (el hueco del icono de borrado), incluso cuando el icono no
                                // se muestra.
                                Text(
                                    text = d.name,
                                    color = colors.textColor,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(end = 25.dp)
                                        .combinedClickable(
                                            onClick = { },
                                            onLongClick = {
                                                val originalTitle = viewModel.currentOriginalTitle()
                                                val source = viewModel.currentMigrationSource()
                                                if (originalTitle == null || source == null) {
                                                    return@combinedClickable
                                                }
                                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                                if (NovelMigration.searchByOriginalTitle(
                                                        context as? android.app.Activity,
                                                        originalTitle,
                                                        source
                                                    )
                                                ) {
                                                    viewModel.clear()
                                                }
                                            }
                                        )
                                )
                                if (hasDownload) {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_baseline_delete_outline_24),
                                        contentDescription = stringResource(R.string.delete),
                                        tint = colors.textColor,
                                        modifier = Modifier
                                            .padding(end = 5.dp)
                                            .size(25.dp)
                                            .clickable { viewModel.deleteAlert() }
                                    )
                                }
                            }

                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                // FlowLayout del fork: itemSpacing SOLO separa columnas; entre
                                // filas no añade nada (currentChildHookPointy = currentHeight)
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                d.rating?.let { rating ->
                                    MetaText(text = context.getRating(rating))
                                }
                                val statusTxt = d.status?.resource?.let {
                                    stringResource(it)
                                }.orEmpty()
                                if (statusTxt.isNotBlank()) {
                                    MetaText(text = statusTxt)
                                }
                                if (d is StreamResponse) {
                                    // Igual que el observer original: maxOf(respuesta, total
                                    // cacheado del elemento guardado) para que el popup abierto
                                    // desde historial/descargas muestre el número de capítulos.
                                    val shownTotal = maxOf(
                                        d.data.size,
                                        viewModel.storedTotalChapterCount() ?: 0
                                    )
                                    if (shownTotal > 0) {
                                        MetaText(text = "$shownTotal ${stringResource(R.string.chapter_sort)}")
                                    }
                                }
                            }

                            // Descripción (FrameLayout con la sombra inferior de 20dp);
                            // click muestra el diálogo html legacy
                            Box(modifier = Modifier.fillMaxSize()) {
                                Text(
                                    text = d.synopsis ?: stringResource(R.string.no_data),
                                    color = colors.textColor,
                                    // TextView sin textSize = 14sp, se recorta con la columna
                                    fontSize = 14.sp,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                        val builder = AlertDialog.Builder(context, R.style.AlertDialogCustom)
                                        builder.setMessage(d.synopsis.html())
                                            .setTitle(d.name)
                                            .show()
                                    }
                                )
                                // background_shadow: degradado al fondo de la descripción
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .fillMaxWidth()
                                        .height(20.dp)
                                        .background(
                                            Brush.verticalGradient(
                                                listOf(Color.Transparent, colors.primaryBlackBackground)
                                            )
                                        )
                                )
                            }
                        }
                    }

                    // Fila de botones NiceButton (padding 7dp + margen 5dp por lado de cada uno)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(7.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (!isImport) {
                            // Bookmark (estilo BlackButton del original): el XML
                            // (bottom_preview.xml) NO define android:text -> botón solo
                            // de icono, que pasa de bookmark_border a bookmark al guardar
                            val listName = LibraryListManager.describe(readStates)
                            ResultadoSecondaryButton(
                                text = null,
                                iconRes = if (listName == null) R.drawable.ic_baseline_bookmark_border_24
                                          else R.drawable.ic_baseline_bookmark_24,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    LibraryCategoriesDialog.show(
                                        context,
                                        readStates
                                    ) { states ->
                                        viewModel.bookmarkOrAskMigration(states)
                                    }
                                }
                            )
                        }

                        // Más información (estilo WhiteButton del original)
                        if (!isImport) {
                            ResultadoPrimaryButton(
                                text = stringResource(R.string.more_info),
                                iconRes = R.drawable.ic_baseline_open_in_new_24,
                                modifier = Modifier.weight(1f),
                                onClick = {
                                    AppNav.navigate(
                                        AppNav.routeResultado(d.url, viewModel.apiName)
                                    )
                                    viewModel.clear()
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Portada del popup que admite los tres tipos de [UiImage]. */
@Composable
private fun PreviewPoster(image: UiImage?, modifier: Modifier = Modifier) {
    val colors = QNTheme.colors
    when (image) {
        is UiImage.Image -> AsyncImage(
            model = ImageRequest.Builder(LocalContext.current)
                .data(image.url)
                .crossfade(200) // crossfade(200) del ImageLoader original
                .build(),
            contentDescription = stringResource(R.string.poster_descript),
            contentScale = ContentScale.Crop,
            // CardView sin cardBackgroundColor: el fondo por defecto era #424242
            modifier = modifier.background(Color(0xFF424242))
        )
        is UiImage.Drawable -> Icon(
            painter = painterResource(image.resId),
            contentDescription = null,
            modifier = modifier
        )
        is UiImage.Bitmap -> Image(
            bitmap = image.bitmap.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = modifier
        )
        null -> Box(modifier = modifier.background(colors.boxItemBackground))
    }
}

/** Texto pequeño de metadatos (estilo ResultInfoText: blanco, 14sp, minHeight 24dp,
 *  centrado verticalmente dentro del bloque de 24dp como gravity=center). */
@Composable
private fun MetaText(text: String) {
    val colors = QNTheme.colors
    Box(
        modifier = Modifier.defaultMinSize(minHeight = 24.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = colors.white, // textColor ?attr/white del estilo
            fontSize = 14.sp,     // TextView sin textSize = 14sp
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}
