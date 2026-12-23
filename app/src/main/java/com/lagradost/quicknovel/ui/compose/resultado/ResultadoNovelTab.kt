package com.lagradost.quicknovel.ui.compose.resultado

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.ripple
import androidx.compose.foundation.clickable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.fromHtml
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lagradost.quicknovel.DownloadProgressState
import com.lagradost.quicknovel.DownloadState
import com.lagradost.quicknovel.LoadResponse
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.StreamResponse
import com.lagradost.quicknovel.ui.compose.AppNav
import com.lagradost.quicknovel.ui.compose.QNTheme
import com.lagradost.quicknovel.ui.result.MAX_SYNO_LENGH
import com.lagradost.quicknovel.ui.result.ResultViewModel
import com.lagradost.quicknovel.ui.search.SearchViewModel
import com.lagradost.quicknovel.ui.txt
import com.lagradost.quicknovel.util.SettingsHelper.getRating
import com.lagradost.quicknovel.util.UIHelper
import com.lagradost.quicknovel.util.UIHelper.html
import com.lagradost.quicknovel.util.UIHelper.humanReadableByteCountSI

/**
 * Pestaña "Novela" de la ficha: estadísticas, sinopsis expandible, línea de autor con
 * nombres alternativos, etiquetas y el bloque de descarga (progreso + botones), portado
 * de la sección result_novel_holder de fragment_result.xml.
 */

/** Rojo fijo @color/colorPrimaryRed (colors.xml), no pertenece al tema dinámico. */
private val ColorPrimaryRed = Color(0xFFD50000)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ResultadoNovelTab(
    viewModel: ResultViewModel,
    searchViewModel: SearchViewModel,
    res: LoadResponse,
    downloadState: DownloadProgressState?,
    onContentMeasured: (Int) -> Unit = {},
) {
    val colors = QNTheme.colors
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val repo = viewModel.repo

    // Alto medido del contenido de la pestaña: ResultFragment.updateScrollHeight lo usaba
    // para el paddingBottom del holder (pantalla - tarjeta)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .onSizeChanged { onContentMeasured(it.height) }
    ) {

        // ==== Estadísticas: Views / Rating / Chapters (views_and_rating) ====
        // 10dp de result_scroll_padding + 10dp de layout_margin del LinearLayout (todos lados)
        Row(
            modifier = Modifier.padding(
                start = 20.dp, end = 20.dp, top = 10.dp, bottom = 10.dp
            )
        ) {
            Box(modifier = Modifier.weight(1f)) {
                ResultadoStatColumn(
                    value = res.views?.let { humanReadableByteCountSI(it) }
                        ?: stringResource(R.string.no_data),
                    label = stringResource(R.string.views)
                )
            }
            Box(modifier = Modifier.weight(1f)) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = res.rating?.let { context.getRating(it) }
                            ?: stringResource(R.string.no_data),
                        color = colors.textColor,
                        fontSize = 17.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = res.peopleVoted?.let { stringResource(R.string.votes_format, it) }
                            ?: stringResource(R.string.no_data),
                        color = colors.grayTextColor,
                        fontSize = 12.sp
                        // sin padding extra: el XML apila rating y votos sin separación
                    )
                }
            }
            if (res is StreamResponse) {
                // Con la lista de capítulos vacía (ficha desde tarjeta o fallback offline)
                // se muestra el último total detectado en la tarjeta guardada, no un 0 engañoso
                val cachedTotal = viewModel.storedTotalChapterCount() ?: 0
                val shownTotal = maxOf(res.data.size, cachedTotal)
                Box(modifier = Modifier.weight(1f)) {
                    ResultadoStatColumn(
                        value = shownTotal.toString(),
                        label = if (shownTotal == 1) {
                            stringResource(R.string.chapter)
                        } else {
                            stringResource(R.string.chapters)
                        }
                    )
                }
            }
        }

        // línea divisoria (alpha 0.5 sobre textColor): margin 5dp + scroll padding 10dp
        Box(
            modifier = Modifier
                .padding(start = 15.dp, end = 15.dp, top = 5.dp, bottom = 5.dp)
                .fillMaxWidth()
                .height(1.dp)
                .background(colors.textColor.copy(alpha = 0.5f))
        )

        // ==== Sinopsis expandible (result_synopsis_text) ====
        val synopsis = res.synopsis
        if (synopsis != null) {
            var synopsisExpanded by remember(res.synopsis) { mutableStateOf(false) }
            val truncated = if (synopsis.length > MAX_SYNO_LENGH) {
                synopsis.substring(0, MAX_SYNO_LENGH) + "..."
            } else {
                synopsis
            }
            // html() des-escapa entidades y convierte <b>/<i>/<br> en spans, como
            // TextView.setText(x.html()) del fragment: se pinta el Spanned entero
            Text(
                text = AnnotatedString.fromHtml(
                    if (synopsisExpanded) synopsis else truncated
                ),
                color = colors.textColor,
                fontSize = 14.sp,
                modifier = Modifier
                    .padding(horizontal = 10.dp)
                    .fillMaxWidth()
                    // el TextView de la sinopsis no tiene background: sin ripple al tocar
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { synopsisExpanded = !synopsisExpanded }
            )
        } else {
            Text(
                text = "...",
                color = colors.textColor,
                fontSize = 14.sp,
                modifier = Modifier.padding(horizontal = 10.dp)
            )
        }

        // ==== "Autor: X" + nombres alternativos (setupAuthorLine) ====
        val authorName = res.author?.trim()?.takeIf { it.isNotBlank() }
        val altNames = res.alternativeNames.orEmpty()
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
        if (authorName != null) {
            var altNamesVisible by remember(res.name) { mutableStateOf(false) }
            val authorUrl = res.authorUrl?.takeIf { it.isNotBlank() }

            Row(modifier = Modifier.padding(start = 10.dp, top = 8.dp)) {
                Text(
                    text = stringResource(R.string.author_prefix),
                    color = colors.textColor,
                    fontSize = 14.sp,
                    // ClickableSpan con highlightColor TRANSPARENT: sin feedback visual
                    modifier = Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        enabled = altNames.isNotEmpty()
                    ) {
                        // "Autor:" enseña/vuelve a ocultar los nombres alternativos
                        altNamesVisible = !altNamesVisible
                    }
                )
                Text(
                    text = " $authorName",
                    // el span del fragment usaba colorFromAttribute(colorAccent), sin negrita
                    color = if (authorUrl != null) colors.colorAccent else colors.textColor,
                    fontSize = 14.sp,
                    modifier = Modifier.clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        enabled = authorUrl != null
                    ) {
                        // el nombre abre las obras del autor en el propio proveedor
                        resultadoOpenAuthorWorks(activity, viewModel, searchViewModel, res)
                    }
                )
            }

            if (altNamesVisible && altNames.isNotEmpty()) {
                Column(modifier = Modifier.padding(start = 10.dp, top = 4.dp)) {
                    Text(
                        text = stringResource(R.string.alternative_names_prefix),
                        color = colors.textColor,
                        fontSize = 13.sp
                    )
                    altNames.forEach { name ->
                        Text(
                            text = name,
                            color = colors.textColor,
                            fontSize = 13.sp,
                            // ClickableSpan sin highlightColor: sin feedback visual
                            modifier = Modifier.clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null
                            ) {
                                // copia el nombre al portapapeles (el toast lo pone el helper)
                                UIHelper.clipboardHelper(txt(name), name)
                            }
                        )
                    }
                }
            }
        }

        // ==== Etiquetas (result_tag) ====
        // Los "chips" del original son MaterialButtons outlined dentro de FrameLayouts con
        // 2dp de padding horizontal (4dp de hueco entre píldoras y 12dp desde el borde de
        // la tarjeta contando el scroll padding).
        val tagMap = repo?.tags
            ?.mapIndexed { i, (value, _) -> value to i }
            ?.associate { it } ?: emptyMap()
        val tags = res.tags.orEmpty()
        if (tags.isNotEmpty() || res.status != null) {
            FlowRow(
                modifier = Modifier
                    .padding(horizontal = 10.dp)
                    .fillMaxWidth(),
                // ChipGroup chipSpacingHorizontal 5dp (ChipParent) y chipSpacingVertical
                // -7dp del XML (compensaba el inset vertical del chip M3): filas casi pegadas
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalArrangement = Arrangement.spacedBy(1.dp)
            ) {
                tags.forEach { tag ->
                    val index = tagMap[tag]
                    ResultadoTagChip(
                        text = tag,
                        // solo las etiquetas que el proveedor sabe listar son clicables;
                        // llevan a la página de explorar del proveedor con ese tag
                        onClick = index?.let { idx ->
                            {
                                AppNav.navigate(
                                    AppNav.routeExplorar(
                                        url = repo?.name ?: viewModel.apiName,
                                        mainCategory = 0,
                                        orderBy = 0,
                                        tag = idx
                                    )
                                )
                            }
                        }
                    )
                }
            }
        }

        // ==== Bloque de descarga (download_warning + barras + botones) ====
        if ((repo?.rateLimitTime ?: 0) > 2000) {
            Text(
                text = stringResource(R.string.long_download_time),
                color = ColorPrimaryRed,
                fontSize = 17.sp,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp)
            )
        }

        // "progress/total" (result_download_progress_text); el TextView del ETA del XML
        // nunca se rellena en el fragment, así que no se muestra nada a la derecha
        Text(
            text = downloadState?.let { "${it.progress}/${it.total}" } ?: "",
            color = colors.textColor,
            fontSize = 14.sp,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp)
        )

        // Barras de descarga del original: dos ContentLoadingProgressBar horizontales
        // superpuestas de 16dp de alto (Widget.Material.ProgressBar.Horizontal):
        //  - base: pista y progreso SÓLIDOS en ?attr/textColor (total descargado)
        //  - encima: parte SIN descargar en colorPrimary
        // El fragment animaba el progreso con ObjectAnimator 500ms DecelerateInterpolator.
        val overlayFraction by animateFloatAsState(
            targetValue = if (downloadState == null || downloadState.total <= 0) 0f
            else ((downloadState.progress - downloadState.downloaded).toFloat() /
                    downloadState.total).coerceIn(0f, 1f),
            animationSpec = tween(500, easing = LinearOutSlowInEasing),
            label = "downloadOverlay"
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 10.dp)
                // Widget.Material.ProgressBar.Horizontal: la vista admite 16dp pero el
                // drawable progress_horizontal_material mide 4dp (progress_bar_height_material)
                // y se centra: se ve una línea fina de 4dp, sin esquinas redondeadas.
                .height(4.dp)
                .drawBehind {
                    // barra base: track sólido textColor (progressBackgroundTint + progressTint)
                    drawRect(colors.textColor)
                    // barra superior: fracción sin descargar en colorPrimary
                    drawRect(
                        colors.colorPrimary,
                        topLeft = Offset.Zero,
                        size = Size(size.width * overlayFraction, size.height)
                    )
                }
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp)
        ) {
            // "Leer EPUB": solo clicable con algo descargado (alpha 0.5 si no)
            val epubGeneration = (downloadState?.progress ?: 0) > 0
            ResultadoPrimaryButton(
                text = stringResource(R.string.read_epub),
                iconRes = R.drawable.ic_baseline_menu_book_24,
                enabled = epubGeneration,
                onClick = { viewModel.readEpub() },
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(10.dp))

            // botón de descarga con menú contextual (mismas condiciones que el fragment)
            var menuExpanded by remember { mutableStateOf(false) }
            Box(modifier = Modifier.weight(1f)) {
                val progressState = downloadState
                val canDownload =
                    progressState != null && progressState.progress < progressState.total
                val labelRes: Int = when (progressState?.state) {
                    DownloadState.IsDone -> R.string.manage
                    DownloadState.IsDownloading -> R.string.pause
                    DownloadState.IsPaused -> R.string.resume
                    DownloadState.IsFailed -> R.string.re_downloaded
                    DownloadState.IsStopped -> R.string.downloaded
                    DownloadState.Nothing ->
                        if (canDownload) R.string.download else R.string.manage
                    DownloadState.IsPending -> R.string.loading
                    null -> R.string.download_text
                }
                val iconRes: Int? = when (progressState?.state) {
                    DownloadState.IsDownloading -> R.drawable.ic_baseline_pause_24
                    DownloadState.IsPaused -> R.drawable.netflix_play
                    DownloadState.IsFailed -> R.drawable.ic_baseline_autorenew_24
                    DownloadState.IsDone -> R.drawable.ic_outline_settings_24
                    DownloadState.Nothing ->
                        if (canDownload) R.drawable.netflix_download else R.drawable.ic_outline_settings_24
                    DownloadState.IsStopped -> R.drawable.netflix_download
                    DownloadState.IsPending -> R.drawable.netflix_download
                    // downloadState == null (sin datos de descarga): result_download_btt
                    // se queda sin icono (ResultFragment salta el bind con return temprano)
                    null -> null
                }

                val onDownloadClick: () -> Unit = {
                    // misma decisión del toque corto que en el fragment
                    val actions = resultadoGetActions(viewModel)
                    when {
                        actions == null -> viewModel.downloadOrPause()
                        else -> {
                            val mainActions = actions.filter {
                                it != R.string.download_with_ai &&
                                    it != R.string.download_with_deepl
                            }
                            when {
                                mainActions.size == 1 ->
                                    resultadoDoAction(activity, viewModel, mainActions[0])

                                mainActions.contains(R.string.download) ||
                                    mainActions.contains(R.string.pause) ->
                                    viewModel.downloadOrPause()

                                else -> menuExpanded = true
                            }
                        }
                    }
                }

                ResultadoSecondaryButton(
                    text = stringResource(labelRes),
                    iconRes = iconRes,
                    // result_download_btt: app:iconSize="30dp"
                    iconSize = 30.dp,
                    // null = aún sin datos de descarga: el original queda clicable y sin
                    // atenuar (solo se deshabilita con un total conocido e igual a 0)
                    enabled = progressState?.total?.let { it > 0 } ?: true,
                    onClick = onDownloadClick,
                    onLongClick = {
                        // pulsación larga abre el menú completo si hay opciones
                        if (resultadoGetActions(viewModel) != null) menuExpanded = true
                    },
                    modifier = Modifier.fillMaxWidth()
                )

                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false }
                ) {
                    val actions = resultadoGetActions(viewModel) ?: emptyList()
                    actions.forEach { actionRes ->
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = stringResource(actionRes),
                                    color = colors.textColor
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                resultadoDoAction(activity, viewModel, actionRes)
                            }
                        )
                    }
                }
            }
        }

        // "Leer online" (result_quickstream)
        if (res is StreamResponse) {
            ResultadoPrimaryButton(
                text = stringResource(R.string.quickstream_novel_text),
                onClick = { viewModel.streamRead() },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 10.dp)
            )
        }

        // margen inferior de la tarjeta
        Spacer(modifier = Modifier.height(6.dp))
    }
}
