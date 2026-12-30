package com.lagradost.quicknovel.ui.compose.biblioteca

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.ripple
import androidx.compose.material3.Icon
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.appcompat.app.AlertDialog as LegacyAlertDialog
import com.lagradost.quicknovel.BookDownloader2Helper.IMPORT_SOURCE
import com.lagradost.quicknovel.BookDownloader2Helper.IMPORT_SOURCE_PDF
import com.lagradost.quicknovel.CommonActivity.activity
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.ui.LibraryCategoriesDialog
import com.lagradost.quicknovel.ui.LibraryLockManager
import com.lagradost.quicknovel.ui.UiImage
import com.lagradost.quicknovel.ui.compose.AppNav
import com.lagradost.quicknovel.ui.compose.QNTheme
import com.lagradost.quicknovel.ui.download.DownloadFragment
import com.lagradost.quicknovel.ui.download.DownloadViewModel
import com.lagradost.quicknovel.ui.result.NovelMigration
import com.lagradost.quicknovel.util.ResultCached
import com.lagradost.quicknovel.util.SettingsHelper.getRating
import com.lagradost.quicknovel.util.UIHelper.hideKeyboard
import com.lagradost.quicknovel.util.UIHelper.html

// ============================================================================
// Carrusel inferior del modo selección de la biblioteca (reemplazo Compose de
// library_selection_bar.xml + DownloadFragment.setupLibrarySelection).
//
// Con UNA novela seleccionada se muestra su mini ficha (portada, título, valoración,
// capítulos y sinopsis); al haber más, la ficha desaparece y queda el contador
// "Selected N" con las mismas acciones.
// ============================================================================

/** Equivalente a android.view.AccelerateDecelerateInterpolator (el interpolador por
 *  defecto de ViewPropertyAnimator que usaba el fragment). */
private val AccelerateDecelerateEasing = CubicBezierEasing(0.42f, 0f, 0.58f, 1f)

@Composable
internal fun LibrarySelectionBar(
    viewModel: DownloadViewModel,
    selection: Set<DownloadViewModel.LibrarySelectionKey>,
) {
    val colors = QNTheme.colors

    val density = LocalDensity.current

        AnimatedVisibility(
        visible = selection.isNotEmpty(),
        // Entra deslizándose 16dp desde abajo, igual que el reproductor TTS del fragment
        // (translationY 16dp -> 0); al salir desaparece al instante (isVisible=false).
        enter = fadeIn(tween(220, easing = AccelerateDecelerateEasing)) +
            slideInVertically(tween(220, easing = AccelerateDecelerateEasing)) {
                with(density) { 16.dp.roundToPx() }
            },
        exit = ExitTransition.None,
        modifier = Modifier.fillMaxWidth(),
    ) {
        val context = LocalContext.current
        val view = LocalView.current
        var showDeleteConfirm by remember { mutableStateOf(false) }

        val single = if (selection.size == 1) viewModel.singleSelectedItem() else null

        Column(
            Modifier
                .fillMaxWidth()
                // android:elevation="8dp" del layout original
                .shadow(elevation = 8.dp)
                .background(colors.primaryGrayBackground)
                .padding(horizontal = 8.dp),
        ) {
            if (single != null) {
                SelectionPreview(single, viewModel)
            } else {
                Text(
                    text = stringResource(R.string.selected_format, selection.size),
                    color = colors.textColor,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    fontFamily = AppFontFamily,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 6.dp, end = 6.dp, top = 8.dp, bottom = 2.dp),
                )
            }

            // Fila de acciones (carrusel desplazable si no caben, igual que el original).
            // DownloadFragment.updateSelectionActionWidths: si todos los botones caben en
            // pantalla se reparten por todo el ancho; si no, tamaño fijo de 48dp y la fila
            // se desplaza horizontalmente.
            val actions = listOf(
                SelectionActionSpec(R.drawable.close_24px, stringResource(R.string.close), true) {
                    viewModel.clearSelection()
                },
                SelectionActionSpec(R.drawable.select_all_24px, stringResource(R.string.library_select_all), true) {
                    viewModel.selectAllCurrentPage()
                },
                // "Establecer categorías" sólo con novelas de las listas (no con descargas).
                SelectionActionSpec(
                    R.drawable.folder_24px,
                    stringResource(R.string.library_set_categories),
                    viewModel.selectionIsAllLibraryNovels() && selection.isNotEmpty(),
                ) {
                    showSelectionCategoriesDialog(viewModel, context)
                },
                SelectionActionSpec(R.drawable.done_all, stringResource(R.string.library_select_mark_read), true) {
                    viewModel.markSelectionAsRead(true)
                },
                SelectionActionSpec(R.drawable.remove_done, stringResource(R.string.library_select_mark_unread), true) {
                    viewModel.markSelectionAsRead(false)
                },
                // "Descargar" sólo si hay alguna novela descargable (los epub/pdf no).
                SelectionActionSpec(
                    R.drawable.ic_baseline_get_app_24,
                    stringResource(R.string.library_select_download),
                    viewModel.selectionHasDownloadable(),
                ) {
                    viewModel.downloadSelection()
                },
                SelectionActionSpec(R.drawable.delete_24px, stringResource(R.string.delete), true) {
                    showDeleteConfirm = true
                },
            )
            val visibleActions = actions.filter { it.visible }
            if (visibleActions.isNotEmpty()) {
                BoxWithConstraints(Modifier.fillMaxWidth()) {
                    if (48.dp * visibleActions.size <= maxWidth) {
                        Row(
                            Modifier.fillMaxWidth().padding(bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            visibleActions.forEach { action ->
                                SelectionActionButton(
                                    action,
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp),
                                )
                            }
                        }
                    } else {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            visibleActions.forEach { action ->
                                SelectionActionButton(action, modifier = Modifier.size(48.dp))
                            }
                        }
                    }
                }
            }
        }

        // Confirmación antes de eliminar todas las novelas seleccionadas: el mismo diálogo
        // del fragment (confirmDeleteSelection), con el look del alertDialogTheme legacy
        // (mismo estilo que el diálogo "Abrir enlace" del historial).
        // OJO: se pinta con el AlertDialog de Compose. Antes se llamaba a
        // AlertDialog.Builder(...).show() directamente dentro de la composición, así que
        // cada recomposición de la barra (cambio de selección, tamaño, etc.) apilaba un
        // diálogo nuevo encima del anterior.
        if (showDeleteConfirm) {
            val count = viewModel.selectionCount()
            AlertDialog(
                onDismissRequest = { showDeleteConfirm = false },
                containerColor = colors.primaryBlackBackground,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth(0.95f),
                title = {
                    Text(
                        text = stringResource(R.string.delete),
                        color = colors.textColor,
                        // AlertDialog legacy: título de la plataforma, 20sp regular
                        fontFamily = FontFamily.SansSerif,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Normal
                    )
                },
                text = {
                    Text(
                        text = stringResource(R.string.library_selection_delete_confirm, count),
                        color = colors.textColor,
                        fontFamily = AppFontFamily,
                        fontSize = 14.sp
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        showDeleteConfirm = false
                        viewModel.deleteSelection()
                    }) {
                        Text(
                            text = stringResource(R.string.delete),
                            color = colors.colorPrimary,
                            fontFamily = FontFamily.SansSerif,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showDeleteConfirm = false }) {
                        Text(
                            text = stringResource(R.string.cancel),
                            color = colors.colorPrimary,
                            fontFamily = FontFamily.SansSerif,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                },
            )
        }
    }
}

/** Acción del carrusel de selección (ImageButton de library_selection_bar.xml). */
private data class SelectionActionSpec(
    val iconRes: Int,
    val contentDescription: String,
    val visible: Boolean,
    val onClick: () -> Unit,
)

/** Botón de acción del carrusel (48dp, igual que los ImageButton del layout). */
@Composable
private fun SelectionActionButton(
    action: SelectionActionSpec,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                // ?android:attr/selectableItemBackgroundBorderless: ripple circular SIN
                // bordes (desborda los 48dp) con colorControlHighlight (= ?attr/textColor)
                indication = ripple(color = QNTheme.colors.textColor, bounded = false),
                onClick = action.onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painterResource(action.iconRes),
            contentDescription = action.contentDescription,
            tint = QNTheme.colors.textColor,
        )
    }
}

/**
 * Diálogo de categorías en bloque (Mihon: "Establecer categorías"). Se reutiliza el diálogo
 * legacy LibraryCategoriesDialog, igual que hacía DownloadFragment.
 */
private fun showSelectionCategoriesDialog(viewModel: DownloadViewModel, context: Context) {
    // Quitar de su categoría una novela censurada la mostraría sin desbloquear nada:
    // primero se pide la huella y luego se vuelve a intentar.
    val lockedId = viewModel.lockedListForSelection()
    if (lockedId != null) {
        LibraryLockManager.requestUnlock(activity, lockedId, viewModel.listName(lockedId)) {
            viewModel.bumpLockState()
            showSelectionCategoriesDialog(viewModel, context)
        }
        return
    }
    LibraryCategoriesDialog.show(context, viewModel.selectionCommonCategories()) { states ->
        viewModel.setSelectionCategories(states)
    }
}

/**
 * Mini ficha de la única novela seleccionada. Igual que DownloadFragment.bindSelectionPreview:
 * si la novela está censurada por una categoría bloqueada, portada pixelada y textos ocultos.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SelectionPreview(item: Any, viewModel: DownloadViewModel) {
    val colors = QNTheme.colors
    val context = LocalContext.current
    val view = LocalView.current

    val name: String
    val poster: UiImage?
    val rating: Int?
    val chapters: Long
    val synopsis: String?
    when (item) {
        is ResultCached -> {
            name = item.name
            poster = item.image
            rating = item.rating
            chapters = item.totalChapters.toLong()
            synopsis = item.synopsis
        }

        is DownloadFragment.DownloadDataLoaded -> {
            name = item.name
            poster = item.image
            rating = item.rating
            chapters = item.downloadedTotal
            synopsis = item.synopsis
        }

        else -> return
    }

    val hidden = viewModel.isItemHidden(item)
    val hiddenName = stringResource(R.string.library_lock_hidden_name)
    val ratingText = remember(rating, hidden) {
        if (!hidden && (rating ?: 0) > 0) context.getRating(rating!!) else null
    }

    Row(
        Modifier
            .fillMaxWidth()
            .clickable { openSingleSelected(item, viewModel, view) }
            .padding(top = 10.dp, bottom = 4.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            Modifier
                .size(width = 62.dp, height = 94.dp)
                .clip(RoundedCornerShape(7.dp))
        ) {
            BibliotecaPoster(poster, hidden, Modifier.fillMaxSize())
        }

        Column(
            Modifier
                .weight(1f)
                .height(94.dp)
                .padding(start = 10.dp)
        ) {
            Text(
                text = if (hidden) hiddenName else name,
                color = colors.textColor,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                fontFamily = AppFontFamily,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                // Toque corto abre la novela; mantener pulsado el título busca esta novela
                // en los demás proveedores y permite migrar (igual que el fragment).
                modifier = Modifier.combinedClickable(
                    onClick = { openSingleSelected(item, viewModel, view) },
                    onLongClick = {
                        if (viewModel.isItemHidden(item)) {
                            unlockHiddenItem(viewModel, item)
                            return@combinedClickable
                        }
                        val migration = viewModel.singleSelectionMigration(item)
                            ?: return@combinedClickable
                        view.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                        if (NovelMigration.searchByOriginalTitle(activity, migration.first, migration.second)) {
                            viewModel.clearSelection()
                        }
                    },
                ),
            )

            Row(verticalAlignment = Alignment.CenterVertically) {
                // Textos con el estilo ResultInfoText (tamaño por defecto 14sp, altura
                // mínima de 24dp, color sobreescrito a ?attr/textColor en el layout).
                // En library_selection_bar.xml van contiguos, sin margen entre ellos.
                if (ratingText != null) {
                    Text(
                        text = ratingText,
                        color = colors.textColor,
                        fontSize = 14.sp,
                        fontFamily = AppFontFamily,
                        modifier = Modifier.defaultMinSize(minHeight = 24.dp),
                    )
                }
                if (!hidden && chapters > 0) {
                    Text(
                        text = "$chapters ${stringResource(R.string.read_action_chapters)}",
                        color = colors.textColor,
                        fontSize = 14.sp,
                        fontFamily = AppFontFamily,
                        modifier = Modifier.defaultMinSize(minHeight = 24.dp),
                    )
                }
            }

            // Tocar la descripción la muestra completa (mismo diálogo legacy con HTML).
            Text(
                text = if (hidden) {
                    hiddenName
                } else {
                    synopsis ?: stringResource(R.string.no_data)
                },
                color = colors.grayTextColor,
                fontSize = 12.sp,
                fontFamily = AppFontFamily,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .padding(top = 4.dp)
                    .clickable {
                        // DownloadFragment: selectionSynopsis = if (hidden) null else synopsis
                        // => con novela censurada el click es un NO-OP (no revela nada)
                        val text = if (hidden) null else synopsis ?: return@clickable
                        LegacyAlertDialog.Builder(context, R.style.AlertDialogCustom)
                            .setMessage(text.html())
                            .setTitle(name)
                            .show()
                    },
            )
        }
    }
}

/**
 * Abre la página de la única novela seleccionada al tocar la ficha del carrusel; los
 * epub/pdf importados no tienen página web y se dejan sin abrir. Las novelas censuradas
 * piden la huella en vez de abrirse. Igual que DownloadFragment.openSingleSelected.
 */
private fun openSingleSelected(item: Any, viewModel: DownloadViewModel, view: android.view.View) {
    when (item) {
        is ResultCached -> {
            if (viewModel.isItemHidden(item)) {
                unlockHiddenItem(viewModel, item)
                return
            }
            if (item.apiName != IMPORT_SOURCE && item.apiName != IMPORT_SOURCE_PDF) {
                hideKeyboard(view)
                AppNav.navigate(AppNav.routeResultado(item.source, item.apiName))
                viewModel.clearSelection()
            }
        }

        is DownloadFragment.DownloadDataLoaded -> {
            if (viewModel.isItemHidden(item)) {
                unlockHiddenItem(viewModel, item)
                return
            }
            if (!item.isImported) {
                hideKeyboard(view)
                AppNav.navigate(AppNav.routeResultado(item.source, item.apiName))
                viewModel.clearSelection()
            }
        }
    }
}
