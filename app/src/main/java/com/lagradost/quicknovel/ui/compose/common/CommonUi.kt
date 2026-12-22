package com.lagradost.quicknovel.ui.compose.common

import android.graphics.Bitmap
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.TTSGlobalState
import com.lagradost.quicknovel.TTSHelper
import com.lagradost.quicknovel.ui.compose.QNTheme

// ============================================================================
// Imágenes y estados de carga / error / vacío compartidos por todas las pantallas.
// Sustituyen a los layouts loading_*.xml, single_failed.xml y al shimmer de Facebook.
// ============================================================================

/** Portada de novela redondeada usando Coil (equivalente a UiImage.setImage). */
@Composable
fun PosterImage(
    url: String?,
    modifier: Modifier = Modifier,
    radius: Dp = 8.dp,
    contentDescription: String? = null
) {
    val colors = QNTheme.colors
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(radius))
            .background(colors.boxItemBackground)
    ) {
        if (url != null) {
            AsyncImage(
                model = ImageRequest.Builder(LocalContext.current)
                    .data(url)
                    .crossfade(true)
                    .build(),
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

/** Bloque de carga con pulso (reemplazo de ShimmerFrameLayout). */
@Composable
fun LoadingPulse(
    modifier: Modifier = Modifier,
    radius: Dp = 4.dp
) {
    val colors = QNTheme.colors
    val transition = rememberInfiniteTransition(label = "loading")
    val alpha by transition.animateFloat(
        initialValue = 0.25f,
        targetValue = 0.6f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "loadingAlpha"
    )
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(radius))
            .background(colors.grayTextColor.copy(alpha = alpha))
    )
}

/** Placeholder de portada mientras carga una lista (loading_poster.xml). */
@Composable
fun LoadingPoster(modifier: Modifier = Modifier) {
    LoadingPulse(
        modifier = modifier
            .width(88.dp)
            .height(138.dp),
        radius = 8.dp
    )
}

/** Línea de carga de texto (loading_line.xml / loading_line_short.xml). */
@Composable
fun LoadingLine(modifier: Modifier = Modifier, short: Boolean = false) {
    LoadingPulse(
        modifier = modifier
            .fillMaxWidth(if (short) 0.5f else 1f)
            .height(16.dp)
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
            .size(40.dp)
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

    AnimatedVisibility(
        visible = info != null,
        enter = fadeIn(tween(220)) + slideInVertically(tween(220)) { it / 2 },
        exit = fadeOut(tween(180)) + slideOutVertically(tween(180)) { it / 2 },
        modifier = modifier
    ) {
        val current = info ?: return@AnimatedVisibility
        // CardView de tts_mini_player.xml: 56dp, primaryGrayBackground, radio 16dp,
        // elevación 8dp y el degradado tts_mini_player_sheen encima
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .shadow(8.dp, RoundedCornerShape(16.dp))
                .clip(RoundedCornerShape(16.dp))
                .background(colors.primaryGrayBackground)
                .clickable { TTSGlobalState.openReader(context) }
                .drawWithContent {
                    drawContent()
                    // sheen: blanco translúcido de izquierda a derecha (#22FFFFFF -> #00FFFFFF)
                    drawRect(
                        brush = Brush.horizontalGradient(
                            listOf(Color(0x22FFFFFF), Color(0x00FFFFFF))
                        )
                    )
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
    Box(
        modifier = modifier
            .size(size)
            .then(
                if (circle) {
                    Modifier
                        .clip(CircleShape)
                        .background(QNTheme.colors.colorPrimary)
                } else Modifier
            )
            .clickable(
                interactionSource = interaction,
                indication = ripple(bounded = false),
                onClick = onClick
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
