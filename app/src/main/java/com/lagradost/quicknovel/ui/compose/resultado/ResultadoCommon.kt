package com.lagradost.quicknovel.ui.compose.resultado

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lagradost.quicknovel.ui.compose.QNTheme
import com.lagradost.quicknovel.ui.compose.common.LoadingLine

/**
 * Piezas pequeñas compartidas solo por la pantalla "Resultado" (ficha de novela).
 * El equivalente legacy de cada pieza se indica en el comentario.
 */

/** Despliega un Context hasta la [Activity] que lo contiene (para los diálogos legacy). */
fun Context.findActivity(): Activity? {
    var current: Context = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return null
}

/**
 * Chip de etiqueta de la ficha, equivalente a result_tag.xml: píldora con borde de 2dp
 * del color de acento (strokeColor colorAccent), texto del color normal y 13sp (este
 * fork no usa los colores sub/dub/type de la app oficial: sus etiquetas son esta
 * píldora con borde).
 *
 * El MaterialButton del XML tiene 40dp de alto con inset vertical de 6dp, así que la
 * píldora dibujada mide 28dp; el padding horizontal es el de los botones outlined
 * (16dp) y el texto va centrado.
 */
@Composable
fun ResultadoTagChip(
    text: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val colors = QNTheme.colors
    Box(
        modifier = modifier
            .height(28.dp)
            .clip(RoundedCornerShape(100.dp))
            .border(2.dp, colors.colorAccent, RoundedCornerShape(100.dp))
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = colors.textColor,
            fontSize = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * Chip de reseña, equivalente a los chips ChipReview / ChipReviewAlt de ReviewAdapter:
 * píldora rellena (Chip = 32dp de alto) con fondo y texto fijados por código (el estilo
 * no permitía fijarlos).
 */
@Composable
fun ResultadoReviewChip(
    text: String,
    background: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .height(32.dp)
            .clip(RoundedCornerShape(100.dp))
            .background(background)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = contentColor,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * Chip de filtro de capítulos, equivalente a ChipFilled (styles.xml) con los selectores
 * chip_color / chip_color_text: sin marcar = fondo gris (primaryGrayBackground) y texto
 * normal; marcado = píldora blanca con texto negro. Chip = 32dp de alto y el texto del
 * filtro usa el labelLarge de M3 (14sp).
 *
 * Ojo: el marcado usa @color/whiteText y @color/blackText (constantes #FFF/#000), no
 * los attrs ?attr/white y ?attr/primaryBlackBackground que cambian con el tema claro.
 */
@Composable
fun ResultadoFilterChip(
    text: String,
    checked: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = QNTheme.colors
    // whiteText (#FFF) y blackText (#000) de colors.xml, fijos en ambos temas
    val bg = if (checked) Color.White else colors.primaryGrayBackground
    val fg = if (checked) Color.Black else colors.textColor
    Box(
        modifier = modifier
            .height(32.dp)
            .clip(RoundedCornerShape(100.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = fg,
            fontSize = 14.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * Columna de estadística de la ficha (result_views / result_rating / result_chapters):
 * valor grande arriba y etiqueta gris debajo, centrados.
 */
@Composable
fun ResultadoStatColumn(
    value: String,
    label: String,
    modifier: Modifier = Modifier,
) {
    val colors = QNTheme.colors
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = value,
            color = colors.textColor,
            fontSize = 17.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = label,
            color = colors.grayTextColor,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * Separador "Descarga parcial desde N +" equivalente a los chapter_stroke de
 * simple_chapter.xml: línea DISCONTINUA de 2dp del color primario (drawable stroke_line:
 * dashWidth 10dp, dashGap 8dp) a cada lado del texto (12sp, colorPrimary, separado con
 * 10dp de margen horizontal), como el LinearLayout original.
 */
@Composable
fun ResultadoChapterStroke(
    text: String,
    modifier: Modifier = Modifier,
) {
    val colors = QNTheme.colors
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        StrokeDashedLine(color = colors.colorPrimary, modifier = Modifier.weight(1f))
        Text(
            text = text,
            color = colors.colorPrimary,
            fontSize = 12.sp,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 10.dp)
        )
        StrokeDashedLine(color = colors.colorPrimary, modifier = Modifier.weight(1f))
    }
}

/** Línea discontinua de 2dp, el drawable stroke_line de simple_chapter.xml. */
private fun Modifier.strokeDashedLine(color: Color): Modifier = drawBehind {
    val stroke = 2.dp.toPx()
    val dash = PathEffect.dashPathEffect(floatArrayOf(10.dp.toPx(), 8.dp.toPx()))
    drawLine(
        color = color,
        start = Offset(0f, size.height / 2f),
        end = Offset(size.width, size.height / 2f),
        strokeWidth = stroke,
        pathEffect = dash
    )
}

@Composable
private fun StrokeDashedLine(color: Color, modifier: Modifier = Modifier) {
    Box(modifier = modifier.height(2.dp).strokeDashedLine(color))
}

/**
 * Esqueleto de una reseña, equivalente a loading_review.xml: línea larga, una corta de
 * 120dp y tres largas con 15dp de separación y 30dp de aire al final. Los 20dp de
 * padding horizontal son los 10dp del propio include + los 10dp de result_scroll_padding.
 */
@Composable
fun ResultadoReviewLoadingItem(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
    ) {
        LoadingLine()
        LoadingLine(modifier = Modifier.width(120.dp).padding(top = 15.dp))
        LoadingLine(modifier = Modifier.padding(top = 15.dp))
        LoadingLine(modifier = Modifier.padding(top = 15.dp))
        LoadingLine(modifier = Modifier.padding(top = 15.dp))
        Spacer(modifier = Modifier.height(30.dp))
    }
}

/** Texto gris pequeño reutilizado por varias pestañas. */
@Composable
fun ResultadoSmallGrayText(
    text: String,
    modifier: Modifier = Modifier,
) {
    val colors = QNTheme.colors
    Text(
        text = text,
        color = colors.grayTextColor,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        modifier = modifier
    )
}

/** Botón de texto con icono debajo, equivalente a los TextButton con drawableBottomCompat
 *  de views_and_rating (fragment_result.xml): estilo TextButton de styles.xml — 16sp,
 *  50dp de alto, sin límite de líneas (el TextView original envolvía) y el icono justo
 *  debajo del texto.
 */
@Composable
fun ResultadoIconTextButton(
    text: String,
    icon: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    fontWeight: FontWeight = FontWeight.Normal,
    onClick: () -> Unit,
) {
    val colors = QNTheme.colors
    Column(
        modifier = modifier
            .height(50.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = text,
            color = colors.textColor,
            fontSize = 16.sp,
            fontWeight = fontWeight
        )
        Box(modifier = Modifier.padding(top = 2.dp)) { icon() }
    }
}

/**
 * Equivalente al estilo WhiteButton (styles.xml): botón de 40dp relleno con el color de
 * texto y letra oscura en negrita de 15sp (textSize de NiceButton), sin mayúsculas.
 * Con [enabled] = false queda sin click y con la opacidad [disabledAlpha] (0.5 en el
 * fragment para los botones de descarga, 0.4 para "Copiar a…").
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ResultadoPrimaryButton(
    text: String,
    modifier: Modifier = Modifier,
    iconRes: Int? = null,
    iconSize: Dp = 20.dp,
    enabled: Boolean = true,
    disabledAlpha: Float = 0.5f,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
) {
    val colors = QNTheme.colors
    val shape = RoundedCornerShape(4.dp)
    Row(
        modifier = modifier
            .height(40.dp)
            .alpha(if (enabled) 1f else disabledAlpha)
            .clip(shape)
            .background(colors.textColor)
            .border(1.dp, colors.iconGrayBackground, shape)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        if (iconRes != null) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = colors.iconGrayBackground,
                modifier = Modifier.size(iconSize)
            )
        }
        Text(
            text = text,
            color = colors.iconGrayBackground,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            // iconPadding por defecto de MaterialButton (8dp)
            modifier = Modifier.padding(start = if (iconRes != null) 8.dp else 0.dp)
        )
    }
}

/**
 * Equivalente al estilo BlackButton (styles.xml): botón de 40dp relleno con
 * iconGrayBackground y texto/icono del color de texto normal (15sp negrita).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ResultadoSecondaryButton(
    text: String,
    modifier: Modifier = Modifier,
    iconRes: Int? = null,
    iconSize: Dp = 18.dp,
    enabled: Boolean = true,
    disabledAlpha: Float = 0.5f,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
) {
    val colors = QNTheme.colors
    val shape = RoundedCornerShape(4.dp)
    Row(
        modifier = modifier
            .height(40.dp)
            .alpha(if (enabled) 1f else disabledAlpha)
            .clip(shape)
            .background(colors.iconGrayBackground)
            .border(1.dp, colors.textColor, shape)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        if (iconRes != null) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = colors.textColor,
                modifier = Modifier.size(iconSize)
            )
        }
        Text(
            text = text,
            color = colors.textColor,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            // iconPadding por defecto de MaterialButton (8dp)
            modifier = Modifier.padding(start = if (iconRes != null) 8.dp else 0.dp)
        )
    }
}
