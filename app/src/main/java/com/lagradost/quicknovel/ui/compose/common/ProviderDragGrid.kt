@file:OptIn(ExperimentalFoundationApi::class)

package com.lagradost.quicknovel.ui.compose.common

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.lagradost.quicknovel.MainAPI
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.ui.compose.QNTheme

/**
 * Parrilla de iconos de proveedores con reordenado por arrastre.
 *
 * Migración del [com.lagradost.quicknovel.ui.home.BrowseAdapter] (ItemTouchHelper) que
 * usaban igual HomeFragment (Explorar/Inicio) y SearchFragment (Buscador): mantener
 * pulsado un icono lo "levanta" (escala 1.1, alpha 0.85) y, mientras se arrastra, sigue
 * al dedo 1:1 como onChildDraw; al pasar sobre otra celda se intercambian y al soltar
 * se avisa [onOrderChanged] con la lista final para guardar PROVIDER_ORDER.
 *
 * Implementación: se miden las cajas de cada item (por nombre del proveedor, en
 * coordenadas de ventana) y durante el arrastre se busca el item bajo el dedo; si es
 * otro, se mueve en la lista.
 *
 * El RecyclerView original (AutofitRecyclerView) lleva padding lateral de 5dp y sin
 * padding vertical (fragment_home.xml / fragment_search.xml); los propios items aportan
 * el margen de 2dp de su CardView.
 */
@Composable
fun ProviderDragGrid(
    apis: List<MainAPI>,
    spanCount: Int,
    state: LazyGridState = rememberLazyGridState(),
    modifier: Modifier = Modifier,
    onProviderClick: (MainAPI) -> Unit,
    onOrderChanged: (List<MainAPI>) -> Unit
) {
    // Lista editable local: el arrastre mueve items en caliente, igual que BrowseAdapter;
    // una lista nueva desde el padre (submitList) la reinicia
    var items by remember(apis) { mutableStateOf(apis) }

    var draggingName by remember { mutableStateOf<String?>(null) }

    // Cajas medidas de cada item (clave = nombre del proveedor; coordenadas de ventana).
    // Mapa con identidad estable (lo captura el gesture detector de pointerInput(Unit)) y
    // contenido siempre fresco: por clave de item y no de índice, para que una caja siga
    // siendo válida durante el frame de transición de un movimiento.
    val bounds = remember { mutableStateMapOf<String, Rect>() }

    // Origen del grid en ventana: convierte las posiciones locales del gesto a ventana
    var gridOrigin by remember { mutableStateOf(Offset.Zero) }

    // Traslación acumulada del item arrastrado (ItemTouchHelper mueve el itemView 1:1
    // con el dedo; al intercambiar slots se compensa el salto para no perder el dedo)
    var dragOffset by remember { mutableStateOf(Offset.Zero) }

    // Siempre frescos dentro del gesture detector (pointerInput(Unit) no se reinicia al mover)
    val currentOnOrderChanged by rememberUpdatedState(onOrderChanged)

    LazyVerticalGrid(
        columns = GridCells.Fixed(spanCount),
        state = state,
        contentPadding = PaddingValues(horizontal = 5.dp),
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned { coords -> gridOrigin = coords.positionInWindow() }
            .pointerInput(Unit) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { localPos ->
                        val windowPos = gridOrigin + localPos
                        draggingName = bounds.entries
                            .firstOrNull { it.value.contains(windowPos) }
                            ?.key
                        dragOffset = Offset.Zero
                    },
                    onDrag = { change, dragAmount ->
                        val dragging = draggingName ?: return@detectDragGesturesAfterLongPress
                        // 1:1 con el dedo, como ItemTouchHelper.onChildDraw
                        dragOffset += dragAmount
                        val windowPos = gridOrigin + change.position
                        val target = bounds.entries
                            .firstOrNull { it.key != dragging && it.value.contains(windowPos) }
                            ?.key
                            ?: return@detectDragGesturesAfterLongPress

                        val list = items
                        val from = list.indexOfFirst { it.name == dragging }
                        val to = list.indexOfFirst { it.name == target }
                        if (from >= 0 && to >= 0 && from != to) {
                            // Compensa el cambio de slot: el item pasará a la caja del
                            // objetivo, así que restamos esa distancia a la traslación
                            // para que visualmente no salte (queda bajo el dedo)
                            val oldRect = bounds[dragging]
                            val newRect = bounds[target]
                            if (oldRect != null && newRect != null) {
                                dragOffset = Offset(
                                    dragOffset.x - (newRect.center.x - oldRect.center.x),
                                    dragOffset.y - (newRect.center.y - oldRect.center.y)
                                )
                            }
                            val newList = list.toMutableList()
                            newList.add(to, newList.removeAt(from))
                            items = newList
                        }
                    },
                    onDragEnd = {
                        // Al soltar se guarda el orden nuevo (como clearView() en BrowseAdapter)
                        if (draggingName != null) currentOnOrderChanged(items)
                        draggingName = null
                        dragOffset = Offset.Zero
                    },
                    onDragCancel = {
                        draggingName = null
                        dragOffset = Offset.Zero
                    }
                )
            }
    ) {
        itemsIndexed(items, key = { _, api -> api.name }) { _, api ->
            ProviderIcon(
                api = api,
                dragging = draggingName == api.name,
                dragOffset = dragOffset,
                onProviderClick = onProviderClick,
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
private fun ProviderIcon(
    api: MainAPI,
    dragging: Boolean,
    dragOffset: Offset,
    onProviderClick: (MainAPI) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = QNTheme.colors
    val context = LocalContext.current
    // BrowseAdapter animaba la escala/alpha en 100ms al arrastrar
    val scale by animateFloatAsState(
        targetValue = if (dragging) 1.1f else 1f,
        animationSpec = tween(100),
        label = "providerDragScale"
    )
    val alphaAnim by animateFloatAsState(
        targetValue = if (dragging) 0.85f else 1f,
        animationSpec = tween(100),
        label = "providerDragAlpha"
    )
    // El itemView entero (márgenes incluidos) escala y se traslada al arrastrar,
    // como ItemTouchHelper (sigue el dedo 1:1)
    Box(
        modifier = modifier
            .padding(2.dp)
            .graphicsLayer {
                translationX = if (dragging) dragOffset.x else 0f
                translationY = if (dragging) dragOffset.y else 0f
                scaleX = scale
                scaleY = scale
                alpha = alphaAnim
            }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(5.dp))
                .background(colors.iconGrayBackground)
                // foreground=?android:attr/selectableItemBackgroundBorderless del XML:
                // ripple SIN bordes (no se recorta a las esquinas de 5dp)
                .combinedClickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = ripple(color = colors.textColor, bounded = false),
                ) { onProviderClick(api) }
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
