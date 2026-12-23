package com.lagradost.quicknovel.ui.compose.lector

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ripple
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.ui.compose.AppFontFamily
import com.lagradost.quicknovel.ui.compose.QNTheme
import com.lagradost.quicknovel.mvvm.Resource

/**
 * Overlays de estado del capítulo: equivalen a read_loading (spinner + loading_text +
 * read_loading_stop) y read_fail (fail_text) de read_main.xml.
 *
 * - [Resource.Loading]: spinner de 50dp, la URL que se está descargando/traduciendo debajo
 *   y, mientras se traduce de verdad, la cruz para detener (close_24px).
 * - [Resource.Failure]: solo fail_text centrado.
 *
 * En el original ReadActivity2 llamaba config.setArgs(...) sobre el spinner/texto/cruz
 * (TextAdapter.setArgs), que les FORZABA el color de texto actual del lector en runtime
 * (por defecto #cccccc y configurable en Ajustes), anulando los progressTint/textColor del
 * XML. Por eso todo se tiñe con [readerTextColor] y no con colorPrimary.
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
    readerTextColor: Int,
    /** Fuente de loading_text: cachedFont de TextConfig (fuente del lector o serif). */
    readerFontFamily: FontFamily,
    onStopTranslation: () -> Unit,
) {
    val textColor = Color(readerTextColor)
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
                    // config.setArgs() del original: tinte = color de texto del lector
                    color = textColor,
                    modifier = Modifier.size(50.dp),
                )
                val url = loadingStatus.url
                if (!url.isNullOrBlank()) {
                    Text(
                        text = url,
                        // loading_text recoloreado por updateOtherTextConfig (CONFIG_COLOR)
                        color = textColor,
                        // y el original le aplicaba CONFIG_FONT: cachedFont de TextConfig
                        // (fuente del lector elegida, o el serif de read_text por defecto)
                        fontFamily = readerFontFamily,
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
                        // imageTintList = ColorStateList.valueOf(config.textColor)
                        tint = textColor,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 24.dp, end = 16.dp)
                            .size(48.dp)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                // read_loading_stop: selectableItemBackgroundBorderless
                                indication = ripple(color = QNTheme.colors.textColor, bounded = false),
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
                // read_fail solo tenía fail_text centrado (con 50dp de marginTop superior);
                // sin style propio hereda AppTextViewStyle => Product Sans regular 14sp
                Text(
                    text = loadingStatus.errorString,
                    // fail_text lleva android:textColor=@color/colorPrimary en el XML y
                    // updateOtherTextConfig NUNCA lo retiñe: siempre azul
                    color = Color(0xFF3D50FA),
                    fontFamily = AppFontFamily,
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
