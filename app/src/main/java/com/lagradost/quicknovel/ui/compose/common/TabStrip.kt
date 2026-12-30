package com.lagradost.quicknovel.ui.compose.common

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * Mantiene a la vista la pestaña elegida de una tira horizontal desplazable, como hacía el
 * TabLayout original (TabLayoutMediator.onPageScrolled -> TabLayout.setScrollPosition).
 *
 * Sin esto, al pasar de página con un deslizamiento la píldora indicadora y el texto
 * seleccionado se quedaban fuera de pantalla cuando había más categorías de las que caben
 * y había que buscar la pestaña activa a mano.
 *
 *  - [position] es la posición CONTINUA (índice + fracción del deslizamiento entre páginas),
 *    para que la tira siga el gesto en tiempo real y no dé un salto al soltar.
 *  - [tabWidths] son los anchos medidos de cada pestaña y [viewportWidth] el ancho visible
 *    de la tira. La pestaña se centra mientras haya sitio a ambos lados; en los extremos el
 *    desplazamiento se recorta al rango real (0..maxValue). Si todo cabe no hay rango y no
 *    se mueve nada.
 */
@Composable
fun KeepSelectedTabVisible(
    scroll: ScrollState,
    position: Float,
    tabWidths: List<Dp>,
    viewportWidth: Dp,
) {
    val density = LocalDensity.current
    // maxValue entra como clave: vale 0 hasta el primer layout y luego crece hasta el
    // ancho real del contenido; sin reaccionar a él el centrado se haría con el rango viejo.
    LaunchedEffect(scroll, position, tabWidths, viewportWidth, scroll.maxValue) {
        if (tabWidths.isEmpty() || viewportWidth <= 0.dp) return@LaunchedEffect
        with(density) {
            val count = tabWidths.size
            val pos = position.coerceIn(0f, (count - 1).toFloat())
            val index = pos.toInt()
            val fraction = (pos - index).coerceIn(0f, 1f)

            // Centro (en px) de la pestaña [i] dentro del contenido desplazable
            fun centerOf(i: Int): Float {
                val before = tabWidths.take(i).fold(0.dp) { acc, width -> acc + width }
                return (before + tabWidths[i] / 2f).toPx()
            }

            val start = centerOf(index)
            val center = if (index + 1 < count) {
                start + (centerOf(index + 1) - start) * fraction
            } else {
                start
            }
            val target = (center - viewportWidth.toPx() / 2f).roundToInt()
                .coerceIn(0, scroll.maxValue)
            // dispatchRawDelta aplica el desplazamiento EN ESTE frame, sin pasar por el
            // mutex de scroll de scrollTo(): relanzando el efecto en cada frame del swipe,
            // las llamadas suspendidas se cancelaban unas a otras y la tira iba a saltos.
            val delta = (target - scroll.value).toFloat()
            if (delta != 0f) scroll.dispatchRawDelta(delta)
        }
    }
}
