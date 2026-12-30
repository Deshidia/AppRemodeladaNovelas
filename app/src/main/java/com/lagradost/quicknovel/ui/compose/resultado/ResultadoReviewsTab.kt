package com.lagradost.quicknovel.ui.compose.resultado

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.ripple
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.fromHtml
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.border
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lagradost.quicknovel.UserReview
import com.lagradost.quicknovel.ui.compose.QNTheme
import com.lagradost.quicknovel.ui.result.MAX_SYNO_LENGH
import com.lagradost.quicknovel.util.SettingsHelper.getRatingReview
import com.lagradost.quicknovel.util.UIHelper.html

/**
 * Pestaña "Reseñas" de la ficha: tarjetas de reseña con avatar, autor, fecha, chips de
 * puntuación y cuerpo expandible. Portado de result_review.xml + ReviewAdapter.
 */

/**
 * Tarjeta de una reseña. Igual que ReviewAdapter: el cuerpo se trunca a
 * [MAX_SYNO_LENGH] caracteres y se expande al tocarlo; el título se oculta si viene
 * vacío; el chip "Overall" usa el estilo ChipReviewAlt (fondo del color de texto, letra
 * gris) y el resto ChipReview (fondo gris, letra normal).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ResultadoReviewCard(
    review: UserReview,
    modifier: Modifier = Modifier,
) {
    val colors = QNTheme.colors
    val context = LocalContext.current

    val expandedText = review.review.replace("\n", "")
    var expandedBody = expandedText
    if (expandedBody.length > MAX_SYNO_LENGH) {
        expandedBody = expandedBody.substring(0, MAX_SYNO_LENGH) + "..."
    }
    var isExpanded by remember(review.review) { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 2.5.dp)
            .clip(RoundedCornerShape(5.dp))
            .background(colors.boxItemBackground)
            .padding(5.dp)
    ) {
        Row {
            // avatar circular de 50dp con el outline de 2dp (outline_big_25_gray, blanco 20%);
            // en el XML el CardView llevaba layout_gravity=center_vertical: centrado en la fila
            Box(
                modifier = Modifier
                    .align(Alignment.CenterVertically)
                    .size(50.dp)
                    .clip(RoundedCornerShape(25.dp))
                    .border(2.dp, colors.white.copy(alpha = 0.2f), RoundedCornerShape(25.dp))
                    // CardView del avatar sin backgroundTint: fondo POR DEFECTO de CardView
                    // en tema oscuro (#424242), no boxItemBackground
                    .background(Color(0xFF424242)),
                contentAlignment = Alignment.Center
            ) {
                com.lagradost.quicknovel.ui.compose.common.PosterImage(
                    url = review.avatarUrl,
                    modifier = Modifier.fillMaxWidth().height(50.dp),
                    radius = 0.dp
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(5.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = review.username ?: "",
                        color = colors.textColor,
                        // el TextView sin textSize del XML usa los 14sp por defecto
                        fontSize = 14.sp,
                        modifier = Modifier.padding(horizontal = 10.dp)
                    )
                    Text(
                        text = review.reviewDate ?: "",
                        color = colors.grayTextColor,
                        fontSize = 14.sp,
                        textAlign = androidx.compose.ui.text.style.TextAlign.End,
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 10.dp)
                    )
                }

                // chips de puntuación (overall + por categoría). En el XML el ChipGroup
                // usaba chipSpacingHorizontal 5dp y chipSpacingVertical -7dp, pero sus
                // chips M3 median 48dp de alto (píldora de 32dp centrada): el paso real
                // entre filas era 48-7 = 41dp. Estos chips ya son la píldora de 32dp
                // "pelada", así que el mismo -7dp daba un paso de 25dp y las filas se
                // SOLAPABAN 7dp al envolver. Mismo paso que el original: 32 + 9 = 41dp.
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    review.rating?.let { rating ->
                        ResultadoReviewChip(
                            text = "Overall ${context.getRatingReview(rating)}",
                            background = colors.textColor,
                            contentColor = colors.primaryGrayBackground
                        )
                    }
                    review.ratings?.forEach { (score, label) ->
                        ResultadoReviewChip(
                            text = "$label ${context.getRatingReview(score)}",
                            background = colors.primaryGrayBackground,
                            contentColor = colors.textColor
                        )
                    }
                }
            }
        }

        // título opcional (html)
        val title = review.reviewTitle
        if (!title.isNullOrBlank()) {
            Text(
                text = AnnotatedString.fromHtml(title),
                color = colors.textColor,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(top = 10.dp, bottom = 5.dp)
            )
        }

        // cuerpo expandible (html des-escapado, igual que reviewBody.html())
        // result_review.xml: el TextView del cuerpo no tiene background — sin ripple
        Text(
            text = AnnotatedString.fromHtml(
                if (isExpanded) expandedText else expandedBody
            ),
            color = colors.textColor,
            fontSize = 14.sp,
            modifier = Modifier
                .padding(bottom = 5.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { isExpanded = !isExpanded }
        )
    }
}

/**
 * Esqueletos de carga de las reseñas (resultview_reviews_loading): tres bloques de
 * líneas de shimmer, igual que loading_review.xml repetido tres veces.
 */
@Composable
fun ResultadoReviewsLoading(modifier: Modifier = Modifier) {
    Column(modifier = modifier.fillMaxWidth().padding(top = 10.dp)) {
        ResultadoReviewLoadingItem()
        ResultadoReviewLoadingItem()
        ResultadoReviewLoadingItem()
    }
}
