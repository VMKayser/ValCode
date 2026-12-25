package dev.valcode.ide.ui.workbench

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import dev.valcode.ide.bridge.CoreExtensionCall
import dev.valcode.ide.bridge.CoreExtensionHost
import dev.valcode.ide.bridge.CoreWebviewEvent
import dev.valcode.ide.extensions.WebviewPages
import dev.valcode.ide.l10n.t
import dev.valcode.ide.theme.ValCodeTheme
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.UUID

/**
 * Los WebView de las páginas que dibujan las extensiones. Solo se ven a sí mismos: lo que piden lo
 * contesta el núcleo, y lo que no es de Internet ni suyo no existe. Se usa desde el hilo principal.
 */
class WebviewViews(private val core: CoreExtensionHost, private val actions: Actions) : WebviewPages {
    interface Actions {
        fun openLink(uri: String)
        fun run(call: CoreExtensionCall)
    }

    private val pages = HashMap<Long, Page>()
    private val main = Handler(Looper.getMainLooper())

    private fun page(id: Long) = pages.getOrPut(id) { Page(id) }

    override fun reload(id: Long) = page(id).load()

    override fun send(id: Long, json: String) = page(id).run {
        pending += json
        sendPending()
    }

    override fun forget(id: Long) {
        pages.remove(id)?.close()
    }

    /** La app no se ve. Los relojes de las páginas se paran todos a la vez. */
    fun pause() = views().onEach { it.onPause() }.firstOrNull()?.pauseTimers()

    fun resume() = views().onEach { it.onResume() }.firstOrNull()?.resumeTimers()

    private fun views() = pages.values.mapNotNull { it.view }

    fun close() {
        pages.values.forEach { it.close() }
        pages.clear()
    }

    /** Por qué no se puede enseñar, si no se puede. */
    internal fun problem(id: Long): WebviewProblem? = page(id).problem

    internal fun retry(id: Long) {
        page(id).problem = null
    }

    /** La pone en [place]; si estaba en otro sitio, viene con todo lo suyo. */
    internal fun show(id: Long, place: FrameLayout, isDark: Boolean) {
        val page = page(id)
        val view = page.view ?: page.open(place.context, isDark) ?: return
        (view.parent as? ViewGroup)?.removeView(view)
        place.addView(view, FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
    }

    internal fun hide(id: Long, place: FrameLayout) {
        val page = pages[id] ?: return
        val view = page.view?.takeIf { it.parent === place } ?: return
        place.removeView(view)
        // Si solo cambió de panel, ahora mismo la ponen en el otro.
        if (!page.keepsContext) main.post { if (view.parent == null && page.view === view) page.close() }
    }

    internal fun paint(id: Long, look: Any, isDark: Boolean, background: Int) {
        val page = page(id)
        page.view?.setBackgroundColor(background)
        page.useScheme(isDark)
        val before = page.look
        page.look = look
        if (before != null && before != look) page.repaint()
    }

    internal fun focus(id: Long) {
        page(id).view?.requestFocus()
    }

    private inner class Page(val id: Long) {
        var view: WebView? = null
        var keepsContext = false
        var look: Any? = null
        var problem by mutableStateOf<WebviewProblem?>(null)
        val pending = ArrayDeque<String>()
        private var isReady = false
        private var isDark = false

        /** Solo la sabe la página de ahora: ni la de antes ni lo que esta lleve dentro de otras webs. */
        @Volatile
        private var key = ""

        @SuppressLint("SetJavaScriptEnabled")
        fun open(context: Context, isDark: Boolean): WebView? {
            // Se puede quitar o desactivar en los ajustes de Android.
            val opened = runCatching { WebView(ContextThemeWrapper(context, schemeOf(isDark))) }.getOrNull()
            problem = WebviewProblem.NO_WEBVIEW.takeIf { opened == null }
            if (opened == null) return null
            opened.settings.apply {
                allowFileAccess = false
                allowContentAccess = false
                cacheMode = WebSettings.LOAD_NO_CACHE
                domStorageEnabled = true
                setSupportZoom(true)
                builtInZoomControls = true
                displayZoomControls = false
            }
            opened.webViewClient = Client()
            opened.addJavascriptInterface(Bridge(), "valcodeBridge")
            view = opened
            this.isDark = isDark
            // Se pudieron parar cuando había otra.
            opened.resumeTimers()
            load()
            return opened
        }

        fun load() {
            val view = view ?: return
            val frame = core.webviewFrame(id) ?: return
            key = UUID.randomUUID().toString()
            isReady = false
            keepsContext = frame.keepsContext
            view.settings.javaScriptEnabled = frame.hasScripts
            view.loadUrl(frame.url)
        }

        /** Lo que las páginas ven en `prefers-color-scheme`: WebView lo toma del tema de su contexto. */
        fun useScheme(isDark: Boolean) {
            val view = view ?: return
            if (this.isDark == isDark) return
            this.isDark = isDark
            view.context.setTheme(schemeOf(isDark))
            view.dispatchConfigurationChanged(view.resources.configuration)
        }

        fun repaint() {
            val view = view ?: return
            if (view.settings.javaScriptEnabled) view.evaluateJavascript(core.webviewLookScript(), null) else load()
        }

        fun sendPending() {
            val view = view ?: return
            while (isReady && pending.isNotEmpty()) {
                val message = JSONObject.quote(pending.removeFirst())
                view.evaluateJavascript("dispatchEvent(new MessageEvent('message', { data: JSON.parse($message), origin }))", null)
            }
        }

        fun close() {
            val closing = view ?: return
            view = null
            key = ""
            isReady = false
            pending.clear()
            (closing.parent as? ViewGroup)?.removeView(closing)
            closing.destroy()
        }

        /** Lo que la página puede pedirle a ValCode. Se llama en un hilo de WebView. */
        private inner class Bridge {
            @JavascriptInterface
            fun post(from: String?, what: String?, json: String?) {
                if (from.isNullOrEmpty() || from != key || json == null) return
                when (what) {
                    "message" -> core.webviewEvent(id, CoreWebviewEvent.Message(json))
                    "state" -> core.webviewEvent(id, CoreWebviewEvent.State(json))
                    "ready" -> main.post {
                        if (from != key) return@post
                        isReady = true
                        sendPending()
                    }
                }
            }
        }

        private inner class Client : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val host = request.url.host.orEmpty()
                if (LOCAL_HOSTS.none(host::endsWith)) return null
                val answer = runCatching { core.webviewAnswer(id, request.url.toString(), if (request.isForMainFrame) key else "") }.getOrNull()
                // Lo suyo está en otra dirección, y así puede leerlo también con `fetch`.
                val headers = mapOf("Access-Control-Allow-Origin" to "*", "Cache-Control" to "no-store")
                if (answer == null) return WebResourceResponse("text/plain", "utf-8", 404, "Not Found", headers, ByteArrayInputStream(ByteArray(0)))
                val isText = answer.mime.startsWith("text/") || answer.mime.endsWith("json") || answer.mime.endsWith("xml")
                return WebResourceResponse(answer.mime, "utf-8".takeIf { isText }, 200, "OK", headers, ByteArrayInputStream(answer.bytes))
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame) return !canEmbed(request.url)
                // La página no se va a ningún sitio, y un enlace solo se abre si alguien lo pulsó.
                if (request.hasGesture()) open(request.url)
                return true
            }

            /** Lo que puede llevar dentro, si su `Content-Security-Policy` lo deja: también un servidor de Termux. */
            private fun canEmbed(link: Uri) = link.scheme in setOf("https", "data", "blob") || link.scheme == "http" && link.host in setOf("localhost", "127.0.0.1")

            private fun open(link: Uri) {
                if (link.scheme == "command") core.webviewCommand(id, link.toString())?.let(actions::run) else actions.openLink(link.toString())
            }

            /** Sin esto, si se cae la página se cae ValCode. */
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (view === this@Page.view) {
                    close()
                    problem = WebviewProblem.CRASHED
                }
                return true
            }
        }
    }

    private companion object {
        val LOCAL_HOSTS = listOf(".valcode.invalid", ".vscode-cdn.net")

        fun schemeOf(isDark: Boolean) = if (isDark) android.R.style.Theme_DeviceDefault_NoActionBar else android.R.style.Theme_DeviceDefault_Light_NoActionBar
    }
}

internal enum class WebviewProblem { NO_WEBVIEW, CRASHED }

/** El sitio de una página, que avisa cuando la tocan. */
private class WebviewPlace(context: Context) : FrameLayout(context) {
    var onTouch: () -> Unit = {}

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) onTouch()
        return false
    }
}

/** Lo que una extensión dibuja con una página web. */
@Composable
internal fun WebviewPage(
    id: Long,
    state: WorkbenchUiState,
    views: WebviewViews,
    touch: Boolean,
    background: Color,
    /** Tiene que recibir el foco. */
    isFocused: Boolean = false,
    onTouch: () -> Unit = {},
) {
    val colors = ValCodeTheme.colors
    val problem = views.problem(id)
    if (problem != null) {
        val why = when (problem) {
            WebviewProblem.NO_WEBVIEW -> t("No se puede enseñar esta página: hace falta «Android System WebView».")
            WebviewProblem.CRASHED -> t("La página dejó de funcionar.")
        }
        Column(
            Modifier.fillMaxSize().background(background).padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(why, color = colors.editorFg, fontSize = 13.sp)
            SmallButton(t("Reintentar"), touch) { views.retry(id) }
        }
        return
    }
    AndroidView(
        factory = { context -> WebviewPlace(context).also { views.show(id, it, colors.isDark) } },
        update = { place ->
            place.onTouch = onTouch
            views.paint(id, state.theme to state.settings.fontSize, colors.isDark, background.toArgb())
        },
        onRelease = { place -> views.hide(id, place) },
        modifier = Modifier.fillMaxSize().clipToBounds(),
    )
    LaunchedEffect(isFocused) { if (isFocused) views.focus(id) }
}
