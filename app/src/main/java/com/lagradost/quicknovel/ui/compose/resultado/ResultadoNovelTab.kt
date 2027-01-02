package com.lagradost.quicknovel.ui.compose.resultado

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.ripple
import androidx.compose.foundation.clickable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.ClickableText
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.LocalTextStyle
import androidx.compose.runtime.Composable
import android.content.res.Configuration
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lagradost.quicknovel.DownloadProgressState
import com.lagradost.quicknovel.DownloadState
import com.lagradost.quicknovel.LoadResponse
import com.lagradost.quicknovel.HomePageList
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.StreamResponse
import com.lagradost.quicknovel.ui.compose.AppNav
import com.lagradost.quicknovel.ui.compose.busqueda.ProviderResultsSheet
import com.lagradost.quicknovel.ui.compose.QNTheme
import com.lagradost.quicknovel.ui.result.MAX_SYNO_LENGH
import com.lagradost.quicknovel.ui.result.ResultViewModel
import com.lagradost.quicknovel.ui.search.SearchViewModel
import com.lagradost.quicknovel.ui.txt
import com.lagradost.quicknovel.util.SettingsHelper.getRating
import com.lagradost.quicknovel.util.UIHelper
import com.lagradost.quicknovel.util.UIHelper.humanReadableByteCountSI

/**
 * Pestaña "Novela" de la ficha: estadísticas, sinopsis expandible, línea de autor con
 * nombres alternativos, etiquetas y el bloque de descarga (progreso + botones), portado
 * de la sección result_novel_holder de fragment_result.xml (19b7725).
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
    // Obras del autor: mismo sheet Compose que el «mostrar más» de la búsqueda (3 columnas en
    // vertical, 6 en horizontal). Antes abría el BottomSheetDialog heredado de
    // SearchFragment.loadHomepageList, que en Compose quedaba con UNA columna.
    var authorWorks by remember { mutableStateOf<HomePageList?>(null) }
    val configuration = LocalConfiguration.current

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
                // el LinearLayout del XML era weight=1 con hijos centrados (gravity center
                // en cada TextView): sin fillMaxWidth la Column envuelve su texto y el
                // Box la pega al borde IZQUIERDO del tercio central, desalineando el
                // rating/votos frente a Vistas y Capítulos
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = res.rating?.let { context.getRating(it) }
                            ?: stringResource(R.string.no_data),
                        color = colors.textColor,
                        fontSize = 17.sp
                        // el TextView original no tenía maxLines: el texto envolvía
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
                // syno.html() del original: trim() + "\n" -> "<br>" antes de parsear el
                // HTML (sin eso los párrafos de la sinopsis se pegaban con un espacio)
                text = resultadoHtml(if (synopsisExpanded) synopsis else truncated),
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

        // ==== "Autor: X" + nombres alternativos (setupAuthorLine del fragment) ====
        // 19b7725: result_novel_author marginTop 8dp (14sp) y result_novel_alt_names
        // marginTop 4dp (13sp) dentro de result_scroll_padding (10dp).
        val authorName = res.author?.trim()?.takeIf { it.isNotBlank() }
        val altNames = res.alternativeNames.orEmpty()
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
        if (authorName != null) {
            var altNamesVisible by remember(res.name) { mutableStateOf(false) }
            val authorUrl = res.authorUrl?.takeIf { it.isNotBlank() }

            // Un solo párrafo, como el TextView de setupAuthorLine: así un nombre largo envuelve
            // al ancho completo en vez de hacerlo dentro de la columna que deja «Autor:».
            // Los ClickableSpan del original tenían el highlight transparente: sin feedback.
            val prefix = stringResource(R.string.author_prefix)
            val authorText = buildAnnotatedString {
                withStyle(SpanStyle(color = colors.textColor)) {
                    if (altNames.isNotEmpty()) pushStringAnnotation(TAG_ALT_NAMES, TAG_ALT_NAMES)
                    append(prefix)
                    if (altNames.isNotEmpty()) pop()
                }
                // el span del nombre usaba colorFromAttribute(colorAccent), sin negrita
                withStyle(SpanStyle(color = if (authorUrl != null) colors.colorAccent else colors.textColor)) {
                    if (authorUrl != null) pushStringAnnotation(TAG_AUTHOR, TAG_AUTHOR)
                    append(" $authorName")
                    if (authorUrl != null) pop()
                }
            }
            ClickableText(
                text = authorText,
                // mismas métricas que el Text de M3 con fontSize 14sp (parte del LocalTextStyle)
                style = LocalTextStyle.current.copy(fontSize = 14.sp),
                modifier = Modifier.padding(start = 10.dp, top = 8.dp)
            ) { offset ->
                val clicked = authorText.getStringAnnotations(offset, offset)
                when {
                    clicked.any { it.tag == TAG_ALT_NAMES } ->
                        // "Autor:" enseña/vuelve a ocultar los nombres alternativos
                        altNamesVisible = !altNamesVisible

                    clicked.any { it.tag == TAG_AUTHOR } ->
                        // el nombre abre las obras del autor en el propio proveedor
                        resultadoOpenAuthorWorks(activity, viewModel, res) { authorWorks = it }
                }
            }

            authorWorks?.let { list ->
                ProviderResultsSheet(
                    list = list,
                    spanCount = if (configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) 6 else 3,
                    onOpenResult = { card ->
                        authorWorks = null
                        AppNav.navigate(AppNav.routeResultado(card.url, card.apiName))
                    },
                    onShowMetadata = { card -> searchViewModel.showMetadata(card) },
                    onDismiss = { authorWorks = null }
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
        // ResultFragment creaba chips M3 POR CÓDIGO (Chip + ChipDrawable ChipFilled):
        // la VISTA chip mide 48dp de alto (ensureMinTouchTargetSize) con la píldora visible
        // de 32dp CENTRADA dentro, y el ChipGroup del XML reparte los slots con
        // chipSpacingVertical -7dp y chipSpacingHorizontal 5dp → paso de fila real
        // 48-7 = 41dp con ~9dp de aire visible entre píldoras (medido en la app original).
        // Replicar eso: cada chip vive en un slot de 48dp centrado y el FlowRow conserva
        // el spacing -7dp del XML; con chips "pelados" de 32dp el paso sería 25dp y las
        // filas SE SOLAPARÍAN (fallo reportado en la ficha).
        val tagMap = repo?.tags
            ?.mapIndexed { i, (value, _) -> value to i }
            ?.associate { it } ?: emptyMap()
        val tags = res.tags.orEmpty()
        if (tags.isNotEmpty() || res.status != null) {
            FlowRow(
                modifier = Modifier
                    .padding(horizontal = 10.dp)
                    .fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalArrangement = Arrangement.spacedBy((-7).dp)
            ) {
                tags.forEach { tag ->
                    val index = tagMap[tag]
                    Box(
                        modifier = Modifier.height(48.dp),
                        contentAlignment = Alignment.Center
                    ) {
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
        // superpuestas de 4dp (progress_bar_height_material del framework), extremos
        // redondeados (config_progressBarCornerRadius = 1000dp → píldora) y ESTE orden de
        // capas — la píldora base (progressBackgroundTint + progressTint = ?attr/textColor)
        // y ENCIMA la barra "not_downloaded" (progressBackgroundTint transparent,
        // progressTint = ?attr/colorPrimary). El tinte del framework es SRC_IN sobre el
        // shape del drawable (white_disabled_material #2fffffff en la pista): la pista
        // queda textColor al 18.4% de alfa y el relleno OPACO — así marcaba visualmente los
        // tres estados: sin descargas (solo la pista tenue), a medias (relleno blanco hasta
        // progress/total + pista tenue al final) y completa (relleno blanco entero), con la
        // parte sin descargar (progress - downloaded) en colorPrimary encima.
        // El fragment animaba ambos valores con ObjectAnimator 500ms DecelerateInterpolator.
        val totalChapters = downloadState?.total?.takeIf { it > 0 } ?: 0L
        val fillFraction by animateFloatAsState(
            targetValue = if (downloadState == null || totalChapters == 0L) 0f
            else (downloadState.progress.toFloat() / totalChapters).coerceIn(0f, 1f),
            animationSpec = tween(500, easing = LinearOutSlowInEasing),
            label = "downloadFill"
        )
        val overlayFraction by animateFloatAsState(
            targetValue = if (downloadState == null || totalChapters == 0L) 0f
            else ((downloadState.progress - downloadState.downloaded).toFloat() /
                    totalChapters).coerceIn(0f, 1f),
            animationSpec = tween(500, easing = LinearOutSlowInEasing),
            label = "downloadOverlay"
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 10.dp)
                // el bloque de barras vive dentro de result_scroll_padding (10dp): los
                // ContentLoadingProgressBar originales NO llegaban de borde a borde
                .padding(horizontal = 10.dp)
                .height(4.dp)
                // extremos en píldora del drawable del framework (radio 1000dp → 2dp real)
                .clip(RoundedCornerShape(2.dp))
                .drawBehind {
                    // pista: textColor al alfa de white_disabled_material (#2fffffff), que
                    // es lo que queda tras el tinte SRC_IN del progressBackgroundTint
                    drawRect(colors.textColor.copy(alpha = 0x2F / 255f))
                    // barra base: relleno OPACO textColor hasta progress/total
                    // (progressTint = ?attr/textColor sobre el shape opaco)
                    drawRect(
                        colors.textColor,
                        topLeft = Offset.Zero,
                        size = Size(size.width * fillFraction, size.height)
                    )
                    // barra superior: fracción SIN descargar en colorPrimary
                    // (progressTint = ?attr/colorPrimary, pista transparent)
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
        // XML: solo layout_marginTop="10dp" — es la ÚLTIMA pieza de result_scroll_padding
        // (paddingBottom=0dp), así que el botón queda PEGADO al borde inferior de la
        // tarjeta, sin aire extra debajo.
        if (res is StreamResponse) {
            ResultadoPrimaryButton(
                text = stringResource(R.string.quickstream_novel_text),
                onClick = { viewModel.streamRead() },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 10.dp, top = 10.dp)
            )
        }
    }
}

/** Tags de las dos zonas pulsables de la línea «Autor: X» (ClickableSpan del fragment). */
private const val TAG_ALT_NAMES = "alt_names"
private const val TAG_AUTHOR = "author"
