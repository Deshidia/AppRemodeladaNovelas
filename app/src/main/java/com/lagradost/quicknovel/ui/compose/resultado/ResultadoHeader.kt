package com.lagradost.quicknovel.ui.compose.resultado

import android.view.HapticFeedbackConstants
import android.os.Build
import androidx.compose.foundation.Image
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.ripple
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.transformations
import com.lagradost.quicknovel.util.BlurTransformation
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.ui.UiImage
import com.lagradost.quicknovel.ui.compose.AppNav
import com.lagradost.quicknovel.ui.compose.QNTheme
import coil3.network.httpHeaders

/**
 * Cabecera de la ficha: portada desenfocada de fondo (result_poster_blur), tarjeta
 * flotante con portada/título/proveedor/estado (result_info_header) y la cruz de cierre
 * (result_back), que se desvanecen al hacer scroll igual que en el fragment.
 */

/**
 * Banda desenfocada de 250dp de alto fijada arriba de la pantalla, con la portada a
 * alpha 0.3 como en result_poster_blur. El desenfoque se hace con Modifier.blur de
 * Compose (el original usaba un radio 11 sobre 1/3 de la imagen).
 */
@Composable
fun ResultadoBanner(image: UiImage?, modifier: Modifier = Modifier) {
    // setImage(radius = 11, sample = 3) del fragment: el blur se aplicaba sobre un bitmap
    // a 1/3 y se reescalaba ×3 → 33px a resolución completa (≈11dp en xxhdpi). El radio
    // en px era fijo, así que en dp depende de la densidad del dispositivo.
    val bannerBlur = with(LocalDensity.current) { (33f / this.density).dp }
    // Modifier.blur sólo existe a partir de Android 12 (RenderEffect): por debajo es un
    // no-op y la banda mostraba la portada nítida al 30%. En esos equipos se desenfoca el
    // bitmap con Coil, igual que hacía el fragment (radio 11 sobre la imagen a 1/3).
    val renderEffectBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val context = LocalContext.current
    val legacyBlur = remember {
        BlurTransformation(radius = 11, scale = 1f / 3f)
    }
    Box(modifier = modifier.fillMaxWidth().height(250.dp)) {
        when (image) {
            // setImage(res.image) del fragment pedía la portada CON sus cabeceras
            // (posterHeaders); PosterImage(url) las ignoraba y los proveedores que exigen
            // Referer dejaban la banda en blanco
            is UiImage.Image -> if (renderEffectBlur) {
                ResultadoUiImage(
                    image = image,
                    modifier = Modifier
                        .fillMaxSize()
                        .blur(bannerBlur)
                        .alpha(0.3f)
                )
            } else {
                AsyncImage(
                    model = ImageRequest.Builder(context)
                        .data(image.url)
                        .httpHeaders(image.networkHeaders())
                        .transformations(legacyBlur)
                        .build(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .alpha(0.3f)
                )
            }

            is UiImage.Bitmap -> if (renderEffectBlur) {
                Image(
                    bitmap = image.bitmap.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .blur(bannerBlur)
                        .alpha(0.3f)
                )
            } else {
                AsyncImage(
                    model = ImageRequest.Builder(context)
                        .data(image.bitmap)
                        .transformations(legacyBlur)
                        .build(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .alpha(0.3f)
                )
            }

            else -> Unit
        }
    }
}

/**
 * Tarjeta flotante de arriba (result_info_header): portada 100x150 clicable (abre la
 * imagen a pantalla completa), título expandible de 2 líneas (pulsación larga busca la
 * novela por título original), proveedor (pulsación larga abre la biblioteca filtrada),
 * estado de publicación y último capítulo. [fade] aplica el mismo desvanecimiento y
 * escala 0.95..1.0 del scroll listener del fragment; el contenedor no captura toques
 * (clickable=false en el XML), así que las zonas vacías llegan al contenido de abajo.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ResultadoInfoHeader(
    poster: UiImage?,
    title: String,
    provider: String?,
    status: String?,
    latest: String?,
    fade: Float,
    onPosterClick: () -> Unit,
    onTitleLongPress: () -> Unit,
    onProviderLongPress: () -> Unit,
    // Estado "título desplegado" subido a ResultadoContent: esta cabecera sale de la
    // composición al desvanecerse con el scroll (fade <= 0) y un remember() local
    // perdía el despliegue al volver arriba, mientras que el View original lo mantenía.
    titleExpanded: Boolean,
    onTitleExpandedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = QNTheme.colors
    val view = LocalView.current

    Row(
        modifier = modifier
            .fillMaxWidth()
            // fixPaddingStatusbar del fragment: la tarjeta no queda bajo la barra de estado
            .statusBarsPadding()
            .padding(10.dp)
            .graphicsLayer {
                alpha = fade
                scaleX = 0.95f + fade * 0.05f
                scaleY = 0.95f + fade * 0.05f
            },
        // el XML alinea la columna de textos arriba (height match_parent, contenido arriba)
        verticalAlignment = Alignment.Top
    ) {
        // portada 100x150 con esquinas de 7dp (dimen roundedImageRadius) y elevación 10dp
        Box(
            modifier = Modifier
                .width(100.dp)
                .height(150.dp)
                .shadow(10.dp, RoundedCornerShape(7.dp))
                .clip(RoundedCornerShape(7.dp))
                // CardView del fragment_result sin cardBackgroundColor: androidx usa el
                // fondo POR DEFECTO de CardView en tema oscuro (#424242), NO surfaceContainer
                .background(Color(0xFF424242))
                // foreground=selectableItemBackgroundBorderless: ripple circular sin recorte
                .combinedClickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = ripple(color = colors.textColor, bounded = false),
                    onClick = onPosterClick
                )
        ) {
            // la portada se pide con sus cabeceras, como setImage(res.image) del fragment
            when (poster) {
                is UiImage.Image -> ResultadoUiImage(
                    image = poster,
                    modifier = Modifier.fillMaxSize()
                )

                is UiImage.Bitmap -> Image(
                    bitmap = poster.bitmap.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )

                else -> Unit
            }
        }

        Column(
            modifier = Modifier
                .weight(1f)
                // El LinearLayout del XML daba a esta columna height=match_parent: la cabecera
                // media 150dp (la portada) y el texto que sobraba se RECORTABA en su borde
                // (clipChildren=true por defecto). Sin límite, el título desplegado, un
                // proveedor largo o un "Último capítulo: ..." que envuelve se dibujan DEBAJO
                // de la columna y SOLAPAN la tarjeta blanca: el recorte es el comportamiento
                // exacto del original.
                .height(150.dp)
                .clipToBounds()
                .padding(start = 10.dp)
        ) {
            // título: toque corto despliega, pulsación larga busca por título original.
            // El marginEnd de 40dp del XML es SOLO del título (para no chocar con la cruz).
            Text(
                text = title,
                color = colors.textColor,
                fontSize = 20.sp,
                maxLines = if (titleExpanded) 100 else 2,
                overflow = if (titleExpanded) TextOverflow.Clip else TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = 40.dp)
                    .combinedClickable(
                        onClick = { onTitleExpandedChange(!titleExpanded) },
                        onLongClick = {
                            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            onTitleLongPress()
                        }
                    )
            )

            // 19b7725: en vez del autor se muestra el PROVEEDOR de la novela (colorAccent,
            // bold); pulsación larga abre la biblioteca filtrada por ese proveedor
            Text(
                text = provider ?: stringResource(R.string.no_author),
                color = colors.colorAccent,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                // sin maxLines: el TextView original envolvía con nombres largos
                modifier = Modifier
                    .padding(top = 10.dp)
                    .combinedClickable(
                        onClick = {},
                        onLongClick = if (provider != null) {
                            {
                                view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                onProviderLongPress()
                            }
                        } else null
                    )
            )

            if (!status.isNullOrBlank()) {
                Text(
                    text = status,
                    color = colors.textColor,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 10.dp)
                )
            }

            if (latest != null) {
                Text(
                    text = latest,
                    color = colors.textColor,
                    fontSize = 14.sp,
                    // sin maxLines: el TextView original envolvía el nombre largo del capítulo
                    modifier = Modifier.padding(top = 10.dp)
                )
            }
        }
    }
}

/**
 * Cruz de cierre arriba a la derecha (result_back, icono blanco de 30dp). Se desvanece
 * con el scroll (140dp en el original) y solo es clicable mientras es visible; vuelve
 * atrás en la pila de navegación.
 */
@Composable
fun ResultadoBackButton(fade: Float, modifier: Modifier = Modifier) {
    val colors = QNTheme.colors
    Box(
        modifier = modifier
            // El fragment original SÍ bajaba la cruz bajo la barra de estado:
            // ResultFragment sumaba getStatusBarHeight() al topMargin del result_back
            // (margin 10dp del XML + statusbar). Con windowTranslucentStatus el
            // contenido se dibuja DEBAJO de la barra, así que sin ese inset la X
            // empezaba a 10dp del borde y quedaba tapada a medias (e intocable).
            .statusBarsPadding()
            .padding(10.dp)
            .size(30.dp)
            .alpha(fade)
            .then(
                if (fade > 0f) Modifier.clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    // la X del fragment_result no tiene background: sin ripple al tocar
                    indication = null,
                    onClick = { AppNav.goBack() }
                ) else Modifier
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_sharp_clear_24),
            contentDescription = stringResource(R.string.back_to_search),
            tint = colors.white,
            modifier = Modifier.size(30.dp)
        )
    }
}
