package com.lagradost.quicknovel.ui.compose.ajustes

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.edit
import androidx.fragment.app.FragmentActivity
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.LinearLayoutManager
import com.lagradost.quicknovel.APIRepository.Companion.providersActive
import com.lagradost.quicknovel.CommonActivity
import com.lagradost.quicknovel.CommonActivity.showToast
import com.lagradost.quicknovel.ErrorLoadingException
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.databinding.LogcatBinding
import com.lagradost.quicknovel.mvvm.logError
import com.lagradost.quicknovel.ui.LibraryLockManager
import com.lagradost.quicknovel.ui.clear
import com.lagradost.quicknovel.ui.compose.QNTheme
import com.lagradost.quicknovel.ui.download.AnyAdapter
import com.lagradost.quicknovel.ui.settings.LibraryListsEditor
import com.lagradost.quicknovel.ui.settings.LogcatAdapter
import com.lagradost.quicknovel.ui.settings.SettingsFragment
import com.lagradost.quicknovel.ui.txt
import com.lagradost.quicknovel.util.Apis.Companion.apis
import com.lagradost.quicknovel.util.Apis.Companion.getApiProviderLangSettings
import com.lagradost.quicknovel.util.Apis.Companion.getApiSettings
import com.lagradost.quicknovel.util.BackupUtils.backup
import com.lagradost.quicknovel.util.BackupUtils.restorePrompt
import com.lagradost.quicknovel.util.BackupUtils.setupStream
import com.lagradost.quicknovel.util.Coroutines.ioSafe
import com.lagradost.quicknovel.util.InAppUpdater.Companion.runAutoUpdate
import com.lagradost.quicknovel.util.QuickNovelImport
import com.lagradost.quicknovel.util.SingleSelectionHelper.showBottomDialog
import com.lagradost.quicknovel.util.SingleSelectionHelper.showDialog
import com.lagradost.quicknovel.util.SingleSelectionHelper.showMultiDialog
import com.lagradost.quicknovel.util.SubtitleHelper
import com.lagradost.quicknovel.util.UIHelper.clipboardHelper
import com.lagradost.quicknovel.util.UIHelper.dismissSafe
import com.lagradost.safefile.SafeFile
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.lang.System.currentTimeMillis
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Clave literal del SwitchPreference "advanced_search" de settings.xml
 * (en el XML no es un string resource, y SearchFragment la lee con el literal).
 */
private const val ADVANCED_SEARCH_KEY = "advanced_search"

/**
 * Pantalla de Ajustes en Compose: reemplazo de ui/settings/SettingsFragment.kt.
 *
 * Reproduce TODAS las preferencias de res/xml/settings.xml con las mismas secciones
 * (Búsqueda / General / Info), las mismas claves de SharedPreferences y el mismo
 * comportamiento (los diálogos de selección reutilizan los legacy de
 * util/SingleSelectionHelper y los helpers de SettingsFragment/BackupUtils/etc).
 *
 * El aspecto de cada fila (icono blanco en marco de 56dp, título 16sp, resumen 14sp
 * gris, cabeceras de categoría en el teal de androidx.preference, sin divisores) lo
 * implementan los widgets de QnPreferenceWidgets.kt replicando preference_material.xml
 * y preference_category_material.xml del original.
 */
@Composable
fun AjustesScreen() {
    val context = LocalContext.current
    val colors = QNTheme.colors
    val prefs = remember { PreferenceManager.getDefaultSharedPreferences(context) }

    // ------------------------------------------------------------------
    // Claves EXACTAS de res/xml/settings.xml, resueltas igual que hacía
    // SettingsFragment (getString) para que el resto de la app no cambie.
    // ------------------------------------------------------------------
    val providersKey = remember { context.getString(R.string.search_providers_list_key) }
    val providerLangKey = remember { context.getString(R.string.provider_lang_key) }
    val localeKey = remember { context.getString(R.string.locale_key) }
    val downloadPathKey = remember { context.getString(R.string.download_path_key) }
    val downloadPathPrefKey = remember { context.getString(R.string.download_path_pref) }
    val ratingFormatKey = remember { context.getString(R.string.rating_format_key) }
    val downloadFormatKey = remember { context.getString(R.string.download_format_key) }
    val themeKey = remember { context.getString(R.string.theme_key) }
    val primaryColorKey = remember { context.getString(R.string.primary_color_key) }
    val autoUpdateKey = remember { context.getString(R.string.auto_update_key) }
    val externalReaderKey = remember { context.getString(R.string.external_reader_key) }
    val removeExternalKey = remember { context.getString(R.string.remove_external_key) }

    // Selector de carpetas para la ruta de descarga (mismo contrato que el pathPicker
    // del fragment: ActivityResultContracts.OpenDocumentTree + permisos persistentes).
    val pathPicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            // Miente: puede ser null si el gestor de archivos se cierra.
            if (uri == null) return@rememberLauncherForActivityResult
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION

            context.contentResolver.takePersistableUriPermission(uri, flags)

            val file = SafeFile.fromUri(context, uri)
            val filePath = file?.filePath()

            // Se guarda la URI real en download_path_key (por los permisos) y la ruta
            // "bonita" en download_path_pref, que aquí es puramente cosmética.
            prefs.edit { putString(downloadPathKey, uri.toString()) }
            (filePath ?: uri.toString()).let {
                prefs.edit { putString(downloadPathPrefKey, it) }
            }
        }

    // Selector de una copia de seguridad de QuickNovel para traer sus novelas a la biblioteca
    // (mismo contrato que el restoreFileSelector de BackupUtils: OpenDocument con la URI).
    val quickNovelImportPicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            // Miente: puede ser null si el gestor de archivos se cierra.
            if (uri == null) return@rememberLauncherForActivityResult
            Unit.ioSafe {
                val result = runCatching { QuickNovelImport.import(context, uri) }
                CommonActivity.activity?.runOnUiThread {
                    result.fold(
                        onSuccess = { summary ->
                            showToast(
                                // Sin contar las saltadas: una copia con sólo epubs locales tampoco
                                // ha traído nada, y "Importadas 0" confundiría.
                                if (summary.imported == 0 && summary.alreadyPresent == 0) {
                                    context.getString(R.string.import_quicknovel_backup_none)
                                } else {
                                    context.getString(
                                        R.string.import_quicknovel_backup_done,
                                        summary.imported,
                                        summary.alreadyPresent,
                                    )
                                },
                                Toast.LENGTH_LONG,
                            )
                        },
                        onFailure = {
                            showToast(
                                context.getString(
                                    R.string.import_quicknovel_backup_failed,
                                    it.message ?: it.toString(),
                                ),
                                Toast.LENGTH_LONG,
                            )
                        },
                    )
                }
            }
        }

    // Bloqueo automático de las categorías protegidas con huella: cuánto tiempo siguen
    // abiertas tras salir de la biblioteca (0 = se bloquean al salir). El valor NO está
    // en SharedPreferences sino en DataStore vía LibraryLockManager, igual que el fragment.
    val lockTimeoutSeconds = remember { intArrayOf(0, 60, 300, 900) }
    val lockTimeoutNames = listOf(
        stringResource(R.string.library_lock_timeout_0),
        stringResource(R.string.library_lock_timeout_60),
        stringResource(R.string.library_lock_timeout_300),
        stringResource(R.string.library_lock_timeout_900),
    )
    var lockTimeoutIndex by remember {
        mutableStateOf(
            lockTimeoutSeconds.indexOf(LibraryLockManager.getTimeoutSeconds()).coerceAtLeast(0)
        )
    }

    // Entradas de las listas (mismos arrays que usaba el fragment).
    val ratingFormatEntries = remember { context.resources.getStringArray(R.array.RatingFormat).toList() }
    val ratingFormatValues = remember { context.resources.getStringArray(R.array.RatingFormatData).toList() }
    val downloadFormatEntries = remember { context.resources.getStringArray(R.array.DownloadGridFormat).toList() }
    val downloadFormatValues = remember { context.resources.getStringArray(R.array.DownloadGridFormatData).toList() }
    val themeEntries = remember { themeList(context, R.array.themes_names, R.array.themes_names_values) }
    val primaryColorEntries =
        remember { themeList(context, R.array.themes_overlay_names, R.array.themes_overlay_names_values) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.primaryBlackBackground)
    ) {
        // El original (PreferenceFragmentCompat dentro del NavHost) NO tenía barra de
        // título: la lista empezaba arriba del todo, solo con el padding de la status
        // bar translúcida.
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
            // windowTranslucentStatus=true: el contenido empezaba DEBAJO de la barra de
            // estado translúcida, sin insets (PreferenceFragmentCompat no los aplicaba)
        ) {
            // La primera <PreferenceCategory /> de settings.xml (vacía, sin título) mide
            // 32dp: marginTop 16dp + paddingTop 8dp + paddingBottom 8dp.
            item { Spacer(modifier = Modifier.height(32.dp)) }

            // ============================ Búsqueda ============================
            item { QnSettingsSection(stringResource(R.string.search)) }

            item {
                QnSwitchPreference(
                    iconRes = R.drawable.search_icon_white,
                    title = stringResource(R.string.advanced_search),
                    summary = stringResource(R.string.advanced_search_desc),
                    key = ADVANCED_SEARCH_KEY, // clave literal, así está en settings.xml
                    defaultValue = true,       // app:defaultValue="true"
                )
            }
            item {
                // Sin resumen: en el XML original es una <Preference> sin android:summary
                // y useSimpleSummaryProvider no tiene efecto en Preference (solo en
                // ListPreference/EditTextPreference), así que androidx.preference no
                // muestra ningún valor debajo del título.
                QnPreference(
                    iconRes = R.drawable.ic_baseline_cloud_24,
                    title = stringResource(R.string.search_providers),
                ) {
                    showSearchProvidersDialog(context, prefs, providersKey)
                }
            }
            item {
                QnPreference(
                    iconRes = R.drawable.netflix_download,
                    title = stringResource(R.string.download_path_pref),
                ) {
                    showDownloadPathDialog(
                        context,
                        prefs,
                        downloadPathKey,
                        downloadPathPrefKey,
                    ) {
                        // Última entrada del diálogo = carpeta personalizada.
                        try {
                            pathPicker.launch(Uri.EMPTY)
                        } catch (e: Exception) {
                            logError(e)
                        }
                    }
                }
            }
            item {
                QnPreference(
                    iconRes = R.drawable.ic_baseline_language_24,
                    title = stringResource(R.string.provider_lang_settings),
                ) {
                    showProviderLangDialog(context, prefs, providerLangKey)
                }
            }
            item {
                QnPreference(
                    iconRes = R.drawable.ic_baseline_language_24,
                    title = stringResource(R.string.locale_settings),
                ) {
                    showLocaleDialog(context, prefs, localeKey)
                }
            }

            // ============================ General ============================
            item { QnSettingsSection(stringResource(R.string.general)) }

            item {
                QnListPreference(
                    iconRes = R.drawable.ic_baseline_star_24,
                    title = stringResource(R.string.rating_format),
                    key = ratingFormatKey,
                    defaultValue = "star", // app:defaultValue="star"
                    entries = ratingFormatEntries,
                    entryValues = ratingFormatValues,
                    useBottomSheet = true,
                )
            }
            item {
                QnListPreference(
                    iconRes = R.drawable.ic_baseline_grid_view_24,
                    title = stringResource(R.string.library_display_mode),
                    key = downloadFormatKey,
                    defaultValue = "list", // app:defaultValue="list" (el fragment leía prefValues[1])
                    entries = downloadFormatEntries,
                    entryValues = downloadFormatValues,
                    useBottomSheet = true,
                    // El original abría este diálogo con el título de "Rating Format"
                    // (quirk heredado de SettingsFragment, se mantiene igual).
                    dialogTitle = stringResource(R.string.rating_format),
                    beforeWrite = { AnyAdapter.sharedPool.clear() },
                )
            }
            item {
                QnPreference(
                    iconRes = R.drawable.ic_baseline_edit_24,
                    title = stringResource(R.string.library_lists_settings),
                    summary = stringResource(R.string.library_lists_settings_desc),
                ) {
                    // Mismo editor legacy (AlertDialog con recicler + drag & drop).
                    LibraryListsEditor.show(context)
                }
            }
            item {
                QnPreference(
                    iconRes = R.drawable.ic_baseline_lock_24,
                    // fillColor blanco LITERAL en el drawable (sin android:tint): se ve
                    // blanco también en LightMode
                    iconTint = Color.White,
                    title = stringResource(R.string.library_lock_timeout_title),
                    summary = lockTimeoutNames[lockTimeoutIndex],
                ) {
                    val current = lockTimeoutSeconds
                        .indexOf(LibraryLockManager.getTimeoutSeconds())
                        .coerceAtLeast(0)
                    context.showBottomDialog(
                        lockTimeoutNames,
                        current,
                        context.getString(R.string.library_lock_timeout_dialog),
                        false,
                        {},
                    ) { index ->
                        LibraryLockManager.setTimeoutSeconds(lockTimeoutSeconds[index])
                        lockTimeoutIndex = index
                    }
                }
            }
            item {
                QnSwitchPreference(
                    iconRes = R.drawable.ic_baseline_notifications_active_24,
                    title = stringResource(R.string.show_app_updates),
                    summary = stringResource(R.string.show_app_updates_desc),
                    key = autoUpdateKey,
                    defaultValue = true, // app:defaultValue="true"
                )
            }
            item {
                QnSwitchPreference(
                    iconRes = R.drawable.ic_baseline_menu_book_24,
                    title = stringResource(R.string.external_reader),
                    summary = stringResource(R.string.external_reader_desc),
                    key = externalReaderKey,
                    defaultValue = true, // app:defaultValue="true"
                )
            }
            item {
                QnSwitchPreference(
                    iconRes = R.drawable.ic_baseline_edit_24,
                    title = stringResource(R.string.remove_bloat),
                    summary = stringResource(R.string.remove_bloat_desc),
                    key = removeExternalKey,
                    defaultValue = true, // app:defaultValue="true"
                )
            }
            item {
                QnListPreference(
                    iconRes = R.drawable.ic_baseline_color_lens_24,
                    title = stringResource(R.string.theme),
                    key = themeKey,
                    defaultValue = themeEntries.second.first(), // "AmoledLight", como el fragment
                    entries = themeEntries.first,
                    entryValues = themeEntries.second,
                    useBottomSheet = true,
                ) {
                    // El tema se aplica en loadThemes() al recrear la actividad.
                    CommonActivity.activity?.recreate()
                }
            }
            item {
                QnListPreference(
                    iconRes = R.drawable.ic_baseline_color_lens_24,
                    title = stringResource(R.string.primary_color_settings),
                    key = primaryColorKey,
                    defaultValue = primaryColorEntries.second.first(), // "Normal"
                    entries = primaryColorEntries.first,
                    entryValues = primaryColorEntries.second,
                    useBottomSheet = false,
                    showApply = true,
                ) {
                    // El overlay de color se aplica en loadThemes() al recrear la actividad.
                    CommonActivity.activity?.recreate()
                }
            }
            item {
                QnPreference(
                    iconRes = R.drawable.ic_baseline_system_update_24,
                    title = stringResource(R.string.check_for_update),
                ) {
                    Unit.ioSafe {
                        if (true != CommonActivity.activity?.runAutoUpdate(false)) {
                            showToast(R.string.no_update_found, Toast.LENGTH_SHORT)
                        }
                    }
                }
            }
            item {
                QnPreference(
                    iconRes = R.drawable.baseline_save_as_24,
                    title = stringResource(R.string.backup_settings),
                ) {
                    // BackupUtils.backup() es una extensión de FragmentActivity (igual que el fragment).
                    (CommonActivity.activity as? FragmentActivity)?.backup()
                }
            }
            item {
                QnPreference(
                    iconRes = R.drawable.baseline_restore_page_24,
                    title = stringResource(R.string.restore_settings),
                ) {
                    // El selector de archivo lo registra MainActivity.setUpBackup().
                    (CommonActivity.activity as? FragmentActivity)?.restorePrompt()
                }
            }
            item {
                // Trae las novelas de una copia de QuickNovel SIN restaurar nada más.
                QnPreference(
                    iconRes = R.drawable.ic_baseline_collections_bookmark_24,
                    title = stringResource(R.string.import_quicknovel_backup),
                    summary = stringResource(R.string.import_quicknovel_backup_desc),
                ) {
                    // Cualquier tipo: según el gestor de archivos el .json llega como
                    // application/json, text/plain o sin tipo conocido.
                    quickNovelImportPicker.launch(arrayOf("*/*"))
                }
            }
            item {
                QnPreference(
                    iconRes = R.drawable.baseline_description_24,
                    title = stringResource(R.string.show_log_cat),
                ) {
                    showLogcatDialog(context)
                }
            }

            // El original no añade nada tras la última fila: el gap final lo da el
            // paddingBottom de 16dp del bloque de texto de preference_material.xml.
        }
    }
}

// ============================================================================
// Diálogos y helpers (ports exactos de los bloques de SettingsFragment.kt).
// ============================================================================

/**
 * Nombres + valores de una lista de temas aplicando el mismo filtro de Monet que
 * hacía el fragment (Material You solo existe en Android 12+).
 */
private fun themeList(
    context: Context,
    namesArray: Int,
    valuesArray: Int,
): Pair<List<String>, List<String>> {
    val names = context.resources.getStringArray(namesArray).toMutableList()
    val values = context.resources.getStringArray(valuesArray).toMutableList()

    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) { // quitar Monet en Android 11 o menor
        val toRemove = values
            .mapIndexed { idx, s -> if (s.startsWith("Monet")) idx else null }
            .filterNotNull()
        var offset = 0
        toRemove.forEach { idx ->
            names.removeAt(idx - offset)
            values.removeAt(idx - offset)
            offset += 1
        }
    }

    return names.toList() to values.toList()
}

/**
 * Diálogo multi-selección de proveedores de búsqueda: port del bloque de
 * SettingsFragment.showSearchProviders (mismas claves y mismo guardado).
 */
private fun showSearchProvidersDialog(
    context: Context,
    prefs: SharedPreferences,
    providersKey: String,
) {
    val apiNames = apis.map { it.name }
    val displayNames = apis.map {
        val flag = SubtitleHelper.getFlagFromIso(it.lang) ?: "🌐"
        "$flag ${it.name}"
    }
    val active = context.getApiSettings()
    context.showMultiDialog(
        displayNames,
        apiNames.mapIndexed { index, s -> index to active.contains(s) }
            .filter { it.second }
            .map { it.first }.toList(),
        context.getString(R.string.search_providers),
        {},
    ) { list ->
        prefs.edit {
            putStringSet(providersKey, list.map { apiNames[it] }.toSet())
        }
        providersActive = context.getApiSettings()
    }
}

/**
 * Diálogo multi-selección de idiomas de proveedores: port del bloque del fragment
 * (escribe provider_lang_key como StringSet y refresca providersActive).
 */
private fun showProviderLangDialog(
    context: Context,
    prefs: SharedPreferences,
    providerLangKey: String,
) {
    context.getApiProviderLangSettings().let { current ->
        val allLangs = HashSet<String>()
        for (api in apis) {
            allLangs.add(api.lang)
        }

        val currentList = ArrayList<Int>()
        for (i in current) {
            currentList.add(allLangs.indexOf(i))
        }

        val names = allLangs.mapNotNull {
            val fullName = SubtitleHelper.fromTwoLettersToLanguage(it)
            if (fullName.isNullOrEmpty()) {
                return@mapNotNull null
            }
            val flag = SubtitleHelper.getFlagFromIso(it) ?: "🌐"
            it to "$flag $fullName"
        }

        context.showMultiDialog(
            names.map { it.second },
            currentList,
            context.getString(R.string.provider_lang_settings),
            {},
        ) { selectedList ->
            prefs.edit {
                putStringSet(providerLangKey, selectedList.map { names[it].first }.toMutableSet())
            }
            providersActive = context.getApiSettings()
        }
    }
}

/**
 * Diálogo de idioma de la app: port del bloque del fragment (CommonActivity.setLocale
 * + locale_key + recreate). El título es provider_lang_settings igual que en el
 * original (quirk heredado de SettingsFragment, se mantiene igual).
 */
private fun showLocaleDialog(
    context: Context,
    prefs: SharedPreferences,
    localeKey: String,
) {
    val tempLangs = SettingsFragment.appLanguages.toMutableList()
    val current = SettingsFragment.getCurrentLocale(context)
    val languageCodes = tempLangs.map { (_, _, iso) -> iso }
    val languageNames = tempLangs.map { (emoji, name, iso) ->
        val flag = emoji.ifBlank { SubtitleHelper.getFlagFromIso(iso) ?: "ERROR" }
        "$flag $name"
    }
    val index = languageCodes.indexOf(current)

    context.showDialog(
        languageNames,
        index,
        context.getString(R.string.provider_lang_settings),
        true,
        {},
    ) { languageIndex ->
        try {
            val code = languageCodes[languageIndex]
            CommonActivity.setLocale(context, code)
            prefs.edit { putString(localeKey, code) }
            CommonActivity.activity?.recreate()
        } catch (e: Exception) {
            logError(e)
        }
    }
}

/**
 * Diálogo de ruta de descarga: port del bloque del fragment. Lista de carpetas
 * conocidas + "Custom" que lanza el ActivityResultLauncher de OpenDocumentTree.
 * [onPickCustom] es el pathPicker.launch(Uri.EMPTY) montado en el composable.
 */
private fun showDownloadPathDialog(
    context: Context,
    prefs: SharedPreferences,
    downloadPathKey: String,
    downloadPathPrefKey: String,
    onPickCustom: () -> Unit,
) {
    val dirs = SettingsFragment.getDownloadDirs(context)

    val currentDir =
        prefs.getString(downloadPathPrefKey, null)
            ?: SettingsFragment.getDefaultDir(context)?.filePath()

    context.showBottomDialog(
        dirs + listOf("Custom"),
        dirs.indexOf(currentDir),
        context.getString(R.string.download_path_pref),
        true,
        {},
    ) { index ->
        // Última = custom
        if (index == dirs.size) {
            try {
                onPickCustom()
            } catch (e: Exception) {
                logError(e)
            }
        } else {
            // Se guardan la ruta real (clave usada) y la visual (solo cosmética).
            prefs.edit {
                putString(downloadPathKey, dirs[index])
                putString(downloadPathPrefKey, dirs[index])
            }
        }
    }
}

/**
 * Diálogo de logcat: port EXACTO del bloque del fragment (AlertDialog con el layout
 * legacy logcat.xml + LogcatAdapter, copiar/borrar/guardar con los mismos helpers).
 */
private fun showLogcatDialog(context: Context) {
    val builder = AlertDialog.Builder(context, R.style.AlertDialogCustom)

    val binding = LogcatBinding.inflate(android.view.LayoutInflater.from(context), null, false)
    builder.setView(binding.root)

    val dialog = builder.create()
    dialog.show()

    val logList = mutableListOf<String>()
    try {
        // https://developer.android.com/studio/command-line/logcat
        val process = Runtime.getRuntime().exec("logcat -d")
        val bufferedReader = BufferedReader(InputStreamReader(process.inputStream))
        bufferedReader.lineSequence().forEach { logList.add(it) }
    } catch (e: Exception) {
        logError(e) // algo irónico
    }

    val adapter = LogcatAdapter().apply { submitList(logList) }
    binding.logcatRecyclerView.layoutManager = LinearLayoutManager(context)
    binding.logcatRecyclerView.adapter = adapter

    binding.copyBtt.setOnClickListener {
        clipboardHelper(txt("Logcat"), logList.joinToString("\n"))
        dialog.dismissSafe(CommonActivity.activity)
    }

    binding.clearBtt.setOnClickListener {
        Runtime.getRuntime().exec("logcat -c")
        dialog.dismissSafe(CommonActivity.activity)
    }

    binding.saveBtt.setOnClickListener {
        val date = SimpleDateFormat("yyyy_MM_dd_HH_mm", Locale.getDefault()).format(
            Date(currentTimeMillis())
        )
        var fileStream: OutputStream?
        try {
            fileStream = setupStream(
                it.context,
                "logcat_${date}",
                "txt",
                SettingsFragment.getDefaultDir(context = it.context)
            ) ?: throw ErrorLoadingException("No stream")

            fileStream.writer().use { writer -> writer.write(logList.joinToString("\n")) }
            dialog.dismissSafe(CommonActivity.activity)
        } catch (t: Throwable) {
            logError(t)
            showToast(t.message)
        }
    }

    binding.closeBtt.setOnClickListener {
        dialog.dismissSafe(CommonActivity.activity)
    }
}
