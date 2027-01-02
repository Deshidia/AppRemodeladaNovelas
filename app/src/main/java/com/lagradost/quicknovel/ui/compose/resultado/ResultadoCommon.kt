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
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.lagradost.quicknovel.ui.UiImage
import com.lagradost.quicknovel.ui.compose.QNTheme
import com.lagradost.quicknovel.ui.compose.common.LoadingLine
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.fromHtml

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
 * Chip de etiqueta de la ficha. En el original NO se usaba ningún layout: ResultFragment
 * creaba Chips por código con ChipDrawable.createFromAttributes(R.style.ChipFilled),
 * es decir un chip M3 Filter RELLENO de 32dp con esquinas de 8dp, texto de 14sp en
 * textColor (fijado en código con setTextColor) y fondo gris. El stroke del estilo
 * (white_transparent_toggle, 2dp) solo era visible CON FOCO (navegación por D-pad):
 * anillo blanco de 2dp; en táctil sigue sin haber borde.
 */
@Composable
fun ResultadoTagChip(
    text: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
) {
    val colors = QNTheme.colors
    var focused by remember { mutableStateOf(false) }
    Box(
        modifier = modifier
            .height(32.dp) // chip M3 Filter: 32dp de alto
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(8.dp)) // esquinas del chip M3, no stadium
            .background(colors.primaryGrayBackground)
            // chipStrokeWidth 2dp + chipStrokeColor white_transparent_toggle:
            // ?attr/white solo en state_focused, transparente el resto
            .border(
                width = 2.dp,
                color = if (focused) colors.white else Color.Transparent,
                shape = RoundedCornerShape(8.dp)
            )
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            color = colors.textColor,
            fontSize = 14.sp, // labelLarge de M3, tamaño del texto del chip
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
            .clip(RoundedCornerShape(8.dp)) // esquinas del chip M3, no stadium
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
    var focused by remember { mutableStateOf(false) }
    // Chip heredado (ChipFilled): ensureMinTouchTargetSize=true hace que la VISTA mida
    // 48dp y la píldora de 32dp (chipMinHeight) quede centrada, igual que ResultadoTagChip.
    // Con un slot de 32dp la barra de filtros quedaba 16dp más baja que la original.
    Box(modifier = modifier.height(48.dp), contentAlignment = Alignment.Center) {
    Box(
        modifier = Modifier
            .height(32.dp)
            .onFocusChanged { focused = it.isFocused }
            .clip(RoundedCornerShape(8.dp)) // esquinas del chip M3, no stadium
            .background(bg)
            // mismo stroke de ChipFilled: anillo blanco 2dp solo con foco
            .border(
                width = 2.dp,
                color = if (focused) colors.white else Color.Transparent,
                shape = RoundedCornerShape(8.dp)
            )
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
            fontSize = 17.sp
            // los TextView del XML (result_views/result_rating/result_chapters) no tenían
            // maxLines: valores largos como "Sin información" envuelven a 2 líneas
        )
        Text(
            text = label,
            color = colors.grayTextColor,
            fontSize = 12.sp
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
        // El XML conserva el marginBottom 15dp de la última línea + la View final de 30dp:
        // 45dp de aire total entre bloques de reseña (no 30dp)
        Spacer(modifier = Modifier.height(45.dp))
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
    val interaction = remember { MutableInteractionSource() }
    Column(
        modifier = modifier
            .height(50.dp)
            // @style/TextButton: fondo selectableItemBackgroundBorderless (ripple
            // unbounded, colorControlHighlight opaco), sin clip
            .combinedClickable(
                interactionSource = interaction,
                indication = ripple(color = colors.textColor, bounded = false),
                onClick = onClick
            ),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // TextView de 50dp con gravity por defecto (top): el texto queda ARRIBA
        Text(
            text = text,
            color = colors.textColor,
            fontSize = 16.sp,
            fontWeight = fontWeight
        )
        // drawableBottomCompat SIN drawablePadding: el icono se dibuja INMEDIATAMENTE
        // debajo del texto (el TextView original no estiraba el hueco hasta el fondo
        // del botón), no anclado al borde inferior de los 50dp.
        Box { icon() }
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
            // WhiteButton solo define strokeColor; MaterialButton NO pinta borde por
            // defecto (strokeWidth=0 en MaterialButtonHelper) y outline_drawable_less
            // solo dibuja en estado focused -> sin borde en reposo
            .combinedClickable(
                // El fragment ponía isClickable = ePubGeneration / canClick: un botón
                // "desactivado" (atenuado) NO responde al toque ni a la pulsación larga.
                enabled = enabled,
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(color = colors.primaryBlackBackground),
                onClick = onClick,
                onLongClick = onLongClick
            )
            // NiceButton: android:padding 5dp
            .padding(5.dp),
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
            // mtrl_btn_icon_padding por defecto del AAR material 1.13.0 = 8dp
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
    // text null = botón SOLO de icono (el bookmark de bottom_preview.xml no define
    // android:text; el tools:text="Bookmark" era solo de preview)
    text: String?,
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
            .background(colors.iconGrayBackground)
            // BlackButton solo define strokeColor: MaterialButton NO pinta borde por
            // defecto (strokeWidth=0) -> sin borde en reposo, como el original
            .combinedClickable(
                // isClickable = canClick / isEnabled = rules.isNotEmpty() del fragment:
                // atenuado significa que no hace nada al tocarlo
                enabled = enabled,
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(color = colors.textColor),
                onClick = onClick,
                onLongClick = onLongClick
            )
            // NiceButton: android:padding 5dp
            .padding(5.dp),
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
        if (text != null) {
            Text(
                text = text,
                color = colors.textColor,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                // mtrl_btn_icon_padding por defecto del AAR material 1.13.0 = 8dp
                modifier = Modifier.padding(start = if (iconRes != null) 8.dp else 0.dp)
            )
        }
    }
}

/**
 * Texto enriquecido con el MISMO preprocesado que UIHelper.html() del original
 * (trim() + "\n" -> "<br>" antes de HtmlCompat): el parser trata los saltos de línea del
 * origen como espacios en blanco, así que sin ese paso la sinopsis y las reseñas pierden
 * sus párrafos.
 */
fun resultadoHtml(text: String): AnnotatedString =
    AnnotatedString.fromHtml(text.trim().replace("\n", "<br>"))

/** Cabeceras de red de una UiImage.Image (posterHeaders: Referer, etc.). */
fun UiImage.Image.networkHeaders(): NetworkHeaders =
    NetworkHeaders.Builder().apply {
        headers?.forEach { (name, value) -> set(name, value) }
    }.build()

/**
 * Imagen de la ficha equivalente a ImageView.setImage(uiImage) del original: la url se
 * pide CON sus cabeceras (posterHeaders) y las variantes Bitmap y Drawable también se
 * pintan; PosterImage(url) ignoraba ambas cosas.
 */
@Composable
fun ResultadoUiImage(
    image: UiImage?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
) {
    val context = LocalContext.current
    when (image) {
        is UiImage.Image -> {
            val model = remember(image.url, image.headers) {
                ImageRequest.Builder(context)
                    .data(image.url)
                    // el ImageLoader original usaba crossfade(200)
                    .crossfade(200)
                    .httpHeaders(image.networkHeaders())
                    .build()
            }
            AsyncImage(
                model = model,
                contentDescription = null,
                contentScale = contentScale,
                modifier = modifier
            )
        }

        is UiImage.Bitmap -> Image(
            bitmap = image.bitmap.asImageBitmap(),
            contentDescription = null,
            contentScale = contentScale,
            modifier = modifier
        )

        is UiImage.Drawable -> Image(
            painter = painterResource(image.resId),
            contentDescription = null,
            contentScale = contentScale,
            modifier = modifier
        )

        null -> Unit
    }
}
