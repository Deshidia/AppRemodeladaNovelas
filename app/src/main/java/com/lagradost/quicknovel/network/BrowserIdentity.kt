package com.lagradost.quicknovel.network

import android.util.Log
import android.webkit.WebSettings
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import com.lagradost.quicknovel.USER_AGENT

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

    fun apply(settings: WebSettings) {
        // Los Client Hints (sec-ch-ua) tienen que contar lo mismo que el User-Agent: se leen
        // antes de cambiarlo y se cambia la marca "Android WebView" por la de Chrome
        val metadata = runCatching {
            if (!WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) null
            else WebSettingsCompat.getUserAgentMetadata(settings)
        }.getOrNull()

        settings.userAgentString = userAgent()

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
