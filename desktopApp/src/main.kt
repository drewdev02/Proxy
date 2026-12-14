package org.uci.proxy

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.debounce
import org.uci.proxy.connection.TunnelShortcuts
import org.uci.proxy.core.port.KeyValueStore
import org.uci.proxy.desktop.EngineArguments
import org.uci.proxy.core.platform.JvmPlatformInfo
import org.uci.proxy.di.initKoin
import org.uci.proxy.i18n.AppLanguageEnvironment
import org.uci.proxy.i18n.AppLanguageSetting
import org.uci.proxy.navigation.AppCommand
import java.awt.Dimension
import java.nio.file.Files
import kotlin.io.path.Path
import kotlin.system.exitProcess
import kotlin.time.Duration.Companion.milliseconds

private val WINDOW_SAVE_DELAY = 500.milliseconds

@OptIn(FlowPreview::class)
fun main(args: Array<String>) {
    EngineArguments.value(args.toList(), EngineArguments.SELF_TEST)?.let { reportFile ->
        runSelfTest(reportFile)
        exitProcess(0)
    }

    // El mismo programa hace de motor cuando la ventana lo relanza con privilegios.
    if (EngineArguments.ENGINE in args) {
        runEngine(args.toList())
        exitProcess(0)
    }

    val readyFile = EngineArguments.value(args.toList(), EngineArguments.READY_FILE)
    if (readyFile != null) reportUncaughtErrorsTo("$readyFile.error")

    prepareSystemAppearance()
    val koin = initKoin {
        modules(desktopAppModule(JvmPlatformInfo.fromSystemProperties()))
    }.koin
    val bounds = SavedWindowBounds(koin.get<KeyValueStore>())
    val tunnel = koin.get<TunnelShortcuts>()
    val language = koin.get<AppLanguageSetting>()
    // Del menú y de los atajos a la navegación de la app.
    val commands = MutableSharedFlow<AppCommand>(extraBufferCapacity = 8)

    application {
        // En macOS cerrar la ventana no cierra la app: el túnel sigue activo y el icono del Dock la vuelve a abrir, como
        // en las demás apps de VPN. Se sale con ⌘Q. En Windows aún no hay dónde volver a abrirla, así que cerrar sale.
        var windowVisible by remember { mutableStateOf(true) }
        val closeWindow: () -> Unit = {
            if (isMac) {
                windowVisible = false
            } else {
                exitApplication()
            }
        }
        remember {
            if (isMac) {
                installMacAppHandlers(
                    onPreferences = {
                        windowVisible = true
                        commands.tryEmit(AppCommand.ShowSettings)
                    },
                    onReopen = { windowVisible = true },
                )
            }
        }
        val windowState = rememberWindowState(position = bounds.position, size = bounds.size)

        Window(onCloseRequest = closeWindow, visible = windowVisible, state = windowState, title = "ProxyUCI") {
            val titleBarInset = remember {
                applyWindowIcon(window)
                window.minimumSize = Dimension(SavedWindowBounds.MIN_WIDTH, SavedWindowBounds.MIN_HEIGHT)
                blendTitleBar(window)
            }
            if (isMac) {
                // El menú lee los textos fuera de App: hay que darle también el idioma elegido en Ajustes.
                val chosen by language.composeOverride.collectAsState()
                AppLanguageEnvironment(chosen) {
                    MacMenuBar(
                        send = { commands.tryEmit(it) },
                        tunnel = tunnel,
                        onCloseWindow = closeWindow,
                        onMinimize = { windowState.isMinimized = true },
                    )
                }
            }
            // Al volver a abrirla (Dock, «Ajustes…») se trae delante, aunque otra app tuviera el foco.
            LaunchedEffect(windowVisible) {
                if (windowVisible) window.toFront()
            }
            // Se guarda al moverla o cambiarla de tamaño, con un respiro para no escribir en cada píxel del arrastre.
            LaunchedEffect(windowState) {
                snapshotFlow { windowState.position to windowState.size }
                    .debounce(WINDOW_SAVE_DELAY)
                    .collect { (position, size) ->
                        if (windowState.placement == WindowPlacement.Floating) bounds.save(position, size)
                    }
            }
            App(
                filePicker = AwtFilePicker(),
                developerMode = System.getenv("PROXYUCI_DEV") == "1",
                titleBarInset = titleBarInset,
                commands = commands,
            )
            // Solo para pruebas: avisa de que la ventana ya se compuso y sale. Un ejecutor de CI no tiene un
            // escritorio interactivo del que leer el título de la ventana, así que lo dice la propia app.
            if (readyFile != null) {
                LaunchedEffect(Unit) {
                    Files.writeString(Path(readyFile), "listo")
                    exitApplication()
                }
            }
        }
    }
}

/** Sin consola, un error en el hilo de la interfaz no deja rastro: se escribe en [path] para poder diagnosticarlo. */
private fun reportUncaughtErrorsTo(path: String) {
    Thread.setDefaultUncaughtExceptionHandler { thread, error ->
        Files.writeString(
            Path(path),
            "Error no capturado en ${thread.name}\n${error.stackTraceToString()}\n",
            java.nio.file.StandardOpenOption.CREATE,
            java.nio.file.StandardOpenOption.APPEND,
        )
    }
}
