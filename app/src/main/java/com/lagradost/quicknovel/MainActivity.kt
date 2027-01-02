package com.lagradost.quicknovel

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.IdRes
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.FragmentActivity
import androidx.navigation.NavOptions
import androidx.preference.PreferenceManager
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.lagradost.nicehttp.NiceFile
import com.lagradost.nicehttp.NiceResponse
import com.lagradost.nicehttp.Requests
import com.lagradost.nicehttp.ResponseParser
import com.lagradost.nicehttp.ignoreAllSSLErrors
import com.lagradost.quicknovel.APIRepository.Companion.providersActive
import com.lagradost.quicknovel.BookDownloader2.openQuickStream
import com.lagradost.quicknovel.BookDownloader2Helper.IMPORT_SOURCE
import com.lagradost.quicknovel.BookDownloader2Helper.IMPORT_SOURCE_PDF
import com.lagradost.quicknovel.BookDownloader2Helper.checkWrite
import com.lagradost.quicknovel.BookDownloader2Helper.createQuickStream
import com.lagradost.quicknovel.BookDownloader2Helper.requestRW
import com.lagradost.quicknovel.CommonActivity.activity
import com.lagradost.quicknovel.CommonActivity.showToast
import com.lagradost.quicknovel.CommonActivity.updateLocale
import com.lagradost.quicknovel.DataStore.getKey
import com.lagradost.quicknovel.DataStore.getKeys
import com.lagradost.quicknovel.NotificationHelper.requestNotifications
import com.lagradost.quicknovel.mvvm.logError
import com.lagradost.quicknovel.mvvm.safe
import com.lagradost.quicknovel.network.CloudflareKiller
import com.lagradost.quicknovel.providers.RedditProvider
import com.lagradost.quicknovel.ui.compose.AppNav
import com.lagradost.quicknovel.ui.compose.QuickNovelApp
import com.lagradost.quicknovel.ui.compose.QuickNovelTheme
import com.lagradost.quicknovel.ui.download.DownloadFragment
import com.lagradost.quicknovel.ui.result.MigrationSource
import com.lagradost.quicknovel.ui.result.ResultFragment
import com.lagradost.quicknovel.ui.result.ResultViewModel
import com.lagradost.quicknovel.ui.search.SearchFragment
import com.lagradost.quicknovel.util.Apis.Companion.apis
import com.lagradost.quicknovel.util.Apis.Companion.getApiSettings
import com.lagradost.quicknovel.util.Apis.Companion.printProviders
import com.lagradost.quicknovel.util.BackupUtils.setUpBackup
import com.lagradost.quicknovel.util.Coroutines
import com.lagradost.quicknovel.util.CrashReporter
import com.lagradost.quicknovel.util.Coroutines.ioSafe
import com.lagradost.quicknovel.util.Coroutines.main
import com.lagradost.quicknovel.util.InAppUpdater.Companion.runAutoUpdate
import com.lagradost.quicknovel.util.ResultCached
import com.lagradost.quicknovel.util.UIHelper.colorFromAttribute
import com.lagradost.safefile.SafeFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.RequestBody
import java.lang.ref.WeakReference
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.reflect.KClass

/**
 * Actividad principal. Toda la UI vive en Compose ([QuickNovelApp]): barra de navegación,
 * NavHost, mini reproductor TTS y popup de vista previa. Esta clase conserva la lógica de
 * la app (intents compartidos, permisos, actualizaciones, registro de APIs, navegación
 * puente para código no-Compose).
 */
class MainActivity : AppCompatActivity() {
    companion object {
        private var _mainActivity: WeakReference<MainActivity>? = null
        private var mainActivity
            get() = _mainActivity?.get()
            private set(value) {
                _mainActivity = WeakReference(value)
            }

        fun loadPreviewPage(
            searchResponse: SearchResponse,
            migrationSource: MigrationSource? = null
        ) {
            mainActivity?.loadPopup(searchResponse.url, searchResponse.apiName, migrationSource)
        }

        fun loadPreviewPage(card: DownloadFragment.DownloadDataLoaded) {
            mainActivity?.loadPopup(card)
        }

        fun loadPreviewPage(cached: ResultCached) {
            mainActivity?.loadPopup(cached)
        }

        fun importEpub() {
            mainActivity?.openEpubPicker()
        }

        var app = Requests(
            OkHttpClient()
                .newBuilder()
                .ignoreAllSSLErrors()
                // Redes móviles: el connectTimeout por defecto de OkHttp (10s) se
                // queda corto con Cloudflare delante; con 15s caen menos peticiones.
                .connectTimeout(15L, TimeUnit.SECONDS)
                .readTimeout(30L, TimeUnit.SECONDS)
                .build(),
            responseParser = object : ResponseParser {
                val mapper: ObjectMapper = jacksonObjectMapper().configure(
                    DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
                    false
                )

                override fun <T : Any> parse(text: String, kClass: KClass<T>): T {
                    return mapper.readValue(text, kClass.java)
                }

                override fun <T : Any> parseSafe(text: String, kClass: KClass<T>): T? {
                    return try {
                        mapper.readValue(text, kClass.java)
                    } catch (e: Exception) {
                        null
                    }
                }

                override fun writeValueAsString(obj: Any): String {
                    return mapper.writeValueAsString(obj)
                }
            }
        ).apply {
            defaultHeaders = mapOf("user-agent" to USER_AGENT)
        }

        /**
         * El cliente de los proveedores con Cloudflare. Además del interceptor, marca cada petición
         * que haga una descarga, una precarga o un refresco de la biblioteca
         * ([CloudflareKiller.background], vía [CloudflareKiller.contextHeaders]): esos sitios
         * respetan las pausas tras un fallo en vez de volver a intentarlo una petición tras otra.
         * Sin esto, la marca solo la ponían los tres proveedores que se acordaban de ella.
         */
        val appWithInterceptor by lazy {
            object : Requests(
                baseClient = app.baseClient.newBuilder()
                    .addInterceptor(CloudflareKiller())
                    .build(),
                responseParser = app.responseParser
            ) {
                override suspend fun custom(
                    method: String,
                    url: String,
                    headers: Map<String, String>,
                    referer: String?,
                    params: Map<String, String>,
                    cookies: Map<String, String>,
                    data: Map<String, String>?,
                    files: List<NiceFile>?,
                    json: Any?,
                    requestBody: RequestBody?,
                    allowRedirects: Boolean,
                    cacheTime: Int,
                    cacheUnit: TimeUnit,
                    timeout: Long,
                    interceptor: Interceptor?,
                    verify: Boolean,
                    responseParser: ResponseParser?
                ): NiceResponse = super.custom(
                    method, url, CloudflareKiller.contextHeaders(headers), referer, params, cookies,
                    data, files, json, requestBody, allowRedirects, cacheTime, cacheUnit, timeout,
                    interceptor, verify, responseParser
                )
            }.apply {
                defaultHeaders = app.defaultHeaders
            }
        }

        // === API ===
        /**
         * Opciones de navegación equivalentes a las de la barra inferior antigua.
         * Antes dependía del NavHostFragment; ahora se construye sin controlador y la
         * [navigate] puente ignora sus animaciones (Compose usa las suyas).
         */
        var navOptions: NavOptions = NavOptions.Builder()
            .setLaunchSingleTop(true)
            .setPopUpTo(R.id.navigation_download, false)
            .build()

        fun loadResult(
            url: String,
            apiName: String,
            startAction: Int = 0,
            migrationSource: MigrationSource? = null
        ) {
            (activity as? AppCompatActivity)?.loadResult(url, apiName, startAction, migrationSource)
        }

        /**
         * Puente de navegación: traduce los ids del grafo XML antiguo (que el código legacy
         * sigue usando) a rutas de Navigation Compose a través de [AppNav].
         */
        fun Activity?.navigate(
            @IdRes navigation: Int,
            arguments: Bundle? = null,
            navOptions: NavOptions? = null
        ) {
            try {
                when (navigation) {
                    R.id.navigation_download -> {
                        // La biblioteca puede abrirse pre-filtrada por proveedor
                        val query = arguments?.getString(DownloadFragment.ARG_PROVIDER_QUERY)
                        if (query.isNullOrBlank()) {
                            AppNav.navigateTab(AppNav.ROUTE_BIBLIOTECA)
                        } else {
                            // El original usaba navOptions (popUpTo nav_download + singleTop):
                            // recortaba la pila y reutilizaba la biblioteca raíz con el filtro.
                            // Con AppNav.navigate se APILABA una segunda biblioteca y quedaban
                            // fichas fantasma debajo; se replica la semántica original.
                            AppNav.navigateTabReset("biblioteca?providerQuery=${Uri.encode(query)}")
                        }
                    }

                    R.id.navigation_search -> {
                        // La búsqueda puede abrirse con una consulta ya lanzada (migración).
                        // ARG_QUERY es privado en SearchFragment: se usa el mismo literal "query".
                        val query = arguments?.getString("query")
                        if (query.isNullOrBlank()) {
                            AppNav.navigateTab(AppNav.ROUTE_BUSQUEDA)
                        } else {
                            AppNav.navigateTab("${AppNav.ROUTE_BUSQUEDA}?query=${Uri.encode(query)}")
                        }
                    }

                    R.id.navigation_history -> AppNav.navigateTab(AppNav.ROUTE_HISTORIAL)
                    R.id.navigation_settings -> AppNav.navigateTab(AppNav.ROUTE_AJUSTES)
                    R.id.navigation_homepage -> AppNav.navigateTab(AppNav.ROUTE_INICIO)

                    R.id.navigation_mainpage,
                    R.id.global_to_navigation_mainpage -> {
                        val apiName = arguments?.getString("apiName") ?: return
                        val mainCategory = arguments.getInt("mainCategory", 0)
                        val orderBy = arguments.getInt("orderBy", 0)
                        val tag = arguments.getInt("tag", 0)
                        AppNav.navigate(
                            AppNav.routeExplorar(apiName, mainCategory, orderBy, tag)
                        )
                    }

                    R.id.global_to_navigation_results -> {
                        val url = arguments?.getString("url") ?: return
                        val apiName = arguments.getString("apiName") ?: return
                        val startAction = arguments.getInt("startAction", 0)
                        AppNav.navigate(AppNav.routeResultado(url, apiName, startAction))
                    }

                    else -> {
                        // Destino desconocido: no hay equivalente en Compose
                        logError(Throwable("navigate: destino sin puente Compose ($navigation)"))
                    }
                }
            } catch (t: Throwable) {
                logError(t)
            }
        }

        fun FragmentActivity.loadResult(
            url: String,
            apiName: String,
            startAction: Int = 0,
            migrationSource: MigrationSource? = null
        ) {
            SearchFragment.currentDialog?.dismiss()
            runOnUiThread {
                this.navigate(
                    R.id.global_to_navigation_results,
                    ResultFragment.newInstance(url, apiName, startAction, migrationSource)
                )
            }
        }

        fun Activity?.loadSearchResult(card: SearchResponse, startAction: Int = 0) {
            (this as AppCompatActivity?)?.loadResult(card.url, card.apiName, startAction)
        }

        fun AppCompatActivity.loadResultFromUrl(url: String?): Boolean {
            if (url == null) return false
            for (api in apis) {
                if (url.contains(api.mainUrl)) {
                    loadResult(url, api.name)
                    return true
                }
            }

            // kinda dirty ik
            val reddit = RedditProvider
            RedditProvider.getName(url)?.let { name ->
                try {
                    Coroutines.main {
                        val uri = withContext(Dispatchers.IO) {
                            createQuickStream(
                                QuickStreamData(
                                    QuickStreamMetaData(
                                        "Not found",
                                        name,
                                        reddit.name,
                                    ),
                                    null,
                                    mutableListOf(ChapterData("Single Post", url, null, null))
                                )
                            )
                        }
                        openQuickStream(uri)
                    }
                } catch (e: Exception) {
                    logError(e)
                }
                return true
            }
            return false
        }
    }

    private val viewModel: ResultViewModel by viewModels()

    fun loadPopup(
        resultCached: ResultCached,
    ) {
        viewModel.migrationSource = null
        viewModel.initState(resultCached)
    }

    fun loadPopup(card: DownloadFragment.DownloadDataLoaded) {
        viewModel.migrationSource = null
        viewModel.initState(card)
    }

    fun loadPopup(
        url: String,
        apiName: String,
        migrationSource: MigrationSource? = null,
    ) {
        // Este ViewModel lo comparten todas las vistas previas: se fija siempre, incluso a null.
        viewModel.migrationSource = migrationSource
        viewModel.initState(apiName, url)
    }


    //imports area -------------------------------
    private val epubPathPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            safe {
                // It lies, it can be null if file manager quits.
                if (uri == null) return@safe
                val ctx = this

                // RW perms for the path
                ctx.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )

                val file = SafeFile.fromUri(ctx, uri)
                val fileName = file?.name()

                val mimeType = ctx.contentResolver.getType(uri)
                println("Loaded epub file. Selected URI path: $uri - Name: $fileName")

                ioSafe {
                    try {
                        if (mimeType == "application/pdf" || fileName?.endsWith(".pdf") == true) {
                            BookDownloader2.downloadPDFWorkThread(uri, ctx)
                        } else {
                            BookDownloader2.downloadWorkThread(uri, ctx)
                        }
                    } catch (t: Throwable) {
                        logError(t)
                        showToast(t.message)
                    }
                }
            }
        }

    private fun openEpubPicker() {
        try {
            epubPathPicker.launch(
                arrayOf(
                    //"text/plain",
                    //"text/str",
                    //"application/octet-stream",
                    "application/pdf",
                    "application/epub+zip",
                )
            )
        } catch (e: Exception) {
            logError(e)
        }
    }

    override fun onResume() {
        super.onResume()
        activity = this
        mainActivity = this
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.action == Intent.ACTION_SEND) {
            val extraText = try { // I don't trust android
                intent.getStringExtra(Intent.EXTRA_TEXT)
            } catch (e: Exception) {
                null
            }
            val cd = intent.clipData
            val item = if (cd != null && cd.itemCount > 0) cd.getItemAt(0) else null
            val url = item?.text?.toString()

            // idk what I am doing, just hope any of these work
            if (item?.uri != null && loadResultFromUrl(item.uri?.toString())) {
                return
            }
            if (url != null && loadResultFromUrl(url)) {
                return
            }
            if (extraText != null && loadResultFromUrl(extraText)) {
                return
            }
        }
        val data: String? = intent.data?.toString()
        loadResultFromUrl(data)
    }

    override fun onNewIntent(intent: Intent) {
        handleIntent(intent)
        super.onNewIntent(intent)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateLocale() // android fucks me by chaining lang when rotating the phone
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        mainActivity = this

        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)

        val settingsManager = PreferenceManager.getDefaultSharedPreferences(this)
        CommonActivity.loadThemes(this)
        CommonActivity.init(this)

        super.onCreate(savedInstanceState)

        // Toda la UI principal en Compose: barra inferior + NavHost + TTS mini player +
        // popup de vista previa (antes activity_main.xml).
        setContent {
            QuickNovelTheme {
                QuickNovelApp(previewViewModel = viewModel)
            }
        }

        // Informe de un crash anterior (util/CrashReporter.kt): se ofrece copiarlo con un
        // toque para poder pegarlo en el chat y clavar el fallo exacto. Es un diálogo de
        // diagnóstico aparte: no cambia nada de la estética de la app.
        CrashReporter.readPendingCrash(this)?.let { report ->
            runOnUiThread {
                val reportView = android.widget.TextView(this).apply {
                    text = getString(R.string.crash_report_message) + "\n\n" + report
                    textSize = 11f
                    typeface = android.graphics.Typeface.MONOSPACE
                    setTextIsSelectable(true)
                    setPadding(48, 32, 48, 32)
                }
                val scroll = android.widget.ScrollView(this).apply { addView(reportView) }
                androidx.appcompat.app.AlertDialog.Builder(this, R.style.AlertDialogCustom)
                    .setTitle(R.string.crash_report_title)
                    .setView(scroll)
                    .setPositiveButton(R.string.crash_report_copy) { dialog, _ ->
                        CrashReporter.copyToClipboard(this, report)
                        CrashReporter.clear(this)
                        showToast(R.string.toast_copied)
                        dialog.dismiss()
                    }
                    .setNegativeButton(R.string.crash_report_discard) { dialog, _ ->
                        CrashReporter.clear(this)
                        dialog.dismiss()
                    }
                    .show()
            }
        }

        setUpBackup()

        val apiNames = getApiSettings()
        providersActive = apiNames
        val edit = settingsManager.edit()
        edit.putStringSet(getString(R.string.search_providers_list_key), providersActive)
        edit.apply()

        thread { // IDK, WARMUP OR SMTH, THIS WILL JUST REDUCE THE INITIAL LOADING TIME FOR DOWNLOADS, NO REAL USAGE, SEE @WARMUP
            val keys = getKeys(DOWNLOAD_FOLDER)
            for (k in keys) {
                getKey<DownloadFragment.DownloadData>(k)
            }
        }

        ioSafe {
            runAutoUpdate()
        }

        handleIntent(intent)

        if (!checkWrite()) {
            requestRW()
        }
        // Note that android can normally not request 2 permissions at once
        // But storage permissions are not required for android 13, but notifications are
        requestNotifications()

        printProviders()

        thread {
            test()
        }
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    window?.navigationBarColor = colorFromAttribute(R.attr.primaryGrayBackground)
                    updateLocale()

                    // If we don't disable we end up in a loop with default behavior calling
                    // this callback as well, so we disable it, run default behavior,
                    // then re-enable this callback so it can be used for next back press.
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                    isEnabled = true
                }
            }
        )
    }

    fun test() {
        // val response = app.get("https://ranobes.net/up/a-bored-lich/936969-1.html")
        // println(response.text)
    }
}
