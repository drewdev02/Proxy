package org.uci.proxy.ovpn

import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.flow.StateFlow
import org.jetbrains.compose.resources.stringResource
import org.uci.proxy.i18n.AppLanguage
import org.uci.proxy.i18n.AppLanguageEnvironment
import org.uci.proxy.resources.*
import org.uci.proxy.resources.Res
import org.uci.proxy.theme.ProxyUciTheme
import org.uci.proxy.ui.components.UciIconButton
import org.uci.proxy.ui.components.UciTopBar
import org.uci.proxy.ui.icons.UciIcons

/** La web con su barra: el dominio en el que se está de verdad, cuánto lleva cargado y cómo salir. */
@Composable
fun OvpnLoginScreen(
    state: StateFlow<LoginPageState>,
    language: StateFlow<AppLanguage>,
    onClose: () -> Unit,
    onAttach: (ViewGroup) -> Unit,
    onDetach: (ViewGroup) -> Unit,
) {
    val page by state.collectAsState()
    val current by language.collectAsState()
    ProxyUciTheme {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            // Con el teclado abierto la web se encoge y el campo que se escribe sigue a la vista.
            Column(Modifier.safeDrawingPadding()) {
                AppLanguageEnvironment(current) {
                    UciTopBar(stringResource(Res.string.login_title), subtitle = page.host) {
                        UciIconButton(UciIcons.Close, stringResource(Res.string.login_close), onClose, bordered = false)
                    }
                }
                Box(Modifier.fillMaxWidth().height(2.dp)) {
                    page.progress?.let { LinearProgressIndicator(progress = { it }, Modifier.fillMaxWidth()) }
                }
                AndroidView(
                    factory = { context -> FrameLayout(context).also(onAttach) },
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    onRelease = onDetach,
                )
            }
        }
    }
}
