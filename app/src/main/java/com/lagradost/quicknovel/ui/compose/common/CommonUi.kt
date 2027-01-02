package com.lagradost.quicknovel.ui.compose.common

import android.graphics.Bitmap
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.network.NetworkHeaders
import coil3.network.httpHeaders
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.lagradost.quicknovel.DataStore.getKey
import com.lagradost.quicknovel.MainAPI
import com.lagradost.quicknovel.PROVIDER_ORDER
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.TTSGlobalState
import com.lagradost.quicknovel.TTSHelper
import com.lagradost.quicknovel.ui.UiImage
import com.lagradost.quicknovel.ui.compose.QNTheme

// ============================================================================
// Imágenes y estados de carga / error / vacío compartidos por todas las pantallas.
// Sustituyen a los layouts loading_*.xml, single_failed.xml y al shimmer de Facebook.
// ============================================================================

/**
 * Portada de novela redondeada usando Coil (equivalente a UiImage.setImage).
 *
 * [headers] son las cabeceras HTTP de la portada (`SearchResponse.posterHeaders`,
 * `LoadResponse.posterHeaders`, `UiImage.Image.headers`): el original las enviaba en
 * `ImageView.setImage(uiImage)` y la primera versión Compose las ignoraba, así que las
 * portadas de proveedores que exigen Referer/cookies (Readfromnet, WtrLab,
 * ReadOnlineFreeBook...) no cargaban o devolvían error.
 */
@Composable
fun PosterImage(
    url: String?,
    modifier: Modifier = Modifier,
    radius: Dp = 8.dp,
    contentDescription: String? = null,
    placeholderColor: Color = QNTheme.colors.boxItemBackground,
    headers: Map<String, String>? = null
) {
    val colors = QNTheme.colors
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(radius))
            .background(placeholderColor)
    ) {
        if (url != null) {
            AsyncImage(
                model = ImageRequest.Builder(LocalContext.current)
                    .data(url)
                    .httpHeaders(
                        NetworkHeaders.Builder().apply {
                            headers?.forEach { (key, value) -> add(key, value) }
                        }.build()
                    )
                    // el ImageLoader original de la app usaba crossfade(200)
                    .crossfade(200)
                    .build(),
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

/**
 * Sobrecarga para [UiImage] (lo que devuelven `SearchResponse.image`, `LoadResponse.image`...):
 * respeta sus cabeceras y pinta también las variantes Drawable y Bitmap, que el original
 * mostraba con `ImageView.setImage(uiImage)` y que `PosterImage(url)` perdía.
 */
@Composable
fun PosterImage(
    image: UiImage?,
    modifier: Modifier = Modifier,
    radius: Dp = 8.dp,
    contentDescription: String? = null,
    placeholderColor: Color = QNTheme.colors.boxItemBackground
) {
    when (image) {
        is UiImage.Image -> PosterImage(
            url = image.url,
            modifier = modifier,
            radius = radius,
            contentDescription = contentDescription,
            placeholderColor = placeholderColor,
            headers = image.headers
        )

        // setImageResource directo del loader original (mejor que Coil para recursos)
        is UiImage.Drawable -> Image(
            painter = painterResource(image.resId),
            contentDescription = contentDescription,
            contentScale = ContentScale.Crop,
            modifier = modifier
                .clip(RoundedCornerShape(radius))
                .background(placeholderColor)
        )

        is UiImage.Bitmap -> Image(
            bitmap = image.bitmap.asImageBitmap(),
            contentDescription = contentDescription,
            contentScale = ContentScale.Crop,
            modifier = modifier
                .clip(RoundedCornerShape(radius))
                .background(placeholderColor)
        )

        null -> Box(
            modifier = modifier
                .clip(RoundedCornerShape(radius))
                .background(placeholderColor)
        )
    }
}

/** Bloque de carga con barrido (reemplazo de ShimmerFrameLayout: base grayShimmer
 *  #DCDCDC con base_alpha 0.2, highlight 0.3 y duración @integer/loading_time = 2000ms;
 *  todos los includes loading_* del original vivían dentro de un ShimmerFrameLayout).
 *
 *  `color` permite replicar los placeholders cuyo fondo se fijaba por XML/código
 *  (p.ej. #424242 de las filas del historial). */
@Composable
fun LoadingPulse(
    modifier: Modifier = Modifier,
    radius: Dp = 3.dp,
    color: Color = Color(0xFFDCDCDC),
    baseAlpha: Float = 0.2f,
    highlightAlpha: Float = 0.3f,
    durationMillis: Int = 2000
) {
    val transition = rememberInfiniteTransition(label = "loading")
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = durationMillis, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "loadingSweep"
    )
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(radius))
            .drawBehind {
                // base: el color del placeholder al base_alpha del shimmer
                drawRect(color.copy(alpha = baseAlpha))
                // banda de brillo direccional: ShimmerFrameLayout pinta un MÁSCARA de
                // alpha sobre el color del propio hijo (grayShimmer), así que el brillo
                // también es del color del placeholder al highlight_alpha
                val band = size.width * 2f
                val x = progress * (size.width + band) - band
                drawRect(
                    brush = Brush.linearGradient(
                        listOf(
                            Color.Transparent,
                            color.copy(alpha = highlightAlpha),
                            Color.Transparent
                        ),
                        // tilt 20º por defecto de la librería
                        start = Offset(x, size.height / 2f - band * 0.18f),
                        end = Offset(x + band, size.height / 2f + band * 0.18f)
                    )
                )
            }
    )
}

/** Placeholder de portada mientras carga una lista (loading_poster.xml):
 *  100x140dp con radio loading_radius (3dp). */
@Composable
fun LoadingPoster(modifier: Modifier = Modifier) {
    LoadingPulse(
        modifier = modifier
            .width(100.dp)
            .height(140.dp),
        radius = 3.dp
    )
}

/** Línea de carga de texto (loading_line.xml / loading_line_short.xml):
 *  alto loading_line_height (15dp) y radio 3dp; la corta es de 120dp fijo. */
@Composable
fun LoadingLine(modifier: Modifier = Modifier, short: Boolean = false) {
    LoadingPulse(
        modifier = modifier
            .then(if (short) Modifier.width(120.dp) else Modifier.fillMaxWidth())
            .height(15.dp),
        radius = 3.dp
    )
}

/** Estado vacío con icono y texto (equivalente a los "nothing here" de la app). */
@Composable
fun EmptyState(
    iconRes: Int,
    text: String,
    modifier: Modifier = Modifier
) {
    val colors = QNTheme.colors
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            tint = colors.grayTextColor,
            modifier = Modifier.size(72.dp)
        )
        Text(
            text = text,
            color = colors.grayTextColor,
            fontSize = 15.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 16.dp)
        )
    }
}

/** Estado de error con reintento (equivalente a single_failed.xml). */
@Composable
fun ErrorState(
    message: String,
    onRetry: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val colors = QNTheme.colors
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            painter = painterResource(R.drawable.rderror),
            contentDescription = null,
            tint = colors.colorOngoing,
            modifier = Modifier.size(72.dp)
        )
        Text(
            text = message,
            color = colors.textColor,
            fontSize = 15.sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 16.dp)
        )
        if (onRetry != null) {
            RetryButton(
                text = stringResource(R.string.reload_error),
                onClick = onRetry,
                modifier = Modifier.padding(top = 16.dp)
            )
        }
    }
}

/** Botón de reintento independiente para [ErrorState] cuando hay acción. */
@Composable
fun RetryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = QNTheme.colors
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(20.dp))
            .background(colors.colorPrimary)
            .clickable(onClick = onClick)
            .padding(horizontal = 24.dp, vertical = 10.dp)
    ) {
        Text(text = text, color = colors.colorOnPrimary, fontWeight = FontWeight.SemiBold)
    }
}

/** Chip de metadatos (equivalente a result_tag.xml / ChipFilled). */
@Composable
fun MetaChip(
    text: String,
    modifier: Modifier = Modifier,
    background: Color = QNTheme.colors.primaryGrayBackground,
    contentColor: Color = QNTheme.colors.textColor
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(background)
            .padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        Text(
            text = text,
            color = contentColor,
            fontSize = 11.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** Icono clickable sin ripple cuadrado (acciones de toolbar). */
@Composable
fun IconAction(
    icon: ImageVector?,
    iconRes: Int?,
    contentDescription: String,
    modifier: Modifier = Modifier,
    tint: Color = QNTheme.colors.iconColor,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            // ActionMenuItemView del MaterialToolbar: celdas de menú de 48dp
            .size(48.dp)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        when {
            icon != null -> Icon(icon, contentDescription = contentDescription, tint = tint)
            iconRes != null -> Icon(
                painter = painterResource(iconRes),
                contentDescription = contentDescription,
                tint = tint
            )
        }
    }
}

// ============================================================================
// Mini reproductor TTS (reemplazo Compose de tts_mini_player.xml + TTSMiniPlayerBinder).
// Se usa en la actividad principal y dentro de la biblioteca.
// ============================================================================

@Composable
fun TtsMiniPlayer(
    info: TTSGlobalState.Info?,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val colors = QNTheme.colors
    val density = LocalDensity.current

    AnimatedVisibility(
        visible = info != null,
        // TTSMiniPlayerBinder: entra con translationY 16dp + alpha en 220ms;
        // al recibir null se oculta SIN animación de salida.
        enter = fadeIn(tween(220)) + slideInVertically(tween(220)) { with(density) { 16.dp.roundToPx() } },
        exit = ExitTransition.None,
        modifier = modifier
    ) {
        val current = info ?: return@AnimatedVisibility
        // CardView de tts_mini_player.xml: 56dp, primaryGrayBackground, radio 16dp,
        // elevación 8dp, foreground selectableItemBackground (ripple OPACO del tema
        // sobre el contenido, como cualquier CardView con foreground)
        val interaction = remember { MutableInteractionSource() }
        val pressed by interaction.collectIsPressedAsState()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .shadow(8.dp, RoundedCornerShape(16.dp))
                .clip(RoundedCornerShape(16.dp))
                .background(colors.primaryGrayBackground)
                .clickable(
                interactionSource = interaction,
                indication = null,
                onClick = { TTSGlobalState.openReader(context) }
            )
                .drawBehind {
                    // sheen: blanco translúcido de izquierda a derecha (#22FFFFFF -> #00FFFFFF);
                    // en el XML es el android:background del LinearLayout, es decir DEBAJO del contenido
                    drawRect(
                        brush = Brush.horizontalGradient(
                            listOf(Color(0x22FFFFFF), Color(0x00FFFFFF))
                        )
                    )
                }
                .drawWithContent {
                    // foreground=?attr/selectableItemBackground: el flash de presión
                    // (colorControlHighlight OPACO = textColor) se pintaba ENCIMA del contenido
                    drawContent()
                    if (pressed) drawRect(colors.textColor)
                }
                .padding(start = 8.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // Portada: tarjeta 40dp con fondo boxItemBackground y radio 10dp;
            // mientras no está cargada se ve el icono de relleno de 20dp gris
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.boxItemBackground),
                contentAlignment = Alignment.Center
            ) {
                val poster = current.poster
                if (poster != null) {
                    Image(
                        bitmap = poster.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(
                        painter = painterResource(R.drawable.ic_baseline_collections_bookmark_24),
                        contentDescription = null,
                        tint = colors.grayTextColor,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 12.dp, end = 4.dp)
            ) {
                Text(
                    text = current.bookTitle,
                    color = colors.textColor,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val chapter = current.chapterTitle?.asStringNull(context)
                if (!chapter.isNullOrBlank()) {
                    Text(
                        text = chapter,
                        color = colors.grayTextColor,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 1.dp)
                    )
                }
            }

            MiniPlayerIconButton(
                iconRes = R.drawable.ic_baseline_fast_rewind_24,
                contentDescription = stringResource(R.string.tts_mini_player_backward),
                size = 40.dp,
                tint = colors.textColor,
                onClick = { TTSGlobalState.skipBackward() }
            )
            // Play/pause: círculo colorPrimary de 44dp (tts_mini_player_play_bg)
            MiniPlayerIconButton(
                iconRes = if (current.status == TTSHelper.TTSStatus.IsRunning)
                    R.drawable.ic_baseline_pause_24 else R.drawable.ic_baseline_play_arrow_24,
                contentDescription = stringResource(R.string.tts_mini_player_play_pause),
                size = 44.dp,
                iconPadding = 10.dp,
                tint = colors.white,
                circle = true,
                onClick = { TTSGlobalState.playPause() },
                modifier = Modifier.padding(horizontal = 2.dp)
            )
            MiniPlayerIconButton(
                iconRes = R.drawable.ic_baseline_fast_forward_24,
                contentDescription = stringResource(R.string.tts_mini_player_forward),
                size = 40.dp,
                tint = colors.textColor,
                onClick = { TTSGlobalState.skipForward() }
            )
            // Detener: más discreto (36dp, gris)
            MiniPlayerIconButton(
                iconRes = R.drawable.ic_baseline_stop_24,
                contentDescription = stringResource(R.string.tts_mini_player_stop),
                size = 36.dp,
                iconPadding = 9.dp,
                tint = colors.grayTextColor,
                onClick = { TTSGlobalState.stop() }
            )
        }
    }
}

/**
 * ImageButton del mini reproductor: cuadrado con icono centrado (padding 8dp por
 * defecto) y ripple sin bordes; con [circle] dibuja el fondo circular colorPrimary.
 */
@Composable
private fun MiniPlayerIconButton(
    iconRes: Int,
    contentDescription: String,
    size: Dp,
    tint: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    iconPadding: Dp = 8.dp,
    circle: Boolean = false
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val colors = QNTheme.colors
    Box(
        modifier = modifier
            .size(size)
            .then(
                if (circle) {
                    Modifier
                        .clip(CircleShape)
                        .background(colors.colorPrimary)
                } else Modifier
            )
            .clickable(
                interactionSource = interaction,
                // tts_mini_player_play_bg: ripple #40FFFFFF (el círculo de colorPrimary) y
                // selectableItemBackgroundBorderless -> colorControlHighlight OPACO (textColor).
                // Se dibujan a mano: el ripple global opaco sustituiría sus alphas.
                indication = null,
                onClick = onClick
            )
            .then(
                if (circle && pressed) {
                    Modifier.drawBehind { drawCircle(Color(0x40FFFFFF)) }
                } else if (!circle && pressed) {
                    Modifier.drawBehind { drawCircle(colors.textColor) }
                } else Modifier
            )
            .padding(iconPadding),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = contentDescription,
            tint = tint,
            modifier = Modifier.fillMaxSize()
        )
    }
}

// ============================================================================
// Orden personalizado de proveedores (PROVIDER_ORDER).
// ============================================================================

/**
 * Aplica el orden guardado por el usuario ([PROVIDER_ORDER]) a la lista de proveedores.
 * Misma lógica que HomeViewModel: los proveedores guardados primero (en su orden), los
 * nuevos o reactivados se añaden al final en su posición por defecto.
 */
fun applyProviderOrder(apis: List<MainAPI>, savedOrder: List<String>): List<MainAPI> {
    if (savedOrder.isEmpty()) return apis
    val byName = apis.associateBy { it.name }
    val ordered = savedOrder.mapNotNull { byName[it] }
    val missing = apis.filter { api -> ordered.none { it.name == api.name } }
    return ordered + missing
}

/**
 * Lista de proveedores ya ordenada con [PROVIDER_ORDER], releyendo DataStore cada vez que
 * la lista base cambia o la composición se (re)crea.
 *
 * El HomeViewModel calcula homeApis UNA sola vez (LiveData lazy) y con la navegación
 * Compose (popUpTo saveState + restoreState) ese ViewModel sobrevive entre pestañas:
 * si solo se observara homeApis, al volver a la pantalla el orden arrastrado revertiría
 * al antiguo. El fragment original no tenía este problema porque cada instancia del
 * fragment creaba su propio HomeViewModel y re-leía el orden. Equivalente: re-aplicar
 * el orden guardado al (re)entrar aquí.
 */
@Composable
fun rememberOrderedProviders(raw: List<MainAPI>?): List<MainAPI>? {
    val context = LocalContext.current
    return remember(raw) {
        raw?.let { apis ->
            val saved = context.getKey<List<String>>(PROVIDER_ORDER).orEmpty()
            applyProviderOrder(apis, saved)
        }
    }
}
