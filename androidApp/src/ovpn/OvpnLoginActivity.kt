package org.uci.proxy.ovpn

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebStorage
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.android.ext.android.inject
import org.uci.proxy.i18n.AppLanguageSetting

/** Enseña la web de un [WebViewLoginBrowser] en curso. No guarda nada: si ya no hay ninguno, se cierra. */
class OvpnLoginActivity : ComponentActivity() {
    // Punto de entrada que crea el sistema: aquí sí se obtienen las dependencias de Koin directamente.
    private val login: AndroidOvpnLogin by inject()
    private val language: AppLanguageSetting by inject()

    private var browser: WebViewLoginBrowser? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        // Aquí se escribe la contraseña de la cuenta: ni capturas ni miniatura en las apps recientes.
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)

        val current = login.browser(intent.getStringExtra(EXTRA_LOGIN))
        if (current == null) {
            // El proceso murió a mitad y Android rehízo la pantalla: quien esperaba el resultado ya no existe.
            val cookies = CookieManager.getInstance()
            cookies.removeAllCookies { cookies.flush() }
            WebStorage.getInstance().deleteAllData()
            finish()
            return
        }
        browser = current
        onBackPressedDispatcher.addCallback(this) { current.cancel() }
        lifecycleScope.launch {
            current.pageState.first { it.closed }
            finish()
        }
        setContent {
            OvpnLoginScreen(
                state = current.pageState,
                language = language.composeOverride,
                onClose = current::cancel,
                onAttach = { frame -> current.attach(this, frame) },
                onDetach = current::detach,
            )
        }
    }

    override fun onDestroy() {
        // Solo si se va para siempre (quitada de recientes, por ejemplo); al girar se vuelve a crear.
        if (isFinishing) browser?.cancel()
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_LOGIN = "login"

        /** [id] es [WebViewLoginBrowser.id]: solo dice qué inicio de sesión enseñar. */
        fun intent(context: Context, id: String): Intent = Intent(context, OvpnLoginActivity::class.java).putExtra(EXTRA_LOGIN, id)
    }
}
