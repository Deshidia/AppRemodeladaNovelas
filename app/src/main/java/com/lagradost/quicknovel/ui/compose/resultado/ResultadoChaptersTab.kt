package com.lagradost.quicknovel.ui.compose.resultado

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material3.ripple
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lagradost.quicknovel.ChapterData
import com.lagradost.quicknovel.DownloadProgressState
import com.lagradost.quicknovel.DownloadState
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.ui.compose.QNTheme
import com.lagradost.quicknovel.ui.compose.qnColorAttr
import com.lagradost.quicknovel.ui.result.ChapterFilterMethodType
import com.lagradost.quicknovel.ui.result.ChapterSortingMethodType
import com.lagradost.quicknovel.ui.result.ResultViewModel
import java.util.BitSet

/**
 * Pestaña "Capítulos" de la ficha: buscador, filtros rápidos (Todos / Descargado /
 * Has leído), contador, filas de capítulo con sus estados y la barra de selección
 * múltiple. Portado de result_chapterholder, simple_chapter.xml, ChapterAdapter y
 * chapter_select_bar de fragment_result.xml.
 */

/**
 * Cabecera de la pestaña de capítulos: buscador dentro de la lista (el antiguo
 * chapter_search con viewModel.chapterQuery + reorderChapters), chips de filtro y
 * contador "N" o "N/M" al filtrar.
 *
 * [chapters] es el valor observado del LiveData: al cambiar (incluido cuando cambia el
 * filtro) se actualizan los chips, igual que observe(viewModel.chapters) en el fragment.
 */
@Composable
fun ResultadoChaptersHeader(
    viewModel: ResultViewModel,
    chapters: List<ChapterData>?,
    modifier: Modifier = Modifier,
) {
    val colors = QNTheme.colors
    // tick para repintar los chips aunque el resultado filtrado sea idéntico al anterior
    var filterTick by remember { mutableIntStateOf(0) }
    var query by remember { mutableStateOf(viewModel.chapterQuery ?: "") }
    // se lee el filtro con el tick como clave: al cambiar de filtro el header recompone
    // aunque la lista filtrada no cambiara de contenido
    val filter = remember(filterTick) { viewModel.chapterFilterMethodType }

    Column(modifier = modifier.fillMaxWidth()) {

        // buscador (chapter_search): 40dp de alto, radio 25, fondo SÓLIDO iconGrayBackground
        // (@drawable/search_background: esquinas 25dp + solid ?attr/iconGrayBackground, sin
        // borde). Márgenes del XML: 15/20dp desde el borde; paddingStart -10dp deja el
        // icono pegado al borde izquierdo de la píldora
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 15.dp, end = 20.dp, top = 10.dp, bottom = 10.dp)
                .height(40.dp)
                .clip(androidx.compose.foundation.shape.RoundedCornerShape(25.dp))
                .background(colors.iconGrayBackground)
        ) {
            Icon(
                painter = painterResource(R.drawable.search_icon),
                contentDescription = null,
                // search_icon.xml lleva android:tint="?attr/white"
                tint = colors.white,
                // SearchView con paddingStart -10dp: el hueco de search_mag_icon (32dp +
                // margen 8dp) queda centrado a 22dp del borde. OJO: a diferencia del
                // buscador principal (SearchFragment escala ese icono a 0.65), el fragment
                // de la ficha NO lo reducía: el vector de 850dp se ajustaba al hueco COMPLETO
                // de 32dp, así que a 20dp quedaba un 35% más pequeño que en el original.
                modifier = Modifier
                    .offset(x = 6.dp)
                    .size(32.dp)
            )
            // el campo de texto empieza donde terminaba search_src_text: a 46dp del borde
            Spacer(modifier = Modifier.width(8.dp))
            val selectionColors = TextSelectionColors(
                handleColor = colors.colorPrimary,
                backgroundColor = colors.colorPrimary.copy(alpha = 0.4f)
            )
            androidx.compose.runtime.CompositionLocalProvider(
                LocalTextSelectionColors provides selectionColors
            ) {
                BasicTextField(
                    value = query,
                    onValueChange = { newText ->
                        query = newText
                        viewModel.chapterQuery = newText
                        viewModel.reorderChapters()
                    },
                    singleLine = true,
                    // SearchAutoComplete del SearchView: Roboto 16sp
                    // (textAppearanceSubtitle1), cursor blanco de abc_text_cursor_material
                    textStyle = TextStyle(
                        color = colors.textColor,
                        fontFamily = FontFamily.Default,
                        fontSize = 16.sp
                    ),
                    cursorBrush = SolidColor(Color.White),
                    modifier = Modifier
                        .weight(1f)
                ) { innerTextField ->
                    Box {
                        if (query.isEmpty()) {
                            Text(
                                text = stringResource(R.string.search_chapters),
                                color = colors.grayTextColor,
                                fontFamily = FontFamily.Default,
                                fontSize = 16.sp
                            )
                        }
                        innerTextField()
                    }
                }
            }
            // search_close_btn del SearchView: 40dp de slot (24dp + padding 8) terminando
            // 8dp antes del borde derecho (marginRight del edit frame): centro a 28dp
            Box(
                modifier = Modifier
                    .padding(end = 8.dp)
                    .size(40.dp),
                contentAlignment = Alignment.Center
            ) {
                if (query.isNotEmpty()) {
                    Icon(
                        painter = painterResource(R.drawable.ic_sharp_clear_24),
                        contentDescription = null,
                        tint = Color(
                            LocalContext.current.qnColorAttr(
                                androidx.appcompat.R.attr.colorControlNormal,
                                0xFFCAC4D0.toInt()
                            )
                        ),
                        modifier = Modifier
                            .clickable { query = ""; viewModel.chapterQuery = ""; viewModel.reorderChapters() }
                            .size(24.dp)
                    )
                }
            }
        }

        // chips de filtro: solo un filtro activo a la vez, cada chip alterna con su inverso;
        // paddingStart 5dp del LinearLayout + 10dp de scroll padding → 15dp desde el borde
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(start = 15.dp, end = 20.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ResultadoFilterChip(
                text = stringResource(R.string.all),
                checked = filter == ChapterFilterMethodType.All,
                onClick = {
                    viewModel.setChapterFilterMethod(ChapterFilterMethodType.All)
                    filterTick++
                }
            )
            Spacer(modifier = Modifier.width(8.dp))
            ResultadoFilterChip(
                text = if (filter == ChapterFilterMethodType.UnDownloaded) {
                    stringResource(R.string.not_downloaded)
                } else {
                    stringResource(R.string.downloaded)
                },
                checked = filter == ChapterFilterMethodType.Downloaded ||
                    filter == ChapterFilterMethodType.UnDownloaded,
                onClick = {
                    viewModel.setChapterFilterMethod(
                        if (viewModel.chapterFilterMethodType == ChapterFilterMethodType.Downloaded) {
                            ChapterFilterMethodType.UnDownloaded
                        } else {
                            ChapterFilterMethodType.Downloaded
                        }
                    )
                    filterTick++
                }
            )
            Spacer(modifier = Modifier.width(8.dp))
            ResultadoFilterChip(
                text = if (filter == ChapterFilterMethodType.UnRead) {
                    stringResource(R.string.not_read)
                } else {
                    stringResource(R.string.has_read)
                },
                checked = filter == ChapterFilterMethodType.Read ||
                    filter == ChapterFilterMethodType.UnRead,
                onClick = {
                    viewModel.setChapterFilterMethod(
                        if (viewModel.chapterFilterMethodType == ChapterFilterMethodType.Read) {
                            ChapterFilterMethodType.UnRead
                        } else {
                            ChapterFilterMethodType.Read
                        }
                    )
                    filterTick++
                }
            )
        }

        // contador de la app oficial: "N", o "N/M" al filtrar (19.2sp negrita, como pidió
        // el usuario); paddingStart 5dp + 10dp de scroll padding → 15dp desde el borde
        val filtered = chapters?.size ?: 0
        val total = viewModel.totalChapterCount()
        Text(
            text = stringResource(
                R.string.read_action_chapters_formatted,
                if (filtered == total) total.toString() else "$filtered/$total"
            ),
            color = colors.textColor,
            fontSize = 19.2.sp,
            fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
            modifier = Modifier.padding(start = 15.dp, end = 20.dp, top = 10.dp)
        )
    }
}

/**
 * Fila de capítulo (simple_chapter.xml + ChapterAdapter): check de leído, nombre y fecha,
 * separador de descarga parcial, icono de descarga por capítulo, resaltado al estar
 * seleccionado y pulsación larga para entrar en el modo selección.
 *
 * [refreshTick] agrupa los contadores que el fragment usaba para repintar la lista
 * (chapterReadMarksChanged, chapterNamesChanged y el onResume tras leer).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ResultadoChapterRow(
    viewModel: ResultViewModel,
    chapter: ChapterData,
    selection: BitSet,
    downloadState: DownloadProgressState?,
    refreshTick: Int,
) {
    val colors = QNTheme.colors

    // se leen en cada recomposición: igual que onBindContent del ChapterAdapter
    val index = viewModel.chapterIndexOf(chapter)
    val isRead = viewModel.hasReadChapter(chapter)
    val isSelected = index != null && selection.get(index)
    val sorting = ChapterSortingMethodType.from(ResultViewModel.sortChapterBy)
    val reverseSort = sorting == ChapterSortingMethodType.RevAscending

    // separador "Descarga parcial desde N +" sobre la fila en orden normal, debajo en
    // inverso. Como en el ChapterAdapter original: SOLO en los órdenes por posición
    // (Default/Ascending arriba, RevAscending abajo); con el orden alfabético el índice
    // de la descarga parcial no coincide con la posición visible y la línea salía
    // encima de un capítulo cualquiera.
    val offset = viewModel.downloadOffsetIndex()
    val isSpecialChapter = index != null && index > 0 && offset == index
    val strokeText = stringResource(R.string.download_from_chapter) + " ${(index ?: 0) + 1} +"
    val showStrokeTop = isSpecialChapter &&
            (sorting == ChapterSortingMethodType.Default || sorting == ChapterSortingMethodType.Ascending)
    val showStrokeBottom = isSpecialChapter && reverseSort

    // estado del icono de descarga: en curso = spinner, en cola = not_started,
    // descargado = check, sin descargar = flecha
    val downloading = downloadState?.let {
        it.state == DownloadState.IsDownloading && it.currentChapter == index
    } == true
    val pending = index != null && downloadState?.pendingChapters?.get(index) == true
    val downloaded = viewModel.isChapterDownloaded(chapter)
    // fichas con EPUB propio del sitio (raws de FuckNovelpia): sin icono de descarga
    val hasSiteEpub = viewModel.hasSiteEpub()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            // las filas van dentro de result_scroll_padding: 10dp por lado; el margin
            // inferior de 5dp queda fuera del área clicable, como el CardView original
            .padding(start = 10.dp, end = 10.dp, bottom = 5.dp)
            .background(
                if (isSelected) {
                    colors.textColor.copy(alpha = 0.2f)
                } else {
                    colors.primaryBlackBackground
                }
            )
            // foreground=?android:attr/selectableItemBackgroundBorderless de la CardView:
            // Ripple recortado a la fila: sin bordes, en una fila tan ancha dibujaba un
            // círculo gigante sobre las filas vecinas. Va DESPUÉS del background.
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(color = colors.textColor),
                onClick = {
                    if (viewModel.isSelectingChapters()) {
                        viewModel.toggleChapterSelection(chapter)
                    } else {
                        // mismo flujo que el fragment: abre el lector y marca isResume
                        viewModel.streamRead(chapter)
                        viewModel.isResume = true
                    }
                },
                onLongClick = { viewModel.toggleChapterSelection(chapter) }
            )
    ) {
        if (showStrokeTop) {
            ResultadoChapterStroke(text = strokeText)
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // check de capítulo leído
            if (isRead) {
                Icon(
                    painter = painterResource(R.drawable.check_24px),
                    contentDescription = stringResource(R.string.has_read),
                    tint = colors.textColor,
                    modifier = Modifier
                        .padding(start = 5.dp)
                        .size(24.dp)
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    // paddingStart/End 5dp del LinearLayout interno de simple_chapter.xml
                    .padding(horizontal = 5.dp),
                // el LinearLayout del XML no centra los textos (los TextView son
                // match_parent): quedan alineados a la izquierda
            ) {
                Text(
                    text = chapter.name,
                    color = colors.textColor,
                    // TextView sin textSize -> 14sp por defecto (el 16sp es solo tools:).
                    // singleLine + ellipsize=marquee SIN foco: el texto se recorta sin
                    // puntos suspensivos
                    fontSize = 14.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Clip,
                    modifier = Modifier.fillMaxWidth()
                )
                if (!chapter.dateOfRelease.isNullOrBlank()) {
                    Text(
                        text = chapter.dateOfRelease ?: "",
                        // TextView sin textColor ni singleLine: color del tema (?attr/textColor)
                        // y el texto puede envolver a varias líneas
                        color = colors.textColor,
                        fontSize = 14.sp,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            Box(
                modifier = Modifier
                    .size(44.dp)
                    // El ImageView del XML (44x50dp) mantenía el click SIEMPRE activo con
                    // su ripple borderless (ChapterAdapter: listener fijo, acción
                    // filtrada), no solo cuando descarga
                    .combinedClickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = ripple(color = colors.textColor, bounded = false),
                        // descarga solo este capítulo (sin acción si ya está descargado,
                        // en curso o en cola)
                        onClick = {
                            if (!downloading && !pending && !downloaded) {
                                viewModel.downloadChapter(chapter)
                            }
                        },
                    ),
                contentAlignment = Alignment.Center
            ) {
                when {
                    downloading -> CircularProgressIndicator(
                        color = colors.textColor,
                        modifier = Modifier.size(24.dp)
                    )

                    !hasSiteEpub -> {
                        val iconRes = when {
                            pending -> R.drawable.not_started
                            downloaded -> R.drawable.check_circle
                            else -> R.drawable.arrow_circle_down_24px
                        }
                        Icon(
                            painter = painterResource(iconRes),
                            contentDescription = stringResource(R.string.download),
                            tint = colors.textColor,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(44.dp)
                                .padding(10.dp)
                        )
                    }

                    else -> Unit
                }
            }
        }

        if (showStrokeBottom) {
            ResultadoChapterStroke(text = strokeText)
        }
    }
}

/**
 * Barra inferior de selección múltiple (chapter_select_bar): "Selected N" y botones con
 * peso uniforme — cerrar; con una sola selección, seleccionar hasta arriba y hasta abajo
 * (con el icono invertido si el orden es inverso); marcar no leído si hay leídos
 * seleccionados; marcar leído si quedan leídos por marcar; y descargar si falta alguno.
 */
@Composable
fun ResultadoChapterSelectionBar(
    viewModel: ResultViewModel,
    selection: BitSet,
    modifier: Modifier = Modifier,
) {
    val colors = QNTheme.colors
    if (selection.isEmpty) return

    val selectedSize = selection.cardinality()
    val isSingle = selectedSize == 1
    val index = if (isSingle) selection.nextSetBit(0) else -1
    val size = viewModel.totalChapterCount()
    val reverseSort =
        ChapterSortingMethodType.from(ResultViewModel.sortChapterBy) == ChapterSortingMethodType.RevAscending
    val readCount = viewModel.selectedReadCount()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            // elevation 8dp de chapter_select_bar
            .shadow(8.dp)
            .background(colors.primaryGrayBackground)
            .padding(start = 10.dp, end = 10.dp, top = 10.dp)
    ) {
        Text(
            text = stringResource(R.string.selected_format, selectedSize),
            color = colors.textColor,
            fontSize = 22.sp,
            // paddingHorizontal 6dp y paddingBottom 4dp del XML
            modifier = Modifier.padding(start = 6.dp, end = 6.dp, bottom = 4.dp)
        )

        Row(verticalAlignment = Alignment.CenterVertically) {
            // cerrar
            ResultadoSelectBarIcon(
                iconRes = R.drawable.close_24px,
                contentDescription = stringResource(R.string.close),
                modifier = Modifier.weight(1f)
            ) {
                viewModel.clearChapterSelection()
            }

            // seleccionar hasta arriba (con una selección)
            if (isSingle && index > 0) {
                ResultadoSelectBarIcon(
                    iconRes = if (reverseSort) R.drawable.move_selection_down else R.drawable.move_selection_up,
                    contentDescription = stringResource(R.string.select_chapter),
                    modifier = Modifier.weight(1f)
                ) {
                    // app oficial: seleccionar del primero hasta el capítulo marcado
                    viewModel.selectChapters(BitSet().apply { set(0, index + 1) })
                }
            }

            // seleccionar hasta abajo (con una selección)
            if (isSingle && index + 1 < size) {
                ResultadoSelectBarIcon(
                    iconRes = if (reverseSort) R.drawable.move_selection_up else R.drawable.move_selection_down,
                    contentDescription = stringResource(R.string.select_chapter),
                    modifier = Modifier.weight(1f)
                ) {
                    // app oficial: seleccionar del capítulo marcado hasta el final
                    viewModel.selectChapters(BitSet().apply { set(index, size) })
                }
            }

            // marcar no leído (solo si hay leídos en la selección)
            if (readCount > 0) {
                ResultadoSelectBarIcon(
                    iconRes = R.drawable.remove_done,
                    contentDescription = stringResource(R.string.not_read),
                    modifier = Modifier.weight(1f)
                ) {
                    viewModel.markSelection(setToRead = false)
                }
            }

            // marcar leído (solo si quedan leídos por marcar)
            if (readCount != selectedSize) {
                ResultadoSelectBarIcon(
                    iconRes = R.drawable.done_all,
                    contentDescription = stringResource(R.string.has_read),
                    modifier = Modifier.weight(1f)
                ) {
                    viewModel.markSelection(setToRead = true)
                }
            }

            // descargar la selección (solo si falta alguno; fichas con EPUB propio sin esto)
            if (viewModel.selectionHasNotDownloaded() && !viewModel.hasSiteEpub()) {
                ResultadoSelectBarIcon(
                    iconRes = R.drawable.arrow_circle_down_24px,
                    contentDescription = stringResource(R.string.download),
                    modifier = Modifier.weight(1f)
                ) {
                    viewModel.downloadSelection()
                }
            }
        }
    }
}

/** Botón-icono de la barra de selección (ImageButton de 48dp con peso uniforme). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ResultadoSelectBarIcon(
    iconRes: Int,
    contentDescription: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val colors = QNTheme.colors
    Box(
        modifier = modifier
            .height(48.dp)
            .clip(RectangleShape)
            .background(Color.Transparent)
            // ImageButton con background=selectableItemBackgroundBorderless: ripple
            // circular sin recorte al rectangulo del boton
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = ripple(color = colors.textColor, bounded = false),
                onClick = onClick
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = contentDescription,
            tint = colors.textColor,
            // ImageButton del XML: Widget.ImageButton define scaleType=center (framework
            // res/values/styles.xml, línea ~592), así que el vector de 24dp se dibuja a su
            // tamaño INTRÍNSECO 24dp centrado en el botón de 48dp. Compose lo estaba
            // estirando a 48dp (el doble) y por eso la barra "no era como el original".
            modifier = Modifier.size(24.dp)
        )
    }
}
