package com.lagradost.quicknovel.ui.compose.resultado

import android.app.Activity
import android.content.DialogInterface
import android.os.Bundle
import android.view.LayoutInflater
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doOnTextChanged
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.CommonActivity
import com.lagradost.quicknovel.DownloadState
import com.lagradost.quicknovel.HomePageList
import com.lagradost.quicknovel.LoadResponse
import com.lagradost.quicknovel.MainActivity
import com.lagradost.quicknovel.MainActivity.Companion.navigate
import com.lagradost.quicknovel.StreamResponse
import com.lagradost.quicknovel.databinding.ChapterDialogBinding
import com.lagradost.quicknovel.R.id
import com.lagradost.quicknovel.mvvm.Resource
import com.lagradost.quicknovel.mvvm.logError
import com.lagradost.quicknovel.untranslatedName
import com.lagradost.quicknovel.ui.download.DownloadFragment
import com.lagradost.quicknovel.ui.result.MigrationSource
import com.lagradost.quicknovel.ui.result.NovelMigration
import com.lagradost.quicknovel.ui.result.NovelPickerEntry
import com.lagradost.quicknovel.ui.result.ResultViewModel
import com.lagradost.quicknovel.ui.result.showNovelPickerDialog
import com.lagradost.quicknovel.ui.search.SearchViewModel
import com.lagradost.quicknovel.util.Coroutines.ioSafe
import com.lagradost.quicknovel.util.DownloadTranslation
import com.lagradost.quicknovel.util.DownloadTranslator
import com.lagradost.quicknovel.util.TextReplacements

/**
 * Lógica de menús, diálogos y acciones auxiliares de la ficha de novela, portada del
 * ResultFragment tal cual (mismas llamadas al ResultViewModel y a los helpers legacy).
 * Aquí no se reescribe nada de negocio: solo se adapta el disparo de la UI a Compose.
 */

/**
 * Opciones del menú del botón de descarga (ResultFragment.getActions): devuelve ids de
 * string como ids de menú, o null si aún no hay estado de descarga.
 */
fun resultadoGetActions(viewModel: ResultViewModel): List<Int>? {
    val items = mutableListOf<Int>()
    val progressState =
        viewModel.downloadState.value ?: return null

    // Se traduce capítulo a capítulo, así que solo sirve para novelas por capítulos
    // sin EPUB propio del sitio (las fichas raw de FuckNovelpia ya descargan el EPUB oficial)
    val loadedResponse = (viewModel.loadResponse.value as? Resource.Success)?.value
    val canTranslate =
        loadedResponse is StreamResponse && loadedResponse.epubDownloadLink == null
    fun addTranslatedDownloads() {
        if (canTranslate) {
            items.add(R.string.download_with_ai)
            items.add(R.string.download_with_deepl)
        }
    }
    val canDownload =
        progressState.progress < progressState.total
    val canPartialDownload =
        progressState.downloaded < progressState.total && progressState.total > 1

    when (progressState.state) {
        DownloadState.IsPaused -> {
            items.add(R.string.resume)
            items.add(R.string.stop)
        }

        DownloadState.IsDownloading -> {
            items.add(R.string.pause)
            items.add(R.string.stop)
        }

        DownloadState.IsDone -> {
            if (canPartialDownload) {
                items.add(R.string.download_from_chapter)
            }
            addTranslatedDownloads()
        }

        DownloadState.IsPending -> {
        }

        DownloadState.IsFailed, DownloadState.IsStopped -> {
            if (canDownload) {
                items.add(R.string.re_downloaded)
            }

            if (canPartialDownload) {
                items.add(R.string.download_from_chapter)
            }
            addTranslatedDownloads()
        }

        DownloadState.Nothing -> {
            if (canDownload) {
                items.add(R.string.download)
            }

            if (canPartialDownload) {
                items.add(R.string.download_from_chapter)
            }
            addTranslatedDownloads()
        }
    }

    if (progressState.progress > 0) {
        items.add(R.string.delete)
    }
    return items
}

/**
 * Dispara la acción elegida del menú (ResultFragment.doAction). Los ids son recursos de
 * string, igual que en el original.
 */
fun resultadoDoAction(activity: Activity?, viewModel: ResultViewModel, action: Int) {
    when (action) {
        R.string.resume -> viewModel.download()

        R.string.download -> viewModel.downloadFrom(null)

        R.string.re_downloaded -> viewModel.download()

        R.string.download_with_ai -> resultadoDownloadWithTranslation(
            viewModel, DownloadTranslation.AI
        )

        R.string.download_with_deepl -> resultadoDownloadWithTranslation(
            viewModel, DownloadTranslation.DEEPL
        )

        R.string.download_from_chapter -> {
            resultadoShowDownloadFromChapterDialog(activity, viewModel)
        }

        R.string.delete -> viewModel.deleteAlert()

        R.string.pause -> viewModel.pause()

        R.string.stop -> viewModel.stop()
    }
}

/**
 * Descarga la novela y traduce cada capítulo con los ajustes de traducción del lector.
 * Si falta algo por configurar se avisa aquí, antes de empezar a descargar.
 */
fun resultadoDownloadWithTranslation(viewModel: ResultViewModel, translation: DownloadTranslation) {
    val novel =
        (viewModel.loadResponse.value as? Resource.Success)?.value as? StreamResponse
            ?: return

    val problem = DownloadTranslator.validate(translation, novel.name)
    if (problem != null) {
        CommonActivity.showToast(problem)
        return
    }

    viewModel.downloadFrom(null, translation)
}

/**
 * Diálogo "Descarga parcial" (ResultFragment.doAction con R.string.download_from_chapter):
 * el mismo AlertDialog con chapter_dialog.xml y la misma validación del número de capítulo.
 */
fun resultadoShowDownloadFromChapterDialog(activity: Activity?, viewModel: ResultViewModel) {
    val chapters =
        ((viewModel.loadResponse.value as? Resource.Success)?.value as? StreamResponse)?.data
            ?: return
    val act = activity ?: return

    val builder: AlertDialog.Builder =
        AlertDialog.Builder(act, R.style.AlertDialogCustom)

    // el fragment usaba su layoutInflater; desde una Activity hay que obtenerlo del LayoutInflater
    val binding = ChapterDialogBinding.inflate(LayoutInflater.from(act), null, false)
    val dialogClickListener =
        DialogInterface.OnClickListener { _, which ->
            when (which) {
                DialogInterface.BUTTON_POSITIVE -> {
                    viewModel.downloadFrom(
                        binding.chapterEdit.text?.toString()?.toIntOrNull()
                    )
                }

                DialogInterface.BUTTON_NEGATIVE -> {
                }
            }
        }

    builder.setView(binding.root)
        .setTitle(R.string.download_from_chapter)
        .setPositiveButton(R.string.download, dialogClickListener)
        .setNegativeButton(R.string.cancel, dialogClickListener)
        .show()

    binding.chapterEdit.doOnTextChanged { text, _, _, _ ->
        val parsedInt = text?.toString()?.toIntOrNull()
        binding.chapterEdit.error =
            if (parsedInt == null || parsedInt < 0 || parsedInt >= chapters.size) {
                act.getString(R.string.error_outside_chapter)
            } else {
                null
            }
    }
}

/**
 * Obras del autor de esta novela dentro del propio proveedor (ResultFragment.openAuthorWorks):
 * carga la página de autor que el proveedor enlazó y entrega las novelas a [onLoaded], que
 * las muestra en el mismo sheet Compose que el «mostrar más» de la búsqueda.
 */
fun resultadoOpenAuthorWorks(
    activity: Activity?,
    viewModel: ResultViewModel,
    res: LoadResponse,
    onLoaded: (HomePageList) -> Unit,
) {
    val authorUrl = res.authorUrl?.takeIf { it.isNotBlank() } ?: return
    val repo = viewModel.repo ?: return
    val authorName = res.author?.trim().orEmpty()
    val act = activity ?: return

    val loading = AlertDialog.Builder(act, R.style.AlertDialogCustom)
        .setView(R.layout.single_loading)
        .create()
    loading.findViewById<TextView>(R.id.text)?.text =
        act.getString(R.string.author_works_loading, authorName)
    loading.show()

    Unit.ioSafe {
        val result = repo.searchByAuthor(authorUrl)
        act.runOnUiThread {
            // la ficha pudo cerrarse mientras se cargaba: nada que enseñar
            if (act.isFinishing || act.isDestroyed) return@runOnUiThread
            try {
                if (loading.isShowing) loading.dismiss()
            } catch (t: Throwable) {
                logError(t)
            }
            when (result) {
                is Resource.Success -> {
                    if (result.value.isEmpty()) {
                        CommonActivity.showToast(
                            act.getString(R.string.author_works_empty, authorName)
                        )
                    } else {
                        // Mismo sheet Compose que el «mostrar más» de la búsqueda (antes abría el
                        // BottomSheetDialog heredado de SearchFragment.loadHomepageList)
                        onLoaded(
                            HomePageList(
                                act.getString(R.string.author_works_title, authorName),
                                result.value
                            )
                        )
                    }
                }

                is Resource.Failure -> CommonActivity.showToast(act.getString(R.string.author_works_error))
                else -> Unit
            }
        }
    }
}

/**
 * Sale de la ficha y abre la Biblioteca con el buscador de "Buscar mis novelas…" relleno
 * con "Proveedor: [nombre]" (ResultFragment.openLibraryFilteredByProvider). Todavía no hay
 * ruta Compose que lleve el filtro, así que se usa la MISMA navegación legacy del original.
 */
fun resultadoOpenLibraryFilteredByProvider(activity: Activity?, providerName: String) {
    val act = activity ?: return
    val args = Bundle().apply {
        putString(
            DownloadFragment.ARG_PROVIDER_QUERY,
            act.getString(R.string.provider_filter_query, providerName)
        )
    }
    act.navigate(id.navigation_download, args, MainActivity.navOptions)
}

/**
 * Abre la búsqueda avanzada con el título de la novela SIN traducir, recordando esta
 * novela como origen por si luego se migra (ResultFragment.searchByOriginalTitle).
 * Reutiliza el helper legacy: navega la pila de fragmentos como siempre.
 */
fun resultadoSearchByOriginalTitle(
    activity: Activity?,
    viewModel: ResultViewModel,
    res: LoadResponse,
) {
    NovelMigration.searchByOriginalTitle(
        activity,
        res.untranslatedName,
        viewModel.currentMigrationSource()
    )
}

/**
 * "Copiar a…" (ResultFragment.showCopyReplacementsDialog): elige una o varias novelas de
 * la biblioteca (con buscador) y les añade las sustituciones de esta ficha.
 */
fun resultadoShowCopyReplacementsDialog(activity: Activity?, viewModel: ResultViewModel) {
    val current = viewModel.currentReplacementsNovel() ?: return
    val rules = viewModel.replacements.value.orEmpty()
    if (rules.isEmpty()) return

    // leer la biblioteca recorre muchas claves: fuera del hilo principal
    Unit.ioSafe {
        val withRules = TextReplacements.novelsWithRules()
        val entries = TextReplacements.libraryNovelNames()
            .filter { it != current }
            .sortedWith(String.CASE_INSENSITIVE_ORDER)
            .map { name ->
                // entre paréntesis, cuántas sustituciones tiene ya cada novela
                NovelPickerEntry(name, withRules[name]?.let { "$name ($it)" } ?: name)
            }

        val act = activity ?: return@ioSafe
        act.runOnUiThread {
            if (entries.isEmpty()) {
                CommonActivity.showToast(R.string.replace_copy_no_novels)
                return@runOnUiThread
            }
            act.showNovelPickerDialog(
                act.getString(R.string.replace_copy_title),
                entries
            ) { targets ->
                if (targets.isEmpty()) return@showNovelPickerDialog

                val changed = TextReplacements.copyTo(targets, rules)
                if (changed == 0) {
                    CommonActivity.showToast(R.string.replace_copy_nothing_new)
                } else {
                    CommonActivity.showToast(
                        act.resources.getQuantityString(
                            R.plurals.replace_copy_done, changed, changed
                        )
                    )
                }
            }
        }
    }
}

/**
 * "Importar de…" (ResultFragment.showImportReplacementsDialog): trae a esta ficha las
 * sustituciones de otras novelas de la biblioteca que ya las tengan.
 */
fun resultadoShowImportReplacementsDialog(activity: Activity?, viewModel: ResultViewModel) {
    val current = viewModel.currentReplacementsNovel() ?: return

    Unit.ioSafe {
        val counts = TextReplacements.novelsWithRules()
        val entries = TextReplacements.libraryNovelNames()
            .filter { it != current && it in counts }
            .sortedWith(String.CASE_INSENSITIVE_ORDER)
            .map { name -> NovelPickerEntry(name, "$name (${counts[name]})") }

        val act = activity ?: return@ioSafe
        act.runOnUiThread {
            if (entries.isEmpty()) {
                CommonActivity.showToast(R.string.replace_import_no_novels)
                return@runOnUiThread
            }
            act.showNovelPickerDialog(
                act.getString(R.string.replace_import_title),
                entries
            ) { sources ->
                val incoming = sources.flatMap { TextReplacements.get(it) }
                if (incoming.isEmpty()) return@showNovelPickerDialog

                val result = viewModel.mergeReplacements(incoming)
                    ?: return@showNovelPickerDialog
                if (result.changed) {
                    CommonActivity.showToast(
                        act.getString(R.string.replace_import_done, result.added, result.updated)
                    )
                } else {
                    CommonActivity.showToast(R.string.replace_import_nothing_new)
                }
            }
        }
    }
}

/** Fuente de migración de esta ficha si ya está cargada (para abrir búsquedas desde ella). */
fun resultadoMigrationSourceOf(viewModel: ResultViewModel): MigrationSource? =
    viewModel.currentMigrationSource()
