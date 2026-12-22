package com.lagradost.quicknovel.ui.compose.lector

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.mvvm.Resource

/**
 * Overlays de estado del capítulo: equivalen a read_loading (spinner + loading_text +
 * read_loading_stop) y read_fail (fail_text) de read_main.xml.
 *
 * - [Resource.Loading]: spinner de 50dp teñido con @color/colorPrimary (el recurso estático,
 *   como el progressTint del XML), la URL que se está descargando/traduciendo debajo y,
 *   mientras se traduce de verdad, la cruz blanca para detener (close_24px, sin tint del
 *   tema en el layout antiguo).
 * - [Resource.Failure]: solo fail_text teñido con @color/colorPrimary (el XML antiguo no
 *   tenía icono de error).
 *
 * Ambos cubren la pantalla y consumen los toques: mientras están visibles, el contenido
 * (AndroidView con el RecyclerView) no recibe eventos, igual que el read_normal_layout
 * GONE del XML antiguo.
 */
@Composable
internal fun ReaderStateOverlays(
    loadingStatus: Resource<Boolean>?,
    translating: Boolean,
    translationStopped: Boolean,
    onStopTranslation: () -> Unit,
) {
    when (loadingStatus) {
        is Resource.Loading -> {
            // read_loading_stop se esconde en el acto al pulsarlo (isVisible = false) y
            // vuelve a aparecer cuando empieza una traducción nueva
            var stopHidden by remember { mutableStateOf(false) }
            LaunchedEffect(translating) {
                if (translating) stopHidden = false
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .consumeTouches(),
                contentAlignment = Alignment.Center,
            ) {
                CircularProgressIndicator(
                    // read_loading_bar: progressTint="@color/colorPrimary"
                    color = colorResource(R.color.colorPrimary),
                    modifier = Modifier.size(50.dp),
                )
                val url = loadingStatus.url
                if (!url.isNullOrBlank()) {
                    Text(
                        text = url,
                        // loading_text: textColor="@color/colorPrimary"
                        color = colorResource(R.color.colorPrimary),
                        fontSize = 14.sp,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 50.dp),
                    )
                }
                // read_loading_stop: solo visible mientras se traduce de verdad
                if (translating && !translationStopped && !stopHidden) {
                    Icon(
                        painter = painterResource(R.drawable.close_24px),
                        contentDescription = stringResource(R.string.stop_translation),
                        // el ImageButton antiguo no teñía la cruz: close_24px es blanco
                        tint = Color.White,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 24.dp, end = 16.dp)
                            .size(48.dp)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = {
                                    // como en el listener antiguo: ocultar de inmediato
                                    stopHidden = true
                                    onStopTranslation()
                                },
                            )
                            .padding(12.dp),
                    )
                }
            }
        }

        is Resource.Failure -> {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .consumeTouches(),
                contentAlignment = Alignment.Center,
            ) {
                // read_fail solo tenía fail_text centrado (con 50dp de marginTop superior)
                Text(
                    text = loadingStatus.errorString,
                    // fail_text: textColor="@color/colorPrimary"
                    color = colorResource(R.color.colorPrimary),
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 50.dp),
                )
            }
        }

        else -> {}
    }
}

/**
 * Consumidor de toques silencioso (sin ripple): deja pasar nada hacia el lector mientras
 * el overlay está visible, como hacía el FrameLayout GONE/visible del layout antiguo.
 */
private fun Modifier.consumeTouches(): Modifier = this.then(
    Modifier.clickable(
        interactionSource = MutableInteractionSource(),
        indication = null,
    ) {}
)
