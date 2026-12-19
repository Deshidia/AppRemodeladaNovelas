package com.lagradost.quicknovel.network

import android.annotation.SuppressLint
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AlertDialog
import com.lagradost.quicknovel.CommonActivity
import com.lagradost.quicknovel.R
import com.lagradost.quicknovel.util.Coroutines.main
import com.lagradost.quicknovel.util.Coroutines.runOnMainThread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONTokener
import kotlin.time.Duration.Companion.seconds

/**
 * WebView visible en un diálogo para que la persona complete ella misma la verificación de un
 * sitio. Las cookies quedan en el CookieManager del sistema, compartidas con [BackgroundWebView].
 *
 * El acceso se serializa con un [Mutex] (como [LoginWebView]): dos cargas pueden fallar el
 * desafío a la vez y sin el candado se apilarían dos diálogos; con él, la segunda espera su
 * turno —y para entonces la primera ya resolvió el desafío y suele sobrar—.
 */
object VerificationWebView {
    private const val POLL_MS = 500L
    private val mutex = Mutex()

    /**
     * Abre [url] y evalúa periódicamente [expression] (JavaScript que devuelve null mientras la
     * página no esté lista, o el texto buscado). Devuelve null si se cancela o vence el plazo.
     */
    @SuppressLint("SetJavaScriptEnabled")
    suspend fun open(url: String, expression: String, timeoutSeconds: Long = 120): String? {
        return mutex.withLock {
            openLocked(url, expression, timeoutSeconds)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun openLocked(
        url: String,
        expression: String,
        timeoutSeconds: Long
    ): String? {
        val result = CompletableDeferred<String?>()
        var dialog: AlertDialog? = null
        var webView: WebView? = null // solo se toca en el hilo principal

        try {
            main {
                if (result.isCompleted) return@main
                val activity = CommonActivity.activity
                if (activity == null || activity.isFinishing) {
                    result.complete(null)
                    return@main
                }
                try {
                    val view = WebView(activity).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        CookieManager.getInstance().setAcceptCookie(true)
                        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                        webViewClient = WebViewClient()
                    }
                    webView = view
                    // Misma identidad que el WebView de fondo (UA chromeizado, sin X-Requested-With):
                    // la cf_clearance que gane la persona aquí tiene que valer para las peticiones
                    // posteriores, que van con ese UA; con el UA de WebView no valdría
                    BackgroundWebView.applyBrowserIdentity(view.settings, url)
                    val created = AlertDialog.Builder(activity)
                        .setTitle(R.string.site_verification_title)
                        .setView(view)
                        .setNegativeButton(android.R.string.cancel) { _, _ -> result.complete(null) }
                        .setOnCancelListener { result.complete(null) }
                        .create()
                    dialog = created
                    created.show()
                    created.window?.setLayout(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        (activity.resources.displayMetrics.heightPixels * 0.85).toInt()
                    )
                    view.loadUrl(url)
                } catch (e: Exception) {
                    result.complete(null)
                }
            }

            return withTimeoutOrNull(timeoutSeconds.seconds) {
                while (!result.isCompleted) {
                    withTimeoutOrNull(POLL_MS) { result.join() }
                    runOnMainThread {
                        if (!result.isCompleted) webView?.evaluateJavascript(expression) { json ->
                            // evaluateJavascript entrega el valor codificado como JSON
                            val value = runCatching { JSONTokener(json).nextValue() as? String }
                                .getOrNull()
                            if (!value.isNullOrBlank()) result.complete(value)
                        }
                    }
                }
                result.await()
            }
        } finally {
            result.cancel()
            runOnMainThread {
                runCatching { dialog?.dismiss() }
                webView?.let { view ->
                    runCatching { view.stopLoading() }
                    runCatching { view.destroy() }
                }
                webView = null
                dialog = null
            }
        }
    }
}
