package com.lagradost.quicknovel.network

import android.util.Log
import android.webkit.WebSettings
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import com.lagradost.quicknovel.USER_AGENT
import java.util.Locale

/**
 * La identidad ÚNICA de todos los WebView que pasan por Cloudflare y de las réplicas OkHttp:
 * cf_clearance va ligada al User-Agent, así que no puede haber dos.
 */
object BrowserIdentity {
    /** UA del sistema sin las dos marcas que delatan un WebView ("; wv" y "Version/4.0"). */
    fun userAgent(): String =
        (WebViewResolver.getSystemUserAgent() ?: USER_AGENT)
            .replace("; wv)", ")")
            .replace(" Version/4.0", "")
            .trim()

    /**
     * La lengua con la que se presenta el cliente en todas sus peticiones: la del sistema, como
     * el navegador, y el inglés detrás (las webs de estos proveedores están en inglés). El
     * WebView envía la suya sola; las réplicas de OkHttp tienen que llevar la MISMA, o el sitio ve
     * dos clientes con el mismo UA y distinta lengua tras la misma IP.
     */
    fun acceptLanguage(): String {
        val tag = Locale.getDefault().toLanguageTag()
        return if (tag.startsWith("en")) "en-US,en;q=0.9" else "$tag,en-US;q=0.9,en;q=0.8"
    }

    fun apply(settings: WebSettings) {
        // Los Client Hints (sec-ch-ua) tienen que contar lo mismo que el User-Agent: se leen
        // antes de cambiarlo y se cambia la marca "Android WebView" por la de Chrome
        val metadata = runCatching {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) null
            else WebSettingsCompat.getUserAgentMetadata(settings)
        }.getOrNull()

        settings.userAgentString = userAgent()

        // Android WebView añade a TODAS sus peticiones (también a las fetch() de la página) la
        // cabecera `X-Requested-With: <paquete de la app>`, que Chrome nunca envía. Es la huella
        // más clara de que la petición no viene de un navegador: el anti-scraping de FuckNovelpia
        // la detecta y bloquea la IP. Se elimina con el allow-list vacío de androidx.webkit.
        runCatching {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
                WebSettingsCompat.setRequestedWithHeaderOriginAllowList(settings, emptySet())
            }
        }.onFailure { Log.d("BrowserIdentity", "no se pudo quitar X-Requested-With: ${it.message}") }

        if (metadata == null) return
        runCatching {
            val brands = metadata.brandVersionList.map { brand ->
                if (brand.brand != "Android WebView") brand
                else UserAgentMetadata.BrandVersion.Builder()
                    .setBrand("Google Chrome")
                    .setMajorVersion(brand.majorVersion)
                    .setFullVersion(brand.fullVersion)
                    .build()
            }
            WebSettingsCompat.setUserAgentMetadata(
                settings,
                UserAgentMetadata.Builder(metadata).setBrandVersionList(brands).build()
            )
        }.onFailure { Log.d("BrowserIdentity", "sin Client Hints propios: ${it.message}") }
    }
}
