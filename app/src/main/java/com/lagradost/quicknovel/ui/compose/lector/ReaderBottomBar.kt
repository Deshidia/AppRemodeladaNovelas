package com.lagradost.quicknovel.ui.compose.lector

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.TTSHelper
import com.lagradost.quicknovel.ui.OrientationType
import com.lagradost.quicknovel.ui.compose.QNTheme
import com.lagradost.quicknovel.util.divCeil

/**
 * Menú inferior del lector: equivale a reader_bottom_view_holder de read_main.xml.
 *  - tts_stop_time: cuenta atrás del temporizador de TTS.
 *  - botones redondos de capítulo anterior/siguiente (read_action_prev/next_chapter).
 *  - la píldora central: reader_bottom_view (rotar, TTS, capítulos, ajustes) cuando el TTS
 *    está parado, o reader_bottom_view_tts (retroceder, parar, pausa/play, avanzar) mientras
 *    el TTS está activo. Todos los botones dentro de la píldora son de 57dp y la píldora es
 *    el drawable nav_pill_bg (negro, esquinas de 100dp) con padding horizontal de 8dp.
 *
 * La rotación abre el mismo menú que View.popupMenu con OrientationType.entries (con el
 * checkmark del item seleccionado) y la entrada/salida es el desplazamiento vertical de
 * 200ms del ObjectAnimator original (sin fundido).
 */
@Composable
internal fun ReaderBottomBar(
    visible: Boolean,
    ttsStatus: TTSHelper.TTSStatus,
    ttsTimeRemaining: Long?,
    orientation: OrientationType,
    modifier: Modifier = Modifier,
    onSizeChanged: (Int) -> Unit,
    onPrevChapter: () -> Unit,
    onNextChapter: () -> Unit,
    onRotate: (Int) -> Unit,
    onStartTts: () -> Unit,
    onOpenChapters: () -> Unit,
    onOpenSettings: () -> Unit,
    onTtsBack: () -> Unit,
    onTtsStop: () -> Unit,
    onTtsPausePlay: () -> Unit,
    onTtsForward: () -> Unit,
) {
    val colors = QNTheme.colors
    val ttsRunning = ttsStatus != TTSHelper.TTSStatus.IsStopped

    AnimatedVisibility(
        visible = visible,
        enter = slideInVertically(animationSpec = tween(durationMillis = 200)) { it },
        exit = slideOutVertically(animationSpec = tween(durationMillis = 200)) { it },
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                // Altura REAL del menú (incluye el inset de navegación y el paddingBottom
                // de 24dp): la píldora de búsqueda legacy se coloca a esta altura desde el
                // borde inferior de la pantalla. Medida después de los padding daba el alto
                // del contenido sin esos huecos y la píldora quedaba 24dp + barra de
                // navegación demasiado abajo, tapando la última línea del capítulo.
                .onSizeChanged { onSizeChanged(it.height) }
                .navigationBarsPadding()
                // paddingBottom del reader_bottom_view_holder
                .padding(bottom = 24.dp),
        ) {
            // tts_stop_time: "TTS will stop in X min" (el original redondeaba hacia arriba)
            if (ttsTimeRemaining != null) {
                Text(
                    text = stringResource(R.string.sleep_format_stop)
                        .format(ttsTimeRemaining.divCeil(60_000L).toInt()),
                    color = colors.textColor,
                    fontSize = 14.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ReaderRoundIconButton(
                    iconRes = R.drawable.ic_chevron_left_24,
                    contentDescription = stringResource(R.string.read_action_prev_chapter),
                    onClick = onPrevChapter,
                )

                // pill_holder: 15dp de margen a cada lado de la píldora
                Box(
                    modifier = Modifier.padding(horizontal = 15.dp),
                ) {
                    // píldora negra redondeada (nav_pill_bg), altura 57dp, padding 8dp
                    Row(
                        modifier = Modifier
                            .height(57.dp)
                            .clip(RoundedCornerShape(100.dp))
                            .background(Color.Black)
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        if (ttsRunning) {
                            // reader_bottom_view_tts (los contentDescription son los mismos
                            // del XML antiguo, que reutilizaba las cadenas de la píldora)
                            ReaderPillIconButton(
                                iconRes = R.drawable.ic_baseline_fast_rewind_24,
                                contentDescription = stringResource(R.string.read_action_screen_rotation),
                                onClick = onTtsBack,
                            )
                            ReaderPillIconButton(
                                iconRes = R.drawable.ic_baseline_stop_24,
                                contentDescription = stringResource(R.string.read_action_tts),
                                onClick = onTtsStop,
                            )
                            ReaderPillIconButton(
                                iconRes = when (ttsStatus) {
                                    TTSHelper.TTSStatus.IsPaused -> R.drawable.ic_baseline_play_arrow_24
                                    TTSHelper.TTSStatus.IsRunning -> R.drawable.ic_baseline_pause_24
                                    TTSHelper.TTSStatus.IsStopped -> R.drawable.ic_baseline_play_arrow_24
                                },
                                contentDescription = stringResource(R.string.read_action_chapters),
                                onClick = onTtsPausePlay,
                            )
                            ReaderPillIconButton(
                                iconRes = R.drawable.ic_baseline_fast_forward_24,
                                contentDescription = stringResource(R.string.read_action_settings),
                                onClick = onTtsForward,
                            )
                        } else {
                            // rotación con su menú desplegable (popupMenu de OrientationType)
                            var rotateMenuOpen by remember { mutableStateOf(false) }
                            Box {
                                ReaderPillIconButton(
                                    iconRes = orientation.iconRes,
                                    contentDescription = stringResource(R.string.read_action_screen_rotation),
                                    onClick = { rotateMenuOpen = true },
                                )
                                DropdownMenu(
                                    expanded = rotateMenuOpen,
                                    onDismissRequest = { rotateMenuOpen = false },
                                    containerColor = colors.primaryBlackBackground,
                                ) {
                                    OrientationType.entries.forEach { entry ->
                                        DropdownMenuItem(
                                            leadingIcon = {
                                                // popupMenu: checkmark en el item seleccionado
                                                // e icono vacío en el resto
                                                if (entry.prefValue == orientation.prefValue) {
                                                    Icon(
                                                        painter = painterResource(R.drawable.ic_check_24),
                                                        contentDescription = null,
                                                        tint = colors.textColor,
                                                        modifier = Modifier.size(24.dp),
                                                    )
                                                } else {
                                                    Spacer(Modifier.size(24.dp))
                                                }
                                            },
                                            text = {
                                                Text(
                                                    text = stringResource(entry.stringRes),
                                                    color = colors.textColor,
                                                )
                                            },
                                            onClick = {
                                                rotateMenuOpen = false
                                                onRotate(entry.prefValue)
                                            },
                                        )
                                    }
                                }
                            }

                            ReaderPillIconButton(
                                iconRes = R.drawable.ic_baseline_volume_up_24,
                                contentDescription = stringResource(R.string.read_action_tts),
                                onClick = onStartTts,
                            )
                            ReaderPillIconButton(
                                iconRes = R.drawable.ic_baseline_list_24,
                                contentDescription = stringResource(R.string.read_action_chapters),
                                onClick = onOpenChapters,
                            )
                            ReaderPillIconButton(
                                iconRes = R.drawable.ic_outline_settings_24,
                                contentDescription = stringResource(R.string.read_action_settings),
                                onClick = onOpenSettings,
                            )
                        }
                    }
                }

                ReaderRoundIconButton(
                    iconRes = R.drawable.ic_chevron_right_24,
                    contentDescription = stringResource(R.string.read_action_next_chapter),
                    onClick = onNextChapter,
                )
            }
        }
    }
}
