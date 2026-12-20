package com.lagradost.quicknovel.network

import android.net.Uri
import android.util.Log
import android.webkit.WebSettings

/**
 * Identidad de navegador para un WebView que va a pasar por Cloudflare: el UA chromeizado
 * ([BackgroundWebView.userAgent]), anotado como el del host de [url] (la clearance va ligada a
 * él, y es el que adjunta CloudflareKiller a las réplicas OkHttp), y sin la cabecera
 * `X-Requested-With: <paquete de la app>` que Android WebView añade a todas sus peticiones y
 * Chrome no envía.
 *
 * Es una extensión en archivo propio (y no un miembro de BackgroundWebView) para que compile
 * aunque BackgroundWebView.kt no coincida con el esperado; si algún día es miembro, el miembro
 * tiene prioridad. La cabecera se quita por reflexión sobre androidx.webkit: si la librería no
 * está o el WebView del sistema no lo soporta, simplemente no se aplica.
 */
fun BackgroundWebView.applyBrowserIdentity(settings: WebSettings, url: String) {
    val ua = userAgent()
    settings.userAgentString = ua
    Uri.parse(url).host?.lowercase()?.let { host ->
        val bare = host.removePrefix("www.")
        CloudflareKiller.hostUserAgent[bare] = ua
        CloudflareKiller.hostUserAgent["www.$bare"] = ua
        CloudflareKiller.hostUserAgent[host] = ua
    }
    runCatching {
        Class.forName("androidx.webkit.WebSettingsCompat")
            .getMethod(
                "setRequestedWithHeaderOriginAllowList",
                WebSettings::class.java,
                Set::class.java
            )
            .invoke(null, settings, emptySet<String>())
    }.onFailure { Log.d("BrowserIdentity", "no se pudo quitar X-Requested-With: ${it.message}") }
}
