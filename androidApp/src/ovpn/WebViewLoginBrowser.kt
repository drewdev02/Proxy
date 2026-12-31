package org.uci.proxy.ovpn

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.MutableContextWrapper
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.HttpAuthHandler
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebViewDatabase
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebStorageCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.uci.proxy.core.ovpn.LoginBrowser
import org.uci.proxy.core.port.OvpnLoginResult
import org.uci.proxy.core.vpn.tailscale.LocalConnectProxy
import java.util.UUID
import java.util.concurrent.Executor
import kotlin.time.Duration.Companion.seconds

/** Lo que enseña la pantalla. [progress] es null cuando no se está cargando nada. */
data class LoginPageState(val host: String = "", val progress: Float? = 0f, val closed: Boolean = false)

/**
 * El WebView de un inicio de sesión. Vive lo que dura el inicio y no lo que dura la Activity, que se conecta con [attach]:
 * al girar el teléfono o ir a otra app, la página sigue como estaba.
 */
class WebViewLoginBrowser(
    private val app: Context,
    loginUrl: String,
    private val main: CoroutineDispatcher,
    private val background: CoroutineDispatcher,
) : LoginBrowser {
    /** Con el que la Activity encuentra su inicio de sesión; nuevo en cada uno, también tras morir el proceso. */
    val id: String = UUID.randomUUID().toString()

    private val site = siteOf(Uri.parse(loginUrl).host.orEmpty())
    private val state = MutableStateFlow(LoginPageState(host = Uri.parse(loginUrl).host.orEmpty()))
    val pageState: StateFlow<LoginPageState> = state.asStateFlow()
    private val pages = MutableStateFlow(0)
    override val page: StateFlow<Int> = pages.asStateFlow()

    private val shown = CompletableDeferred<Unit>()
    private val end = CompletableDeferred<OvpnLoginResult>()

    // Todo lo de abajo, solo en el hilo principal.
    private val wrapper = MutableContextWrapper(app)
    private var webView: WebView? = null
    private var proxyAuth: Pair<String, String>? = null

    /** Si ya se vio alguna página: a partir de ahí un fallo de carga se enseña en la web y no termina el inicio. */
    private var loaded = false
    private var failed = false

    override val canUseProxy: Boolean get() = WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)

    override suspend fun clear() {
        val direct = Executor(Runnable::run)
        withContext(main) {
            withTimeout(CLEAR_TIMEOUT) {
                WebViewDatabase.getInstance(app).clearHttpAuthUsernamePassword()
                WebStorage.getInstance().deleteAllData()
                // Los WebView recientes borran además la caché, IndexedDB y los service workers.
                if (WebViewFeature.isFeatureSupported(WebViewFeature.DELETE_BROWSING_DATA)) {
                    val deleted = CompletableDeferred<Unit>()
                    WebStorageCompat.deleteBrowsingData(WebStorage.getInstance(), direct) { deleted.complete(Unit) }
                    deleted.await()
                }
                val removed = CompletableDeferred<Unit>()
                CookieManager.getInstance().removeAllCookies { removed.complete(Unit) }
                removed.await()
            }
        }
        // Escribe en disco: si no, las cookies borradas podrían seguir en el archivo.
        withContext(background) { CookieManager.getInstance().flush() }
    }

    override suspend fun useProxy(proxy: LocalConnectProxy) = withContext(main) {
        val userInfo = Uri.parse(proxy.url).userInfo.orEmpty()
        proxyAuth = userInfo.substringBefore(':') to userInfo.substringAfter(':')
        val config = ProxyConfig.Builder()
            // Sin `addDirect`: si el proxy falla, falla la carga.
            .addProxyRule("http://$LOOPBACK:${proxy.port}")
            .removeImplicitRules()
            .build()
        // Hasta que avisa, las conexiones pueden no usarlo.
        withTimeout(PROXY_TIMEOUT) {
            val applied = CompletableDeferred<Unit>()
            ProxyController.getInstance().setProxyOverride(config, Runnable::run) { applied.complete(Unit) }
            applied.await()
        }
    }

    override suspend fun stopUsingProxy() = withContext(main) {
        proxyAuth = null
        withTimeout(PROXY_TIMEOUT) {
            val cleared = CompletableDeferred<Unit>()
            ProxyController.getInstance().clearProxyOverride(Runnable::run) { cleared.complete(Unit) }
            cleared.await()
        }
    }

    override suspend fun open(url: String) = withContext(main) {
        val view = createWebView()
        webView = view
        // La caché es de la app entera, pero solo se borra desde un WebView.
        view.clearCache(true)
        app.startActivity(OvpnLoginActivity.intent(app, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        // Android no deja abrir pantallas desde segundo plano, y no avisa.
        val answered = withTimeoutOrNull(SHOW_TIMEOUT) {
            select {
                shown.onAwait { }
                end.onAwait { }
            }
        }
        if (answered == null) end.complete(OvpnLoginResult.Failed("No se pudo abrir la pantalla del inicio de sesión"))
        if (!end.isCompleted) view.loadUrl(url)
    }

    override suspend fun close() = withContext(main) {
        state.update { it.copy(closed = true) }
        end.complete(OvpnLoginResult.Cancelled)
        webView?.let { view ->
            webView = null
            view.stopLoading()
            view.clearHistory()
            view.clearFormData()
            view.clearCache(true)
            destroy(view)
        }
        wrapper.baseContext = app
    }

    override suspend fun awaitEnd(): OvpnLoginResult = end.await()

    override suspend fun cookies(url: String): String? = CookieManager.getInstance().getCookie(url)

    /** La persona cerró la pantalla. */
    fun cancel() {
        end.complete(OvpnLoginResult.Cancelled)
    }

    /** Enseña la web dentro de [frame], de la pantalla [activity]. */
    fun attach(activity: Context, frame: ViewGroup) {
        val view = webView ?: return
        // Los menús desplegables y el teclado necesitan la Activity en pantalla.
        wrapper.baseContext = activity
        (view.parent as? ViewGroup)?.removeView(view)
        frame.addView(view, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        shown.complete(Unit)
    }

    /** [frame] se va, quizá para volver en otra Activity. */
    fun detach(frame: ViewGroup) {
        if (webView?.parent !== frame) return
        frame.removeAllViews()
        wrapper.baseContext = app
    }

    private fun destroy(view: WebView) {
        (view.parent as? ViewGroup)?.removeView(view)
        view.destroy()
    }

    // La web de inicio de sesión no funciona sin JavaScript. No se inyecta ninguno ni se le da acceso a la app.
    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebView(): WebView {
        WebView.setWebContentsDebuggingEnabled(app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0)
        return WebView(wrapper).apply {
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                setGeolocationEnabled(false)
            }
            webViewClient = Client()
            webChromeClient = object : WebChromeClient() {
                override fun onProgressChanged(view: WebView, newProgress: Int) =
                    state.update { it.copy(progress = if (newProgress < 100) newProgress / 100f else null) }
            }
        }
    }

    private fun changed(url: String?) {
        state.update { it.copy(host = Uri.parse(url.orEmpty()).host ?: it.host) }
        pages.update { it + 1 }
    }

    /** Si la primera página no carga, el inicio termina; [detail] no lleva direcciones. */
    private fun cannotLoad(detail: String) {
        failed = true
        if (!loaded) end.complete(OvpnLoginResult.Failed("No cargó la web: $detail"))
    }

    private fun isOwn(url: Uri): Boolean {
        val host = url.host ?: return false
        return url.scheme == "https" && (host == site || host.endsWith(".$site"))
    }

    private fun openOutside(url: Uri) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, url).addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            app.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            // Sin navegador no hay dónde abrirla; dentro no se abre.
        }
    }

    private inner class Client : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val url = request.url
            // Los iframes no se tocan: el CAPTCHA es uno. El contenido sin cifrar ya lo impide `mixedContentMode`.
            if (!request.isForMainFrame || isOwn(url)) return false
            if (url.scheme == "https") openOutside(url)
            return true
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            failed = false
            // Un formulario enviado a otro dominio no pasa por shouldOverrideUrlLoading.
            if (isOwn(Uri.parse(url))) changed(url) else view.stopLoading()
        }

        override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) = changed(url)

        override fun onPageFinished(view: WebView, url: String) {
            if (!failed) loaded = true
            changed(url)
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame) cannotLoad("${error.errorCode} ${error.description}")
        }

        // No es super: además de cancelar, hay que terminar si era la propia página.
        @SuppressLint("WebViewClientOnReceivedSslError")
        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
            handler.cancel()
            if (Uri.parse(error.url).host == state.value.host) cannotLoad("certificado no válido (${error.primaryError})")
        }

        /** Solo se contesta al proxy local, que pide su token; a una web, nunca. */
        override fun onReceivedHttpAuthRequest(view: WebView, handler: HttpAuthHandler, host: String, realm: String) {
            val auth = proxyAuth
            if (auth != null && host == LOOPBACK && realm == PROXY_REALM) handler.proceed(auth.first, auth.second) else handler.cancel()
        }

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            // Sin atenderlo, Android mataría la app entera, con el túnel dentro.
            if (webView === view) webView = null
            destroy(view)
            end.complete(OvpnLoginResult.Failed("El WebView dejó de funcionar"))
            return true
        }
    }

    private companion object {
        const val LOOPBACK = "127.0.0.1"

        /** El que anuncia [LocalConnectProxy] en su 407. */
        const val PROXY_REALM = "tsbridge"
        val CLEAR_TIMEOUT = 10.seconds
        val PROXY_TIMEOUT = 5.seconds
        val SHOW_TIMEOUT = 10.seconds

        /** El dominio del servicio: `account.protonvpn.com` → `protonvpn.com`. Vale mientras el login esté en un subdominio. */
        fun siteOf(host: String) = if (host.count { it == '.' } >= 2) host.substringAfter('.') else host
    }
}
