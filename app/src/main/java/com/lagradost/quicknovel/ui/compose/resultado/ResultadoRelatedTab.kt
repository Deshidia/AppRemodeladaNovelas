package com.lagradost.quicknovel.ui.compose.resultado

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lagradost.quicknovel.MainActivity
import com.lagradost.quicknovel.SearchResponse
import com.lagradost.quicknovel.ui.compose.AppNav
import com.lagradost.quicknovel.ui.compose.QNTheme
import androidx.compose.ui.draw.clip

/**
 * Pestaña "Relacionado" de la ficha: cuadrícula de tarjetas de novela como la del resto
 * de la app (search_result_grid.xml a través de MainAdapter): poster 182/268 + nombre de
 * 2 líneas. Tocar abre la ficha; pulsación larga abre el popup de vista previa, igual
 * que MainAdapter.
 */

private const val RELATED_PORTRAIT_SPAN = 3
private const val RELATED_LANDSCAPE_SPAN = 6

@Composable
fun ResultadoRelatedTab(
    related: List<SearchResponse>?,
    modifier: Modifier = Modifier,
) {
    val colors = QNTheme.colors
    val items = related.orEmpty()
    if (items.isEmpty()) return

    // mismo reparto de columnas que fixLayout: 3 en vertical, 6 en horizontal
    val orientation = LocalConfiguration.current.orientation
    val span = if (orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE) {
        RELATED_LANDSCAPE_SPAN
    } else {
        RELATED_PORTRAIT_SPAN
    }

    Column(modifier = modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, top = 5.dp)) {
        // Alto de portada del original: itemWidth = measuredWidth COMPLETO del recycler
        // (que pierde 20dp por el result_scroll_padding) / span, y alto = itemWidth / 0.68
        // (AutofitRecyclerView.itemWidth). Con aspectRatio sobre la celda quedaban ~6dp más
        // bajas.
        val screenWidthDp = LocalConfiguration.current.screenWidthDp
        val coverHeight = ((screenWidthDp - 20) / span / 0.68f).dp
        // se trocea en filas de [span] tarjetas (una LazyVerticalGrid no puede ir dentro
        // del scroll de la ficha; la lista de relacionadas es pequeña, como la original)
        // cada tarjeta lleva margin 2dp en el XML: 4dp entre tarjetas, 2dp en los bordes
        items.chunked(span).forEach { rowItems ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                rowItems.forEach { item ->
                    ResultadoRelatedCard(
                        item = item,
                        coverHeight = coverHeight,
                        modifier = Modifier.weight(1f)
                    )
                }
                // relleno para que la última fila incompleta no estire las tarjetas
                repeat(span - rowItems.size) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ResultadoRelatedCard(
    item: SearchResponse,
    coverHeight: Dp,
    modifier: Modifier = Modifier,
) {
    val colors = QNTheme.colors
    Column(
        modifier = modifier
            .padding(vertical = 2.dp)
    ) {
        // MainAdapter ponía el click SOLO en el imageView (el título era inerte), con el
        // ripple borderless de selectableItemBackgroundBorderless
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(coverHeight)
                .combinedClickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = ripple(color = colors.textColor, bounded = false),
                    onClick = {
                        // mismo flujo que MainAdapter: abre la ficha de la novela
                        AppNav.navigate(AppNav.routeResultado(item.url, item.apiName))
                    },
                    onLongClick = { MainActivity.loadPreviewPage(item) }
                )
        ) {
            // setImage(item.image) del MainAdapter: la portada lleva sus cabeceras
            // (SearchResponse.posterHeaders), que PosterImage(url) descartaba
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(7.dp))
                    // CardView de search_result_grid sin tintar -> primaryGrayBackground
                    .background(colors.primaryGrayBackground)
            ) {
                ResultadoUiImage(
                    image = item.image,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        Text(
            text = item.name,
            color = colors.textColor,
            fontSize = 13.sp,
            textAlign = TextAlign.Center,
            maxLines = 2,
            minLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                // el CardView añade 2dp de marginBottom bajo el póster + 5dp de padding
                // del TextView → 7dp hasta el texto
                .padding(start = 5.dp, end = 5.dp, top = 7.dp, bottom = 5.dp)
        )
    }
}
