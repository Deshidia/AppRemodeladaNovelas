package com.lagradost.quicknovel.ui.compose.explorar

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.ui.geometry.Offset as GeometryOffset
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.livedata.observeAsState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lagradost.quicknovel.DataStore.getKey
import com.lagradost.quicknovel.DataStore.setKey
import com.lagradost.quicknovel.MainAPI
import com.lagradost.quicknovel.PROVIDER_ORDER
import com.lagradost.quicknovel.PROVIDER_ORDER_HINT_SHOWN
import com.lagradost.quicknovel.CommonActivity.showToast
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.ui.compose.AppNav
import com.lagradost.quicknovel.ui.compose.QNTheme
import com.lagradost.quicknovel.ui.compose.common.ProviderDragGrid
import com.lagradost.quicknovel.ui.compose.common.rememberOrderedProviders
import com.lagradost.quicknovel.ui.home.HomeViewModel
import androidx.lifecycle.viewmodel.compose.viewModel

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
            // El HomeFragment original usaba el toast CUSTOM de CommonActivity (CardView de
            // 10dp con fondo primaryBlackBackground), no el del sistema
            showToast(R.string.browse_drag_hint)
        }
    }

    // Lista ordenada local: parte del LiveData del ViewModel + PROVIDER_ORDER re-leído al
    // (re)entrar (el ViewModel sobrevive entre pestañas con saveState/restoreState, así que
    // su homeApis lazy quedaría desfasado) y se reordena al arrastrar
    val baseApis = rememberOrderedProviders(homeApis)
    var ordered by remember { mutableStateOf<List<MainAPI>>(emptyList()) }
    LaunchedEffect(baseApis) {
        baseApis?.let { ordered = it }
    }

    val spanCount =
        if (LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE) 6 else 3

    // ===== cabecera colapsable (scroll|enterAlways del toolbar original) =====
    // Al scrollear hacia arriba se esconde 1:1 con el gesto; CUALQUIER gesto hacia
    // abajo (o fling) la hace reaparecer antes de mover la lista.
    val gridState = rememberLazyGridState()
    var headerHeightPx by remember { mutableStateOf(0f) }
    var headerOffsetPx by remember { mutableStateOf(0f) }
    val enterAlways = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: GeometryOffset, source: NestedScrollSource): GeometryOffset {
                val delta = available.y
                if (headerHeightPx <= 0f) return GeometryOffset.Zero
                val new = (headerOffsetPx + delta).coerceIn(-headerHeightPx, 0f)
                val consumed = new - headerOffsetPx
                headerOffsetPx = new
                return GeometryOffset(0f, consumed)
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.primaryBlackBackground)
    ) {
        // ===== barra superior (fragment_home.xml: MaterialToolbar) =====
        // bg ?attr/primaryGrayBackground, altura actionBarSize del tema M3 (64dp) con el
        // título de 22sp (TitleLarge del MaterialToolbar M3) centrado verticalmente y 16dp
        // de inset lateral.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .layout { measurable, constraints ->
                    // como el AppBarLayout original (scroll|enterAlways): al colapsar
                    // libera su alto para la lista desplazándose fuera de la pantalla
                    val p = measurable.measure(constraints)
                    headerHeightPx = p.height.toFloat()
                    val dy = headerOffsetPx.toInt().coerceAtMost(0)
                    layout(p.width, (p.height + dy).coerceAtLeast(0)) {
                        p.place(0, dy)
                    }
                }
                .background(colors.primaryGrayBackground)
                .statusBarsPadding()
                .height(64.dp)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.explore),
                color = colors.textColor,
                // MaterialToolbar M3 (textAppearanceTitleLarge): Roboto REGULAR 22sp
                fontFamily = FontFamily.SansSerif,
                fontSize = 22.sp
            )
        }

        if (ordered.isEmpty()) {
            // El fragment original deja la parrilla vacía, sin mensaje de "no data"
            Box(modifier = Modifier.fillMaxSize())
        } else {
            ProviderDragGrid(
                apis = ordered,
                spanCount = spanCount,
                state = gridState,
                modifier = Modifier.nestedScroll(enterAlways),
                onProviderClick = { api ->
                    // antes: navigate(global_to_navigation_mainpage, MainPageFragment)
                    AppNav.navigate(AppNav.routeExplorar(api.name))
                },
                onOrderChanged = { finalList ->
                    // Igual que BrowseAdapter.onOrderChanged -> HomeFragment: guardar el orden
                    context.setKey(PROVIDER_ORDER, finalList.map { it.name })
                }
            )
        }
    }
}

