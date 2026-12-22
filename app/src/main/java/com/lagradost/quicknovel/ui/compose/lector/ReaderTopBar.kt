package com.lagradost.quicknovel.ui.compose.lector

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.ui.compose.QNTheme

/**
 * Barra superior del lector: equivale al AppBarLayout read_toolbar_holder + MaterialToolbar
 * de read_main.xml. Botón atrás, título del libro (20sp) con subtítulo del capítulo (14sp)
 * centrados (android:gravity="center" del toolbar antiguo) y la acción del menú
 * read_toolbar_menu (mostrar texto original/traducido).
 *
 * Igual que el toolbar antiguo, un toque sobre la barra alterna la visibilidad de los menús
 * (viewModel.switchVisibility) y un long-press copia el capítulo al portapapeles. La
 * animación de entrada/salida es el desplazamiento vertical de 200ms del ObjectAnimator
 * original (sin fundido).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ReaderTopBar(
    visible: Boolean,
    title: String?,
    subtitle: String?,
    showOriginalText: Boolean,
    modifier: Modifier = Modifier,
    onBack: () -> Unit,
    onToggleOriginalText: () -> Unit,
    onToggleVisibility: () -> Unit,
    onCopyChapter: () -> Unit,
) {
    val colors = QNTheme.colors
    val context = LocalContext.current

    AnimatedVisibility(
        visible = visible,
        enter = slideInVertically(animationSpec = tween(durationMillis = 200)) { -it },
        exit = slideOutVertically(animationSpec = tween(durationMillis = 200)) { -it },
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier.background(colors.primaryGrayBackground)
        ) {
            // el antiguo fixPaddingStatusbar: el fondo se extiende bajo la barra de estado,
            // con el contenido de actionBarSize (56dp) justo debajo
            Box(
                modifier = Modifier
                    .statusBarsPadding()
                    .fillMaxWidth()
                    .height(56.dp)
                    // el toolbar entero alterna la visibilidad de los menús al tocarlo y
                    // copia el capítulo con un long-press (setOnClick/OnLongClickListener)
                    .combinedClickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onToggleVisibility,
                        onLongClick = onCopyChapter,
                    ),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_baseline_arrow_back_24),
                        // literal nuevo: no existía una cadena "atrás" en strings.xml
                        contentDescription = "Back",
                        tint = colors.iconColor,
                        modifier = Modifier
                            .size(48.dp)
                            .clickable(onClick = onBack)
                            .padding(12.dp),
                    )

                    // zona de título centrada (android:gravity="center" del MaterialToolbar)
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        // título por defecto de la Toolbar: TextAppearance.ActionBar.Title
                        Text(
                            text = title ?: "",
                            color = colors.textColor,
                            fontSize = 20.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (!subtitle.isNullOrBlank()) {
                            // subtítulo por defecto de la Toolbar: TextAppearance.ActionBar.Subtitle
                            Text(
                                text = subtitle,
                                color = colors.grayTextColor,
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    // item único de R.menu.read_toolbar_menu: alternar texto original/traducido
                    val actionTitle = context.getString(
                        if (showOriginalText) R.string.show_translated_text else R.string.show_original_text
                    )
                    Icon(
                        painter = painterResource(
                            if (showOriginalText) R.drawable.translate_24px
                            else R.drawable.ic_baseline_language_24
                        ),
                        contentDescription = actionTitle,
                        tint = colors.iconColor,
                        modifier = Modifier
                            .size(48.dp)
                            .clickable(onClick = onToggleOriginalText)
                            .padding(12.dp),
                    )
                }
            }
        }
    }
}
