package com.lagradost.quicknovel.ui.result

import android.animation.ObjectAnimator
import android.annotation.SuppressLint
import android.content.DialogInterface
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.TextPaint
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.SearchView
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.view.doOnNextLayout
import androidx.core.view.isVisible
import androidx.core.view.postDelayed
import androidx.core.widget.NestedScrollView
import androidx.core.widget.doOnTextChanged
import androidx.fragment.app.viewModels
import androidx.recyclerview.widget.GridLayoutManager
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipDrawable
import com.google.android.material.tabs.TabLayout
import com.lagradost.quicknovel.CommonActivity
import com.lagradost.quicknovel.CommonActivity.showToast
import com.lagradost.quicknovel.DownloadState
import com.lagradost.quicknovel.HomePageList
import com.lagradost.quicknovel.LoadResponse
import com.lagradost.quicknovel.MainActivity
import com.lagradost.quicknovel.MainActivity.Companion.navigate
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.StreamResponse
import com.lagradost.quicknovel.untranslatedName
import com.lagradost.quicknovel.databinding.ChapterDialogBinding
import com.lagradost.quicknovel.databinding.ResultReplaceItemBinding
import com.lagradost.quicknovel.databinding.FragmentResultBinding
import com.lagradost.quicknovel.mvvm.Resource
import com.lagradost.quicknovel.mvvm.debugException
import com.lagradost.quicknovel.mvvm.logError
import com.lagradost.quicknovel.mvvm.observe
import com.lagradost.quicknovel.mvvm.observeNullable
import com.lagradost.quicknovel.ui.BaseFragment
import com.lagradost.quicknovel.ui.LibraryCategoriesDialog
import com.lagradost.quicknovel.ui.LibraryListManager
import com.lagradost.quicknovel.ui.download.DownloadFragment
import com.lagradost.quicknovel.ui.mainpage.MainAdapter
import com.lagradost.quicknovel.ui.mainpage.MainPageFragment
import com.lagradost.quicknovel.ui.search.SearchFragment
import com.lagradost.quicknovel.ui.search.SearchViewModel
import com.lagradost.quicknovel.ui.setRecycledViewPool
import com.lagradost.quicknovel.ui.txt
import com.lagradost.quicknovel.util.Coroutines.ioSafe
import com.lagradost.quicknovel.util.DownloadTranslation
import com.lagradost.quicknovel.util.DownloadTranslator
import com.lagradost.quicknovel.util.ReplaceTiming
import com.lagradost.quicknovel.util.SettingsHelper.getRating
import com.lagradost.quicknovel.util.TextReplacement
import com.lagradost.quicknovel.util.TextReplacements
import com.lagradost.quicknovel.util.UIHelper
import com.lagradost.quicknovel.util.UIHelper.clipboardHelper
import com.lagradost.quicknovel.util.UIHelper.colorFromAttribute
import com.lagradost.quicknovel.util.UIHelper.fixPaddingStatusbar
import com.lagradost.quicknovel.util.UIHelper.getStatusBarHeight
import com.lagradost.quicknovel.util.UIHelper.hideKeyboard
import com.lagradost.quicknovel.util.UIHelper.html
import com.lagradost.quicknovel.util.UIHelper.humanReadableByteCountSI
import com.lagradost.quicknovel.util.UIHelper.popupMenu
import com.lagradost.quicknovel.util.UIHelper.setImage
import com.lagradost.quicknovel.util.SingleSelectionHelper.showDialog
import com.lagradost.quicknovel.util.toPx
import androidx.activity.OnBackPressedCallback
import java.util.BitSet

const val MAX_SYNO_LENGH = 300

class ResultFragment : BaseFragment<FragmentResultBinding>(
    BindingCreator.Inflate(FragmentResultBinding::inflate)
) {
    private val viewModel: ResultViewModel by viewModels()

    /** ViewModel de búsqueda: solo para abrir las obras del autor (ver [openAuthorWorks]). */
    private val searchViewModel: SearchViewModel by viewModels()

    /** app oficial: con capítulos seleccionados, "atrás" limpia la selección. */
    private var chapterSelectionBackCallback: OnBackPressedCallback? = null

    companion object {
        /** Id de la pestaña "Sustituir" (0 = Novela, 1 = Reseñas, 2 = Relacionado, 3 = Capítulos). */
        const val TAB_REPLACE = 4

        fun newInstance(
            url: String,
            apiName: String,
            startAction: Int = 0,
            migrationSource: MigrationSource? = null
        ): Bundle =
            Bundle().apply {
                //println(data)
                putString("url", url)
                putString("apiName", apiName)
                putInt("startAction", startAction)
                // novela desde cuya búsqueda por título original se abrió esta ficha
                migrationSource?.writeTo(this)
            }

    }

    override fun fixLayout(view: View) {
        val compactView = false //activity?.getGridIsCompact() ?: return
        val spanCountLandscape = if (compactView) 2 else 6
        val spanCountPortrait = if (compactView) 1 else 3
        val orientation = resources.configuration.orientation
        if (orientation == Configuration.ORIENTATION_LANDSCAPE) {
            binding?.relatedList?.spanCount = spanCountLandscape
        } else {
            binding?.relatedList?.spanCount = spanCountPortrait
        }
        binding?.resultHolder?.post { // BUG FIX
            updateScrollHeight()
        }
    }

    //private lateinit var viewModel: ResultViewModel

    val repo get() = viewModel.repo


    @SuppressLint("NotifyDataSetChanged")
    override fun onResume() {
        super.onResume()
        //only if really is onResume
        if (viewModel.isResume) {
            (binding?.chapterList?.adapter as? ChapterAdapter)?.notifyDataSetChanged()
            viewModel.isResume = false
        }

        // al migrar desde otra ficha, la antigua (que sigue debajo en la pila) deja de estar
        // en la biblioteca: se vuelve a leer para no mostrar el marcador desfasado
        viewModel.refreshReadStates()

        activity?.apply {
            window?.navigationBarColor =
                colorFromAttribute(R.attr.primaryBlackBackground)
        }
    }

    /**
     * Abre la búsqueda avanzada con el título de la novela SIN traducir (el que usan las
     * fuentes), recordando esta novela como origen por si luego se migra a otra fuente.
     */
    private fun searchByOriginalTitle(res: LoadResponse) {
        NovelMigration.searchByOriginalTitle(
            activity,
            res.untranslatedName,
            viewModel.currentMigrationSource()
        )
    }

    /**
     * Sale de la ficha y abre la Biblioteca con el buscador de "Buscar mis novelas…" relleno
     * con "Proveedor: [nombre]", que deja sólo las novelas guardadas de ese proveedor.
     * Borrar ese texto del buscador devuelve la biblioteca a su estado normal.
     *
     * [MainActivity.navOptions] además vacía la pila hasta la pantalla inicial, así que la
     * ficha queda cerrada: atrás desde la biblioteca no vuelve a ella.
     */
    private fun openLibraryFilteredByProvider(providerName: String) {
        val args = Bundle().apply {
            putString(
                DownloadFragment.ARG_PROVIDER_QUERY,
                getString(R.string.provider_filter_query, providerName)
            )
        }
        activity?.navigate(R.id.navigation_download, args, MainActivity.navOptions)
    }

    /**
     * Línea "Autor: X" encima de los tags de la ficha, cuando la fuente da el autor.
     * El nombre es clicable si el proveedor enlaza a su página/búsqueda de autor
     * ([LoadResponse.authorUrl]); sin enlace queda como texto informativo.
     *
     * Si la fuente publica nombres alternativos ([LoadResponse.alternativeNames], por
     * ahora NovelUpdates), se colocan justo debajo de esta línea, ocultos y uno por
     * línea (sus saltos originales): pulsar "Autor:" los enseña y pulsar otra vez los
     * vuelve a ocultar, y tocar un nombre lo copia al portapapeles. "Autor:" sigue
     * pareciendo texto plano: el span no cambia su dibujo y el highlight es transparente.
     */
    private fun setupAuthorLine(binding: FragmentResultBinding, res: LoadResponse) {
        val authorView = binding.resultNovelAuthor
        val altView = binding.resultNovelAltNames
        val authorName = res.author?.trim()?.takeIf { it.isNotBlank() }
        val altNames = res.alternativeNames.orEmpty()
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
        if (authorName == null) {
            authorView.isVisible = false
            authorView.text = null
            authorView.movementMethod = null
            altView.isVisible = false
            altView.text = null
            return
        }

        val prefix = getString(R.string.author_prefix)
        val text = "$prefix $authorName"
        authorView.isVisible = true

        // Los nombres alternativos se preparan ocultos: cada uno en su propia línea
        // (los saltos originales del widget) y clicable, para copiarlo al portapapeles.
        // Sin nombres no hay nada que abrir y "Autor:" vuelve a ser solo la etiqueta.
        if (altNames.isEmpty()) {
            altView.isVisible = false
            altView.text = null
            altView.movementMethod = null
            altView.highlightColor = Color.TRANSPARENT
        } else {
            val altPrefix = getString(R.string.alternative_names_prefix)
            val altText = "$altPrefix\n" + altNames.joinToString("\n")
            val altSpannable = SpannableString(altText)
            var spanStart = altPrefix.length + 1
            for (name in altNames) {
                val nameStart = spanStart
                val nameEnd = spanStart + name.length
                altSpannable.setSpan(
                    object : ClickableSpan() {
                        override fun onClick(widget: View) {
                            // copia el nombre al portapapeles; el toast de confirmación
                            // lo pone clipboardHelper (en Android 13+ lo hace el sistema)
                            clipboardHelper(txt(name), name)
                        }

                        override fun updateDrawState(ds: TextPaint) {
                            // sin cambios a propósito: cada nombre con la pinta del texto
                        }
                    },
                    nameStart,
                    nameEnd,
                    Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
                )
                spanStart = nameEnd + 1
            }
            altView.text = altSpannable
            altView.isVisible = false
            altView.movementMethod = LinkMovementMethod.getInstance()
            altView.highlightColor = Color.TRANSPARENT
        }

        val authorUrl = res.authorUrl?.takeIf { it.isNotBlank() }
        if (authorUrl == null && altNames.isEmpty()) {
            authorView.text = text
            authorView.movementMethod = null
            authorView.highlightColor = Color.TRANSPARENT
            return
        }

        val spannable = SpannableString(text)
        if (altNames.isNotEmpty()) {
            // "Autor:" enseña/vuelve a ocultar los nombres alternativos SIN cambiar su
            // aspecto: updateDrawState vacío (ni color ni subrayado) y highlight
            // transparente, así que sigue pareciendo el texto plano de siempre.
            spannable.setSpan(
                object : ClickableSpan() {
                    override fun onClick(widget: View) {
                        altView.isVisible = !altView.isVisible
                    }

                    override fun updateDrawState(ds: TextPaint) {
                        // sin cambios a propósito: "Autor:" debe seguir pareciendo texto plano
                    }
                },
                0,
                prefix.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        if (authorUrl != null) {
            // el mismo color de acento que la línea de proveedor/result_author (?attr/colorAccent);
            // el attr es de appcompat, no del R de la app
            val accent = authorView.context
                .colorFromAttribute(androidx.appcompat.R.attr.colorAccent)
            spannable.setSpan(
                object : ClickableSpan() {
                    override fun onClick(widget: View) {
                        openAuthorWorks(res)
                    }

                    override fun updateDrawState(ds: TextPaint) {
                        ds.color = accent
                        ds.isUnderlineText = false
                    }
                },
                // solo el nombre es clicable: "Autor: " queda como etiqueta
                prefix.length + 1,
                text.length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        authorView.text = spannable
        authorView.movementMethod = LinkMovementMethod.getInstance()
        authorView.highlightColor = Color.TRANSPARENT
    }

    /**
     * Obras del autor de esta novela dentro del propio proveedor: carga la página de autor
     * que el proveedor enlazó ([LoadResponse.authorUrl]) y muestra las novelas en la misma
     * hoja inferior de la búsqueda avanzada; tocar una abre su ficha normal.
     */
    private fun openAuthorWorks(res: LoadResponse) {
        val authorUrl = res.authorUrl?.takeIf { it.isNotBlank() } ?: return
        val repo = this.repo ?: return
        val authorName = res.author?.trim().orEmpty()
        val act = activity ?: return

        val loading = AlertDialog.Builder(act, R.style.AlertDialogCustom)
            .setView(R.layout.single_loading)
            .create()
        loading.findViewById<TextView>(R.id.text)?.text =
            getString(R.string.author_works_loading, authorName)
        loading.show()

        ioSafe {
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
                            showToast(getString(R.string.author_works_empty, authorName))
                        } else {
                            SearchFragment.loadHomepageList(
                                searchViewModel,
                                HomePageList(
                                    getString(R.string.author_works_title, authorName),
                                    result.value
                                )
                            )
                        }
                    }

                    is Resource.Failure -> showToast(getString(R.string.author_works_error))
                    else -> Unit
                }
            }
        }
    }

    /** Índice de la sustitución que se está editando (null = se está creando una nueva). */
    private var editingReplacement: Int? = null

    private fun resetReplaceForm(binding: FragmentResultBinding) {
        binding.apply {
            editingReplacement = null
            replaceOriginalInput.setText("")
            replaceReplacementInput.setText("")
            replaceOriginalLayout.error = null
            replaceReplacementLayout.error = null
            replaceAddBtn.setText(R.string.replace_add)
            replaceAddBtn.setIconResource(R.drawable.ic_baseline_add_24)
            replaceCancelBtn.isVisible = false
        }
    }

    private fun setupReplaceTab(binding: FragmentResultBinding) {
        binding.apply {
            replaceOriginalInput.doOnTextChanged { _, _, _, _ ->
                replaceOriginalLayout.error = null
                replaceReplacementLayout.error = null
            }
            replaceReplacementInput.doOnTextChanged { _, _, _, _ ->
                replaceReplacementLayout.error = null
            }

            replaceCancelBtn.setOnClickListener {
                resetReplaceForm(binding)
                hideKeyboard()
            }

            replaceCopyToBtn.setOnClickListener { showCopyReplacementsDialog() }
            replaceImportBtn.setOnClickListener { showImportReplacementsDialog() }

            replaceAddBtn.setOnClickListener {
                val original = replaceOriginalInput.text?.toString().orEmpty()
                // un salto de línea desalinearía los párrafos al traducir
                val replacement =
                    replaceReplacementInput.text?.toString().orEmpty().replace('\n', ' ')

                if (original.isEmpty()) {
                    replaceOriginalLayout.error = getString(R.string.replace_original_required)
                    return@setOnClickListener
                }
                if (original == replacement) {
                    replaceReplacementLayout.error = getString(R.string.replace_same_text)
                    return@setOnClickListener
                }

                val timing =
                    if (replaceTimingBefore.isChecked) ReplaceTiming.BEFORE_TRANSLATION
                    else ReplaceTiming.AFTER_TRANSLATION

                viewModel.saveReplacement(
                    TextReplacement(original, replacement, timing),
                    editingReplacement
                )
                resetReplaceForm(binding)
                hideKeyboard()
            }
        }

        observe(viewModel.replacements) { rules ->
            renderReplacements(binding, rules)
        }
    }

    /**
     * "Copiar a…": elige una o varias novelas de la biblioteca (con buscador) y les añade las
     * sustituciones de esta ficha. Útil para novelas del mismo universo (p. ej. DanMachi y
     * Sword Oratoria) que comparten nombres.
     */
    private fun showCopyReplacementsDialog() {
        val current = viewModel.currentReplacementsNovel() ?: return
        val rules = viewModel.replacements.value.orEmpty()
        if (rules.isEmpty()) return

        // leer la biblioteca recorre muchas claves: fuera del hilo principal
        ioSafe {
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
                    showToast(R.string.replace_copy_no_novels)
                    return@runOnUiThread
                }
                act.showNovelPickerDialog(
                    act.getString(R.string.replace_copy_title),
                    entries
                ) { targets ->
                    if (targets.isEmpty()) return@showNovelPickerDialog

                    val changed = TextReplacements.copyTo(targets, rules)
                    if (changed == 0) {
                        showToast(R.string.replace_copy_nothing_new)
                    } else {
                        showToast(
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
     * "Importar de…": trae a esta ficha las sustituciones de otras novelas de la biblioteca que
     * ya las tengan.
     */
    private fun showImportReplacementsDialog() {
        val current = viewModel.currentReplacementsNovel() ?: return

        ioSafe {
            val counts = TextReplacements.novelsWithRules()
            val entries = TextReplacements.libraryNovelNames()
                .filter { it != current && it in counts }
                .sortedWith(String.CASE_INSENSITIVE_ORDER)
                .map { name -> NovelPickerEntry(name, "$name (${counts[name]})") }

            val act = activity ?: return@ioSafe
            act.runOnUiThread {
                if (entries.isEmpty()) {
                    showToast(R.string.replace_import_no_novels)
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
                        showToast(
                            act.getString(
                                R.string.replace_import_done, result.added, result.updated
                            )
                        )
                    } else {
                        showToast(R.string.replace_import_nothing_new)
                    }
                }
            }
        }
    }

    private fun renderReplacements(binding: FragmentResultBinding, rules: List<TextReplacement>) {
        binding.apply {
            replaceList.removeAllViews()
            replaceEmpty.isVisible = rules.isEmpty()
            replaceSavedNote.isVisible = rules.isNotEmpty()
            // sin reglas no hay nada que copiar
            replaceCopyToBtn.isEnabled = rules.isNotEmpty()
            replaceCopyToBtn.alpha = if (rules.isEmpty()) 0.4f else 1f

            rules.forEachIndexed { index, rule ->
                val item = ResultReplaceItemBinding.inflate(layoutInflater, replaceList, false)
                val replacementText =
                    rule.replacement.ifEmpty { getString(R.string.replace_item_empty_value) }
                item.replaceItemText.text = "${rule.original}  →  $replacementText"
                item.replaceItemTiming.setText(
                    if (rule.timing == ReplaceTiming.BEFORE_TRANSLATION) R.string.replace_before
                    else R.string.replace_after
                )

                // tocar una regla la carga en el formulario para editarla
                item.root.setOnClickListener {
                    editingReplacement = index
                    replaceOriginalInput.setText(rule.original)
                    replaceReplacementInput.setText(rule.replacement)
                    if (rule.timing == ReplaceTiming.BEFORE_TRANSLATION) {
                        replaceTimingBefore.isChecked = true
                    } else {
                        replaceTimingAfter.isChecked = true
                    }
                    replaceAddBtn.setText(R.string.replace_save)
                    replaceAddBtn.icon = null
                    replaceCancelBtn.isVisible = true
                    replaceOriginalInput.requestFocus()
                    replaceOriginalInput.setSelection(replaceOriginalInput.text?.length ?: 0)
                }

                item.replaceItemDelete.setOnClickListener {
                    val editing = editingReplacement
                    if (editing == index) {
                        resetReplaceForm(binding)
                    } else if (editing != null && editing > index) {
                        // al borrar una regla anterior, la que se edita sube una posición
                        editingReplacement = editing - 1
                    }
                    viewModel.deleteReplacement(index)
                }

                replaceList.addView(item.root)
            }
        }
    }

    /**
     * Los nombres de capítulo se traducen en segundo plano y se cambian in place cuando acaba:
     * se repinta la lista y el texto del último capítulo, que ya se habían dibujado.
     */
    @SuppressLint("NotifyDataSetChanged")
    private fun refreshChapterNames(binding: FragmentResultBinding) {
        (binding.chapterList.adapter as? ChapterAdapter)?.notifyDataSetChanged()

        val res = (viewModel.loadResponse.value as? Resource.Success)?.value as? StreamResponse
        res?.data?.lastOrNull()?.let { last ->
            binding.resultTotalChapters.text =
                getString(R.string.latest_format).format(last.name)
        }
    }

    /**
     * Barra de selección múltiple de capítulos (app oficial): "Selected N" con botones de peso
     * uniforme — cerrar; con una sola selección, seleccionar hasta arriba y hasta abajo (con el
     * icono invertido si el orden es inverso); marcar no leído si hay leídos seleccionados;
     * marcar leído si quedan leídos por marcar; y descargar si falta alguno por descargar.
     */
    @SuppressLint("NotifyDataSetChanged")
    private fun updateChapterSelectionUi(
        binding: FragmentResultBinding,
        selection: BitSet
    ) {
        val selecting = !selection.isEmpty
        binding.chapterSelectBar.isVisible = selecting
        // app oficial (BottomBar): el BackHandler solo existe mientras hay selección. Aquí eso es
        // habilitar/deshabilitar el callback en cada actualización y SIEMPRE antes del return:
        // si se dejara después del return temprano, al cerrar la selección el callback quedaría
        // activado para siempre y "atrás" no saldría de la ficha.
        chapterSelectionBackCallback?.isEnabled = selecting
        (binding.chapterList.adapter as? ChapterAdapter)?.notifyDataSetChanged()

        if (!selecting) return

        val selectedSize = selection.cardinality()
        binding.chapterSelectedCount.text =
            getString(R.string.selected_format, selectedSize)

        val size = viewModel.totalChapterCount()
        val isSingle = selectedSize == 1
        val index = if (isSingle) selection.nextSetBit(0) else -1

        // app oficial: con una selección, "seleccionar hasta aquí" y "seleccionar hasta el final"
        val reverseSort =
            ChapterSortingMethodType.from(ResultViewModel.sortChapterBy) == ChapterSortingMethodType.RevAscending
        binding.chapterSelectUp.isVisible = isSingle && index > 0
        binding.chapterSelectUp.setImageResource(
            if (reverseSort) R.drawable.move_selection_down else R.drawable.move_selection_up
        )
        binding.chapterSelectDown.isVisible = isSingle && index + 1 < size
        binding.chapterSelectDown.setImageResource(
            if (reverseSort) R.drawable.move_selection_up else R.drawable.move_selection_down
        )

        // app oficial: marcar como leído / no leído según lo que ya esté leído
        val readCount = viewModel.selectedReadCount()
        binding.chapterSelectUnread.isVisible = readCount > 0
        binding.chapterSelectRead.isVisible = readCount != selectedSize

        // app oficial: descargar solo si falta alguno por descargar
        binding.chapterSelectDownload.isVisible = viewModel.selectionHasNotDownloaded()
    }

    /**
     * Estado visual de los chips de filtro (app oficial): el chip activo marca también su estado
     * inverso, y la etiqueta cambia entre "Descargado"/"No descargado" y "Has leído"/"No leído".
     */
    private fun updateChapterFilterChips(binding: FragmentResultBinding) {
        val filter = viewModel.chapterFilterMethodType
        binding.chapterFilterChipAll.isChecked =
            filter == ChapterFilterMethodType.All
        binding.chapterFilterChipDownloaded.isChecked =
            filter == ChapterFilterMethodType.Downloaded || filter == ChapterFilterMethodType.UnDownloaded
        binding.chapterFilterChipDownloaded.text = getString(
            if (filter == ChapterFilterMethodType.UnDownloaded) R.string.not_downloaded else R.string.downloaded
        )
        binding.chapterFilterChipRead.isChecked =
            filter == ChapterFilterMethodType.Read || filter == ChapterFilterMethodType.UnRead
        binding.chapterFilterChipRead.text = getString(
            if (filter == ChapterFilterMethodType.UnRead) R.string.not_read else R.string.has_read
        )
    }

    private fun updateScrollHeight() {
        val binding = binding ?: return
        val displayMetrics = context?.resources?.displayMetrics ?: return
        val total = displayMetrics.heightPixels - binding.resultDownloadCard.height

        binding.resultNovelHolder.apply {
            setPadding(
                paddingLeft,
                paddingTop,
                paddingRight,
                maxOf(0, total)
            )
        }
        val parameter = binding.chapterList.layoutParams
        parameter.height =
            displayMetrics.heightPixels - binding.viewsAndRating.height - binding.resultTabs.height - binding.resultScrollPadding.paddingTop - binding.chapterFilterBar.height

        binding.chapterList.layoutParams = parameter
        //ViewGroup.LayoutParams(binding.chapterList.layoutParams.width,displayMetrics.heightPixels)
        /*binding.hiddenView.apply {
            setPadding(
                paddingLeft,
                paddingTop,
                paddingRight,
                maxOf(0, total)
            )
        }*/
    }


    private fun newState(loadResponse: Resource<LoadResponse>?) {
        if (loadResponse == null) return
        val binding = binding ?: return
        //activity?.window?.navigationBarColor =
        //    requireContext().colorFromAttribute(R.attr.bitDarkerGrayBackground)

        when (loadResponse) {
            is Resource.Failure -> {
                binding.apply {
                    resultLoading.isVisible = false
                    resultLoadingError.isVisible = true
                    resultHolder.isVisible = false
                    resultErrorText.text = loadResponse.errorString
                    resultPosterBlur.isVisible = false
                }
            }

            is Resource.Loading -> {
                binding.apply {
                    resultLoading.isVisible = true
                    resultLoadingError.isVisible = false
                    resultHolder.isVisible = false
                    resultPosterBlur.isVisible = false
                }
            }

            is Resource.Success -> {
                val res = loadResponse.value

                binding.apply {
                    downloadWarning.isVisible = (repo?.rateLimitTime ?: 0) > 2000

                    // Fichas con EPUB propio del sitio (raws de FuckNovelpia): sin
                    // descarga por capítulos en la barra de selección; la descarga
                    // de la ficha es el EPUB del sitio (el raw), no capítulos sueltos
                    chapterSelectDownload.isVisible = !viewModel.hasSiteEpub()

                    res.image?.let { img ->
                        // La imagen ahora se abre al clicar en la portada directamente
                        resultPoster.setOnClickListener {
                            UIHelper.showImage(it.context, img)
                        }
                        // Quitamos el click de la vista vacía para evitar interferencias con el título
                        resultEmptyView.setOnClickListener(null)
                        resultEmptyView.isClickable = false
                    }

                    resultPoster.setImage(res.image)
                    // El desenfoque se calcula sobre la imagen reducida a 1/sample (antes se ampliaba x3 con
                    // radio 100, lo que gastaba cientos de MB y segundos). Radio 11 sobre 1/3 de tamaño
                    // da el mismo aspecto que el radio 100 sobre x3 de antes.
                    resultPosterBlur.setImage(res.image, radius = 11, sample = 3)

                    resultTitle.text = res.name
                    var titleExpanded = false
                    resultTitle.setOnClickListener {
                        titleExpanded = !titleExpanded
                        resultTitle.maxLines = if (titleExpanded) 100 else 2
                        resultTitle.ellipsize = if (titleExpanded) null else TextUtils.TruncateAt.END
                    }
                    // Mantener pulsado (no el toque corto, que despliega el título completo)
                    // busca esta novela en los demás proveedores con su título original.
                    resultTitle.setOnLongClickListener { view ->
                        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        searchByOriginalTitle(res)
                        true
                    }

                    // En vez del autor se muestra el proveedor (la fuente de la novela): es
                    // también el filtro que la pulsación larga aplica en la biblioteca. Sin
                    // proveedor (p. ej. importaciones) se queda "Autor desconocido".
                    val providerName = repo?.name
                    resultAuthor.text = providerName ?: getString(R.string.no_author)
                    // Mantener pulsado el proveedor sale de la ficha y abre la biblioteca
                    // mostrando sólo sus novelas (filtro "Proveedor: X" en el buscador).
                    // Si no hay proveedor no hay nada que filtrar: sin comportamiento.
                    resultAuthor.setOnLongClickListener { view ->
                        val provider = providerName ?: return@setOnLongClickListener false
                        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        openLibraryFilteredByProvider(provider)
                        true
                    }

                    resultRatingVotedCount.text = getString(R.string.no_data)
                    res.rating?.let { rating ->
                        resultRating.text = context?.getRating(rating)
                        val votes = res.peopleVoted
                        if (votes != null) {
                            resultRatingVotedCount.text =
                                getString(R.string.votes_format).format(votes)
                        }
                    }
                    resultViews.text =
                        res.views?.let { views -> humanReadableByteCountSI(views) }
                            ?: getString(R.string.no_data)

                    resultBack.setColorFilter(Color.WHITE)
                    resultTabs.removeAllTabs()
                    resultTabs.isVisible = false
                    val hasRelated = !res.related.isNullOrEmpty()
                    val hasChapters =
                        res is StreamResponse && res.data.isNotEmpty() // this was removed because of lag, because of shitty android
                    val api = repo

                    // "Novela" y "Sustituir" son pestañas predeterminadas, el resto depende de la fuente
                    resultTabs.isVisible = true
                    resultTabs.addTab(resultTabs.newTab().setText(R.string.novel).setId(0))
                    if (api?.hasReviews == true) {
                        resultTabs.addTab(
                            resultTabs.newTab().setText(R.string.reviews).setId(1)
                        )
                    }
                    if (hasRelated) {
                        resultTabs.addTab(
                            resultTabs.newTab().setText(R.string.related).setId(2)
                        )
                        relatedList.apply {
                            setRecycledViewPool(MainAdapter.sharedPool)
                            val mainPageAdapter = MainAdapter(this, 0)
                            adapter = mainPageAdapter
                            mainPageAdapter.submitList(res.related)
                        }
                        fixLayout(binding.root)
                    }
                    if (hasChapters) {
                        resultTabs.addTab(
                            resultTabs.newTab().setText(R.string.read_action_chapters).setId(3)
                        )
                    }
                    resultTabs.addTab(
                        resultTabs.newTab().setText(R.string.replace_tab).setId(TAB_REPLACE)
                    )
                    viewModel.loadReplacements(res.name)

                    val target = viewModel.currentTabIndex.value
                    if (target != null) {
                        // las pestañas se buscan por id, no por posición (la posición varía
                        // según qué pestañas tenga la novela)
                        for (i in 0 until resultTabs.tabCount) {
                            val tab = resultTabs.getTabAt(i)
                            if (tab?.id == target) {
                                resultTabs.selectTab(tab)
                                break
                            }
                        }
                    }


                    //viewsAndRating.isVisible = res.views != null || res.peopleVoted != null

                    val readStatusText = res.status?.resource?.let { getString(it) } ?: ""
                    resultStatus.text = readStatusText
                    resultStatus.isVisible = readStatusText.isNotBlank()

                    resultTag.removeAllViews()
                    if (res.tags == null && res.status == null) {
                        // resultTagHolder.isVisible = false
                    } else {
                        // resultTagHolder.isGone = res.tags.isNullOrEmpty()
                        resultTag.apply {

                            val map =
                                api?.tags?.mapIndexed { i, (value, _) -> value to i }
                                    ?.associate { it } ?: emptyMap()

                            res.tags?.forEach { tag ->
                                val chip = Chip(context)
                                val chipDrawable = ChipDrawable.createFromAttributes(
                                    context,
                                    null,
                                    0,
                                    R.style.ChipFilled
                                )
                                chip.setChipDrawable(chipDrawable)
                                chip.text = tag
                                chip.isChecked = false
                                chip.isCheckable = false
                                chip.isFocusable = false
                                chip.isClickable = false

                                map[tag]?.let { index ->
                                    chip.isClickable = true
                                    chip.setOnClickListener {
                                        val api = repo
                                        if (api != null)
                                            activity?.navigate(
                                                R.id.global_to_navigation_mainpage,
                                                MainPageFragment.newInstance(
                                                    api.name,
                                                    tag = index
                                                )
                                            )
                                    }
                                }

                                chip.setTextColor(context.colorFromAttribute(R.attr.textColor))
                                addView(chip)
                            }
                        }
                    }

                    // "Autor: X" encima de los tags; el nombre abre las obras del autor
                    // en el propio proveedor cuando éste enlaza a su página de autor
                    setupAuthorLine(binding, res)

                    res.synopsis?.let { synopsis ->
                        val syno = if (synopsis.length > MAX_SYNO_LENGH) {
                            synopsis.substring(0, MAX_SYNO_LENGH) + "..."
                        } else {
                            synopsis
                        }

                        var isExpanded = false
                        resultSynopsisText.setOnClickListener {
                            isExpanded = !isExpanded
                            resultSynopsisText.text =
                                if (isExpanded) res.synopsis.html() else syno.html()
                        }
                        resultSynopsisText.text = syno.html()
                    } ?: run {
                        resultSynopsisText.text = "..."
                    }

                    if (res is StreamResponse) {
                        resultChaptersInfoHolder.isVisible = true
                        // Con la lista de capítulos vacía (ficha desde tarjeta o fallback offline)
                        // se muestra el último total detectado en la tarjeta guardada, no un 0
                        // engañoso: si la web no carga, el total se queda en el último valor.
                        val cachedTotal = viewModel.storedTotalChapterCount() ?: 0
                        val shownTotal = maxOf(res.data.size, cachedTotal)
                        resultChapters.text = shownTotal.toString()
                        resultChaptersInfo.text =
                            if (shownTotal == 1) getString(R.string.chapter) else getString(R.string.chapters)
                        resultQuickstream.isVisible = true
                        resultTotalChapters.isVisible = true
                        if (res.data.isNotEmpty()) {
                            resultTotalChapters.text =
                                getString(R.string.latest_format).format(res.data.last().name)
                        } else if (cachedTotal <= 0) {
                            resultTotalChapters.text = getString(R.string.no_chapters)
                        } else {
                            // hay total guardado pero no se pudo cargar la lista: el nombre del
                            // último capítulo se desconoce, así que se oculta la línea en vez de
                            // decir "No Chapters" de una novela que sí tiene capítulos
                            resultTotalChapters.isVisible = false
                        }
                    } else {
                        resultChaptersInfoHolder.isVisible = false
                        resultTotalChapters.isVisible = false
                        resultQuickstream.isVisible = false
                    }

                    resultLoading.isVisible = false
                    resultLoadingError.isVisible = false
                    resultHolder.isVisible = true
                    resultPosterBlur.isVisible = true
                    resultHolder.doOnNextLayout {
                        updateScrollHeight()
                    }
                    resultHolder.post {
                        updateScrollHeight()
                        resultHolder.post {
                            updateScrollHeight()
                            resultHolder.post {
                                updateScrollHeight()
                            }
                        }
                    }
                }
            }
        }
    }

    private fun doAction(action: Int) {
        when (action) {
            R.string.resume -> {
                viewModel.download()
            }

            R.string.download -> {
                viewModel.downloadFrom(null)
            }

            R.string.re_downloaded -> {
                viewModel.download()
            }

            R.string.download_with_ai -> {
                downloadWithTranslation(DownloadTranslation.AI)
            }

            R.string.download_with_deepl -> {
                downloadWithTranslation(DownloadTranslation.DEEPL)
            }

            R.string.download_from_chapter -> {
                val chapters =
                    ((viewModel.loadResponse.value as? Resource.Success)?.value as? StreamResponse)?.data
                        ?: return

                val act = CommonActivity.activity ?: return

                val builder: AlertDialog.Builder =
                    AlertDialog.Builder(act, R.style.AlertDialogCustom)

                val binding = ChapterDialogBinding.inflate(layoutInflater, null, false)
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
                    if (parsedInt == null || parsedInt < 0 || parsedInt >= chapters.size) {
                        binding.chapterEdit.error = act.getString(R.string.error_outside_chapter)
                    } else {
                        binding.chapterEdit.error = null
                    }
                }
            }

            R.string.delete -> {
                viewModel.deleteAlert()
            }

            R.string.pause -> {
                viewModel.pause()
            }

            R.string.stop -> {
                viewModel.stop()
            }
        }
    }

    /**
     * Descarga la novela y traduce cada capítulo con los ajustes de traducción del lector.
     * Si falta algo por configurar se avisa aquí, antes de empezar a descargar.
     */
    private fun downloadWithTranslation(translation: DownloadTranslation) {
        val novel =
            ((viewModel.loadResponse.value as? Resource.Success)?.value as? StreamResponse)
                ?: return

        val problem = DownloadTranslator.validate(translation, novel.name)
        if (problem != null) {
            showToast(problem)
            return
        }

        viewModel.downloadFrom(null, translation)
    }

    private fun getActions(): List<Int>? {
        val items = mutableListOf<Int>()
        val progressState =
            viewModel.downloadState.value ?: return null

        // Se traduce capítulo a capítulo, así que solo sirve para novelas por capítulos
        // sin EPUB propio del sitio (las fichas raw de FuckNovelpia ya descargan el
        // EPUB oficial, no hay capítulos que traducir)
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

    override fun onBindingCreated(binding: FragmentResultBinding, savedInstanceState: Bundle?) {
        val url = savedInstanceState?.getString("url") ?: arguments?.getString("url")
        ?: throw NotImplementedError()
        val apiName = savedInstanceState?.getString("apiName") ?: arguments?.getString("apiName")
        ?: throw NotImplementedError()

        activity?.window?.decorView?.clearFocus()
        hideKeyboard()

        // si la ficha se abrió desde la búsqueda por título original de otra novela
        viewModel.migrationSource = MigrationSource.readFrom(arguments)

        if (viewModel.loadResponse.value == null)
            viewModel.initState(apiName, url)

        binding.apply {
            activity?.fixPaddingStatusbar(resultInfoHeader)

            //resultOpeninbrowerText.text = apiName //""// resultUrl

            resultReloadConnectionerror.setOnClickListener {
                viewModel.initState(apiName, url)
            }

            resultOpeninbrower.setOnClickListener {
                viewModel.openInBrowser()
            }

            resultReloadConnectionOpenInBrowser.setOnClickListener {
                viewModel.openInBrowser()
            }

            reviewsFab.setOnClickListener {
                resultReviews.smoothScrollToPosition(0) // NEEDS THIS TO RESET VELOCITY
                resultMainscroll.smoothScrollTo(0, 0)
            }

            val backParameter = resultBack.layoutParams as CoordinatorLayout.LayoutParams
            backParameter.setMargins(
                backParameter.leftMargin,
                backParameter.topMargin + (activity?.getStatusBarHeight() ?: 0),
                backParameter.rightMargin,
                backParameter.bottomMargin
            )
            resultBack.layoutParams = backParameter

            resultBack.setOnClickListener {
                activity?.onBackPressedDispatcher?.onBackPressed()
                //activity?.onBackPressed()
                //    (activity as? AppCompatActivity)?.backPressed()
            }

            val parameter = resultEmptyView.layoutParams as LinearLayout.LayoutParams
            parameter.setMargins(
                parameter.leftMargin,
                parameter.topMargin + (activity?.getStatusBarHeight() ?: 0),
                parameter.rightMargin,
                parameter.bottomMargin
            )
            resultEmptyView.layoutParams = parameter

            resultShare.setOnClickListener {
                viewModel.share()
            }

            val reviewAdapter = ReviewAdapter()
            resultReviews.setRecycledViewPool(ReviewAdapter.sharedPool)
            resultReviews.adapter = reviewAdapter
            resultReviews.layoutManager = GridLayoutManager(context, 1)

            observe(viewModel.reviews) { reviews ->
                when (reviews) {
                    is Resource.Success -> {
                        resultviewReviewsLoading.isVisible = false
                        resultviewReviewsLoadingShimmer.startShimmer()
                        resultReviews.isVisible = true
                        // fuck jvm, we have to do a copy because otherwise it wont fucking register
                        reviewAdapter.submitList(reviews.value.map { it.copy() })
                    }

                    is Resource.Loading -> {
                        resultviewReviewsLoadingShimmer.stopShimmer()
                        resultviewReviewsLoading.isVisible = true
                        resultReviews.isVisible = false
                    }

                    is Resource.Failure -> {
                        debugException { "This should never happened" }
                    }
                }
            }

            resultTabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
                override fun onTabSelected(tab: TabLayout.Tab?) {
                    viewModel.switchTab(tab?.id, resultTabs.selectedTabPosition)
                }

                override fun onTabUnselected(tab: TabLayout.Tab?) {}

                override fun onTabReselected(tab: TabLayout.Tab?) {}
            })

            resultBookmark.setOnClickListener { view ->
                val context = view.context ?: return@setOnClickListener
                LibraryCategoriesDialog.show(
                    context,
                    viewModel.readStates.value ?: emptySet()
                ) { states ->
                    viewModel.bookmarkOrAskMigration(states)
                }
            }

            resultDownloadGenerateEpub.setOnClickListener {
                viewModel.readEpub()
            }

            resultDownloadBtt.setOnLongClickListener { v ->
                val items = getActions() ?: return@setOnLongClickListener true
                v.popupMenu(items.map { it to it }, null) {
                    doAction(itemId)
                }
                return@setOnLongClickListener true
            }

            resultDownloadBtt.setOnClickListener { v ->
                val actions = getActions()
                if (actions == null) {
                    viewModel.downloadOrPause()
                    return@setOnClickListener
                }
                // Las descargas con traducción son nuevas opciones del menú: no cuentan para
                // decidir qué hace el toque corto, que se comporta como siempre.
                val mainActions = actions.filter {
                    it != R.string.download_with_ai && it != R.string.download_with_deepl
                }
                if (mainActions.size == 1) {
                    doAction(mainActions[0])
                } else if (mainActions.contains(R.string.download) || mainActions.contains(R.string.pause)) {
                    viewModel.downloadOrPause()
                } else {
                    v.popupMenu(actions.map { it to it }, null) {
                        doAction(itemId)
                    }
                }
            }

            resultQuickstream.setOnClickListener {
                viewModel.streamRead()
            }

            /*downloadDeleteTrashFromResult.setOnClickListener {
                viewModel.deleteAlert()
            }*/
        }

        observe(viewModel.currentTabIndex) { pos ->
            binding.apply {
                resultNovelHolder.isVisible = 0 == pos
                // hiddenView.isGone = 0 == pos
                resultReviewsholder.isVisible = 1 == pos
                reviewsFab.isVisible = 1 == pos
                resultRelatedholder.isVisible = 2 == pos
                resultChapterholder.isVisible = 3 == pos
                resultReplaceHolder.isVisible = TAB_REPLACE == pos
            }
            // app oficial: al salir de la pestaña de capítulos se limpia la selección
            if (pos != 3 && viewModel.isSelectingChapters()) {
                viewModel.clearChapterSelection()
            }
        }

        observe(viewModel.currentTabPosition) { pos ->
            if (binding.resultTabs.selectedTabPosition != pos) {
                binding.resultTabs.selectTab(binding.resultTabs.getTabAt(pos))
            }
        }

        setupReplaceTab(binding)

        observe(viewModel.readStates) { states ->
            val listName = LibraryListManager.describe(states)
            if (listName != null) {
                binding.resultBookmark.text = listName
            } else {
                binding.resultBookmark.setText(R.string.bookmark)
            }
            binding.resultBookmark.setCompoundDrawablesWithIntrinsicBounds(
                0,
                0,
                0,
                if (listName == null) R.drawable.ic_baseline_bookmark_border_24 else R.drawable.ic_baseline_bookmark_24
            )
        }
        observe(viewModel.loadResponse, ::newState)

        binding.chapterList.apply {
            setRecycledViewPool(ChapterAdapter.sharedPool)
            val mainPageAdapter = ChapterAdapter(viewModel)
            adapter = mainPageAdapter
            setHasFixedSize(true)
        }

        observeNullable(viewModel.chapters) { chapters ->
            (binding.chapterList.adapter as? ChapterAdapter)?.let { adapter ->
                if (chapters == null || chapters.size > 300) {
                    // if we have too many it takes a long time to diff
                    adapter.submitIncomparableList(chapters)
                } else {
                    adapter.submitList(chapters)
                }
            }

            updateChapterFilterChips(binding)

            // contador de capítulos de la app oficial: "N", o "N/M" al filtrar
            val filtered = chapters?.size ?: 0
            val total = viewModel.totalChapterCount()
            binding.chapterCountText.text = getString(
                R.string.read_action_chapters_formatted,
                if (filtered == total) total.toString() else "$filtered/$total"
            )
        }

        observe(viewModel.chapterNamesChanged) {
            refreshChapterNames(binding)
        }

        binding.chapterSearch.setOnQueryTextListener(object : SearchView.OnQueryTextListener {
            override fun onQueryTextSubmit(query: String?): Boolean {
                viewModel.chapterQuery = query
                viewModel.reorderChapters()
                return true
            }

            override fun onQueryTextChange(newText: String?): Boolean {
                viewModel.chapterQuery = newText
                viewModel.reorderChapters()
                return true
            }
        })

        // ==== Filtros rápidos de capítulos (Todos / Descargado / Has leído), app oficial ====
        // Cada chip alterna entre su estado y el inverso (No descargado / No leído) y, como en
        // la app oficial, solo hay un filtro activo a la vez.
        updateChapterFilterChips(binding)

        binding.chapterFilterChipAll.setOnClickListener {
            viewModel.setChapterFilterMethod(ChapterFilterMethodType.All)
        }

        binding.chapterFilterChipDownloaded.setOnClickListener {
            viewModel.setChapterFilterMethod(
                if (viewModel.chapterFilterMethodType == ChapterFilterMethodType.Downloaded) {
                    ChapterFilterMethodType.UnDownloaded
                } else {
                    ChapterFilterMethodType.Downloaded
                }
            )
        }

        binding.chapterFilterChipRead.setOnClickListener {
            viewModel.setChapterFilterMethod(
                if (viewModel.chapterFilterMethodType == ChapterFilterMethodType.Read) {
                    ChapterFilterMethodType.UnRead
                } else {
                    ChapterFilterMethodType.Read
                }
            )
        }

        // ==== Selección múltiple de capítulos (app oficial) ====
        observe(viewModel.selectedChapters) { selection ->
            updateChapterSelectionUi(binding, selection)
        }

        observe(viewModel.chapterReadMarksChanged) {
            (binding.chapterList.adapter as? ChapterAdapter)?.notifyDataSetChanged()
        }

        binding.chapterSelectClose.setOnClickListener {
            viewModel.clearChapterSelection()
        }

        binding.chapterSelectUp.setOnClickListener {
            val selection = viewModel.selectedChapters.value ?: return@setOnClickListener
            if (selection.cardinality() != 1) return@setOnClickListener
            val index = selection.nextSetBit(0)
            if (index <= 0) return@setOnClickListener
            // app oficial: seleccionar del primero hasta el capítulo marcado
            viewModel.selectChapters(BitSet().apply { set(0, index + 1) })
        }

        binding.chapterSelectDown.setOnClickListener {
            val selection = viewModel.selectedChapters.value ?: return@setOnClickListener
            if (selection.cardinality() != 1) return@setOnClickListener
            val index = selection.nextSetBit(0)
            val size = viewModel.totalChapterCount()
            if (index < 0 || index + 1 >= size) return@setOnClickListener
            // app oficial: seleccionar del capítulo marcado hasta el final
            viewModel.selectChapters(BitSet().apply { set(index, size) })
        }

        binding.chapterSelectUnread.setOnClickListener {
            viewModel.markSelection(setToRead = false)
        }

        binding.chapterSelectRead.setOnClickListener {
            viewModel.markSelection(setToRead = true)
        }

        binding.chapterSelectDownload.setOnClickListener {
            viewModel.downloadSelection()
        }

        // app oficial: con la selección abierta, "atrás" la cierra
        chapterSelectionBackCallback = object : OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                viewModel.clearChapterSelection()
            }
        }
        requireActivity().onBackPressedDispatcher.addCallback(
            viewLifecycleOwner,
            chapterSelectionBackCallback!!
        )

        observe(viewModel.downloadState) { progressState ->
            if (progressState == null) {
                //binding.downloadDeleteTrashFromResult.isVisible = false
                return@observe
            }
            //val hasDownload = progressState.progress > 0

            // los iconos por capítulo (spinner / cola / descargado) y el chip "Descargado"
            // dependen del estado de la descarga
            viewModel.invalidateDownloadedChaptersCache()
            if (progressState.state == DownloadState.IsDone &&
                viewModel.chapterFilterMethodType == ChapterFilterMethodType.Downloaded
            ) {
                viewModel.reorderChapters()
            }
            if (viewModel.isSelectingChapters() || viewModel.currentTabIndex.value == 3) {
                (binding.chapterList.adapter as? ChapterAdapter)?.notifyDataSetChanged()
                if (viewModel.isSelectingChapters()) {
                    viewModel.selectedChapters.value?.let { selection ->
                        updateChapterSelectionUi(binding, selection)
                    }
                }
            }

            /*binding.downloadDeleteTrashFromResult.apply {
                isVisible = hasDownload
                isClickable = hasDownload
            }*/
            binding.resultDownloadProgressText.text =
                "${progressState.progress}/${progressState.total}"

            binding.resultDownloadProgressBarNotDownloaded.apply {
                println("progressState: ${progressState}")
                max = progressState.total.toInt() * 100
                val animation: ObjectAnimator = ObjectAnimator.ofInt(
                    this,
                    "progress",
                    this.progress,
                    (progressState.progress - progressState.downloaded).toInt() * 100
                )
                animation.duration = 500
                animation.setAutoCancel(true)
                animation.interpolator = DecelerateInterpolator()
                animation.start()
            }

            binding.resultDownloadProgressBar.apply {
                max = progressState.total.toInt() * 100

                val animation: ObjectAnimator = ObjectAnimator.ofInt(
                    this,
                    "progress",
                    this.progress,
                    progressState.progress.toInt() * 100
                )
                animation.duration = 500
                animation.setAutoCancel(true)
                animation.interpolator = DecelerateInterpolator()
                animation.start()
            }

            val ePubGeneration = progressState.progress > 0
            binding.resultDownloadGenerateEpub.apply {
                isClickable = ePubGeneration
                alpha = if (ePubGeneration) 1f else 0.5f
            }

            val canDownload =
                progressState.progress < progressState.total

            val canClick = progressState.total > 0
            binding.resultDownloadBtt.apply {
                isClickable = canClick
                alpha = if (canClick) 1f else 0.5f

                //iconSize = 30.toPx
                setText(
                    when (progressState.state) {
                        DownloadState.IsDone -> R.string.manage
                        DownloadState.IsDownloading -> R.string.pause
                        DownloadState.IsPaused -> R.string.resume
                        DownloadState.IsFailed -> R.string.re_downloaded
                        DownloadState.IsStopped -> R.string.downloaded
                        DownloadState.Nothing -> if (canDownload) {
                            R.string.download
                        } else {
                            R.string.manage
                        }

                        DownloadState.IsPending -> R.string.loading
                    }
                )
                setIconResource(
                    when (progressState.state) {
                        DownloadState.IsDownloading -> R.drawable.ic_baseline_pause_24
                        DownloadState.IsPaused -> R.drawable.netflix_play
                        DownloadState.IsFailed -> R.drawable.ic_baseline_autorenew_24
                        DownloadState.IsDone -> R.drawable.ic_outline_settings_24
                        DownloadState.Nothing -> if (canDownload) {
                            R.drawable.netflix_download
                        } else {
                            R.drawable.ic_outline_settings_24
                        }

                        else -> R.drawable.netflix_download
                    }
                )
            }
        }


        //result_container.setBackgroundColor(requireContext().colorFromAttribute(R.attr.bitDarkerGrayBackground))

        binding.resultMainscroll.setOnScrollChangeListener { v: NestedScrollView, _, scrollY, _, oldScrollY ->
            val arr = IntArray(2)
            binding.resultScrollPadding.getLocationOnScreen(arr)
            /*context?.resources?.displayMetrics?.let { displayMetrics->
                binding.scrollHolder.setPadding(0, (displayMetrics.heightPixels - arr[1]),0,0)
                println("scrolled: ${binding.scrollHolder.paddingTop}")

            }*/
            if (viewModel.isInReviews()) {
                binding.reviewsFab.alpha = scrollY / 50.toPx.toFloat()
            }

            val scrollFade = maxOf(0f, 1 - scrollY / 170.toPx.toFloat())
            binding.resultInfoHeader.apply {
                alpha = scrollFade
                scaleX = 0.95f + scrollFade * 0.05f
                scaleY = 0.95f + scrollFade * 0.05f
                // con alpha 0 la vista seguia capturando los toques (p. ej. el chip "Todos"
                // al pasar bajo el cartel abria la imagen de la portada); al desaparecer del
                // todo hay que quitarla del arbol para que los chips reciban el toque
                isVisible = scrollFade > 0f
            }

            val crossFade = maxOf(0f, 1 - scrollY / 140.toPx.toFloat())
            binding.resultBack.apply {
                alpha = crossFade
                isEnabled = crossFade > 0
            }

            //REVIEWS
            val dy = scrollY - oldScrollY
            if (dy > 0) { //check for scroll down
                val max = (v.getChildAt(0).measuredHeight - v.measuredHeight)
                if (scrollY >= max) {
                    viewModel.loadMoreReviews()
                }
            }
        }
    }
}