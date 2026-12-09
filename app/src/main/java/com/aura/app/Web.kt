package com.aura.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.util.Log
import android.view.View
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewClientCompat
import androidx.webkit.WebViewFeature
import java.io.IOException

/** Aura's screens are web pages inside the APK (assets/www), shown in a WebView with no internet. */
object Web {
    const val HOST = "appassets.androidplatform.net"
    const val BG = "#07061A"

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    fun setup(ctx: Context, web: WebView, bridge: Any, name: String, onLoaded: (() -> Unit)? = null, chants: Boolean = false) {
        val builder = WebViewAssetLoader.Builder()
            .setDomain(HOST)
            .addPathHandler("/", AppAssets(ctx))
        // The user's own chant recordings, so the page can preview them (files/chants).
        if (chants) builder.addPathHandler("/chants/", WebViewAssetLoader.InternalStoragePathHandler(ctx, ChantService.dir(ctx).apply { mkdirs() }))
        val loader = builder.build()
        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mediaPlaybackRequiresUserGesture = false
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            setSupportMultipleWindows(false)
            textZoom = (ctx.resources.configuration.fontScale * 100).toInt().coerceIn(90, 125)
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
            WebSettingsCompat.setAlgorithmicDarkeningAllowed(web.settings, false)
        }
        web.overScrollMode = View.OVER_SCROLL_NEVER
        web.isVerticalScrollBarEnabled = false
        web.isHorizontalScrollBarEnabled = false
        web.setBackgroundColor(Color.parseColor(BG))
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
        web.addJavascriptInterface(bridge, name)
        web.webViewClient = object : WebViewClientCompat() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                loader.shouldInterceptRequest(request.url)

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                request.url.host != HOST

            override fun onPageFinished(view: WebView, url: String?) {
                onLoaded?.invoke()
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(m: ConsoleMessage): Boolean {
                Log.d("AuraWeb", "${m.messageLevel()} ${m.message()} @${m.sourceId()}:${m.lineNumber()}")
                return true
            }
        }
    }
}

/** Serves assets/www with the right file types (needed for JavaScript modules and fonts). */
class AppAssets(private val ctx: Context) : WebViewAssetLoader.PathHandler {
    override fun handle(path: String): WebResourceResponse? {
        val clean = path.trimStart('/').ifEmpty { "index.html" }
        if (clean.contains("..")) return null
        return try {
            val input = ctx.assets.open("www/$clean")
            val mime = when (clean.substringAfterLast('.', "").lowercase()) {
                "html" -> "text/html"
                "js", "mjs" -> "text/javascript"
                "css" -> "text/css"
                "json" -> "application/json"
                "svg" -> "image/svg+xml"
                "png" -> "image/png"
                "jpg", "jpeg" -> "image/jpeg"
                "webp" -> "image/webp"
                "ogg" -> "audio/ogg"
                "m4a" -> "audio/mp4"
                "txt" -> "text/plain"
                "woff2" -> "font/woff2"
                "ttf" -> "font/ttf"
                else -> "application/octet-stream"
            }
            val text = mime.startsWith("text/") || mime == "application/json" || mime == "image/svg+xml"
            WebResourceResponse(mime, if (text) "utf-8" else null, input).apply {
                responseHeaders = mapOf("Cache-Control" to "no-cache")
            }
        } catch (e: IOException) {
            null
        }
    }
}
