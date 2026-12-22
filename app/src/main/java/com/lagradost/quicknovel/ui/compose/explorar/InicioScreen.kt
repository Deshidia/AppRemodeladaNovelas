package com.lagradost.quicknovel.ui.compose.explorar

import android.content.res.Configuration
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import com.lagradost.quicknovel.DataStore.getKey
import com.lagradost.quicknovel.DataStore.setKey
import com.lagradost.quicknovel.MainAPI
import com.lagradost.quicknovel.PROVIDER_ORDER
import com.lagradost.quicknovel.PROVIDER_ORDER_HINT_SHOWN
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.ui.compose.AppNav
import com.lagradost.quicknovel.ui.compose.QNTheme
import com.lagradost.quicknovel.ui.home.HomeViewModel

/**
 * INICIO — migración de [com.lagradost.quicknovel.ui.home.HomeFragment] + fragment_home.xml.
 *
 * Parrilla de iconos de proveedores (3 columnas retrato / 6 apaisado, como el fragment):
 * mantener pulsado un icono lo "levanta" y arrastrándolo se reordenan los proveedores;
 * al soltar se guarda el orden con DataStore.setKey(PROVIDER_ORDER, ...), igual que hacía
 * BrowseAdapter. La primera vez se muestra la pista de arrastre (PROVIDER_ORDER_HINT_SHOWN).
 * Al tocar un proveedor se abre EXPLORAR con su nombre (antes: navigate(global_to_navigation_mainpage)).
 */
@Composable
fun InicioScreen() {
    val colors = QNTheme.colors
    val context = LocalContext.current
    val viewModel: HomeViewModel = viewModel()

    val homeApis by viewModel.homeApis.observeAsState()

    // Pista de una sola vez: el reordenado se hace manteniendo pulsado el icono
    LaunchedEffect(Unit) {
        if (context.getKey<Boolean>(PROVIDER_ORDER_HINT_SHOWN) != true) {
            context.setKey(PROVIDER_ORDER_HINT_SHOWN, true)
            Toast.makeText(
                context,
                context.getString(R.string.browse_drag_hint),
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    // Lista ordenada local: parte del LiveData del ViewModel y se reordena al arrastrar
    var ordered by remember { mutableStateOf<List<MainAPI>>(emptyList()) }
    LaunchedEffect(homeApis) {
        homeApis?.let { ordered = it }
    }

    val spanCount =
        if (LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE) 6 else 3

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.primaryBlackBackground)
    ) {
        // ===== barra superior (fragment_home.xml: MaterialToolbar) =====
        // bg ?attr/primaryGrayBackground, altura actionBar (56dp) con el título de 20sp
        // centrado verticalmente y 16dp de inset lateral (contentInset del toolbar).
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.primaryGrayBackground)
                .statusBarsPadding()
                .height(56.dp)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.explore),
                color = colors.textColor,
                fontSize = 20.sp
            )
        }

        if (ordered.isEmpty()) {
            // El fragment original deja la parrilla vacía, sin mensaje de "no data"
            Box(modifier = Modifier.fillMaxSize())
        } else {
            ProviderDragGrid(
                apis = ordered,
                spanCount = spanCount,
                onMove = { newList -> ordered = newList },
                onDragFinished = {
                    // Igual que BrowseAdapter.onOrderChanged -> HomeFragment: guardar el orden
                    context.setKey(PROVIDER_ORDER, ordered.map { it.name })
                }
            )
        }
    }
}

/**
 * Parrilla de proveedores con reordenado por arrastre (pulsación larga + mover).
 *
 * Implementación: se miden las cajas de cada item (por nombre del proveedor, en coordenadas
 * de ventana) y durante el arrastre se busca el item bajo el dedo; si es otro, se mueve en
 * la lista. Al soltar se avisa por [onDragFinished] para guardar el orden.
 *
 * El RecyclerView original (AutofitRecyclerView) lleva padding lateral de 5dp y sin padding
 * vertical (fragment_home.xml); los propios items aportan el margen de 2dp de su CardView.
 */
@Composable
private fun ProviderDragGrid(
    apis: List<MainAPI>,
    spanCount: Int,
    onMove: (List<MainAPI>) -> Unit,
    onDragFinished: () -> Unit
) {
    val gridState = rememberLazyGridState()
    var draggingName by remember { mutableStateOf<String?>(null) }

    // Cajas medidas de cada item (clave = nombre del proveedor; coordenadas de ventana).
    // Mapa con identidad estable (lo captura el gesture detector de pointerInput(Unit)) y
    // contenido siempre fresco: por clave de item y no de índice, para que una caja siga
    // siendo válida durante el frame de transición de un movimiento.
    val bounds = remember { mutableStateMapOf<String, Rect>() }

    // Origen del grid en ventana: convierte las posiciones locales del gesto a ventana
    var gridOrigin by remember { mutableStateOf(Offset.Zero) }

    // Siempre frescos dentro del gesture detector (pointerInput(Unit) no se reinicia al mover)
    val currentApis by rememberUpdatedState(apis)
    val currentOnMove by rememberUpdatedState(onMove)
    val currentOnDragFinished by rememberUpdatedState(onDragFinished)

    LazyVerticalGrid(
        columns = GridCells.Fixed(spanCount),
        state = gridState,
        contentPadding = PaddingValues(horizontal = 5.dp),
        modifier = Modifier
            .fillMaxSize()
            .onGloballyPositioned { coords -> gridOrigin = coords.positionInWindow() }
            .pointerInput(Unit) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { localPos ->
                        val windowPos = gridOrigin + localPos
                        draggingName = bounds.entries
                            .firstOrNull { it.value.contains(windowPos) }
                            ?.key
                    },
                    onDrag = { change, _ ->
                        val dragging = draggingName ?: return@detectDragGesturesAfterLongPress
                        val windowPos = gridOrigin + change.position
                        val target = bounds.entries
                            .firstOrNull { it.key != dragging && it.value.contains(windowPos) }
                            ?.key
                            ?: return@detectDragGesturesAfterLongPress

                        val list = currentApis
                        val from = list.indexOfFirst { it.name == dragging }
                        val to = list.indexOfFirst { it.name == target }
                        if (from >= 0 && to >= 0 && from != to) {
                            val newList = list.toMutableList()
                            newList.add(to, newList.removeAt(from))
                            currentOnMove(newList)
                        }
                    },
                    onDragEnd = {
                        // Al soltar se guarda el orden nuevo (como clearView() en BrowseAdapter)
                        if (draggingName != null) currentOnDragFinished()
                        draggingName = null
                    },
                    onDragCancel = { draggingName = null }
                )
            }
    ) {
        itemsIndexed(apis, key = { _, api -> api.name }) { _, api ->
            ProviderIcon(
                api = api,
                dragging = draggingName == api.name,
                modifier = Modifier.onGloballyPositioned { coords ->
                    val topLeft = coords.positionInWindow()
                    val rect = Rect(
                        topLeft.x,
                        topLeft.y,
                        topLeft.x + coords.size.width,
                        topLeft.y + coords.size.height
                    )
                    // Solo se escribe si cambió: evitar invalidaciones en cada layout pass
                    if (bounds[api.name] != rect) bounds[api.name] = rect
                }
            )
        }
    }
}

/**
 * Icono de un proveedor: réplica de browse_list_compact.xml — CardView con margen 2dp,
 * radio 5dp, fondo ?attr/iconGrayBackground y elevación 0; dentro, una columna con
 * márgenes 5dp/10dp, la tarjeta del icono (CardView por defecto: radio 2dp y elevación
 * 2dp, fondo con el color propio del proveedor) y el nombre debajo.
 */
@Composable
private fun ProviderIcon(api: MainAPI, dragging: Boolean, modifier: Modifier = Modifier) {
    val colors = QNTheme.colors
    val context = LocalContext.current
    // El itemView entero (márgenes incluidos) escala al arrastrar, como ItemTouchHelper
    Box(
        modifier = modifier
            .padding(2.dp)
            .graphicsLayer {
                // feedback del arrastre: como el animate() de ItemTouchHelper (1.1x, 0.85 alpha)
                scaleX = if (dragging) 1.1f else 1f
                scaleY = if (dragging) 1.1f else 1f
                alpha = if (dragging) 0.85f else 1f
            }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(5.dp))
                .background(colors.iconGrayBackground)
                .clickable { AppNav.navigate(AppNav.routeExplorar(api.name)) }
                .padding(horizontal = 5.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // browse_icon_background: CardView con margen 5dp, radio y elevación por defecto
            // (2dp) y el color del proveedor; el ImageView de dentro mide 40dp con 5dp de
            // padding (el dibujo real son 30dp).
            Box(
                modifier = Modifier
                    .padding(5.dp)
                    .size(40.dp)
                    .shadow(2.dp, RoundedCornerShape(2.dp))
                    .clip(RoundedCornerShape(2.dp))
                    .background(Color(ContextCompat.getColor(context, api.iconBackgroundId)))
                    .padding(5.dp)
            ) {
                api.iconId?.let { iconRes ->
                    Image(
                        painter = painterResource(iconRes),
                        contentDescription = stringResource(R.string.browse_list_icon),
                        modifier = Modifier.size(30.dp)
                    )
                }
            }

            // browse_text: sin maxLines ni elipsis en el original (el TextView envuelve),
            // centrado y con el color del tema
            Text(
                text = api.name,
                color = colors.textColor,
                fontSize = 14.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
