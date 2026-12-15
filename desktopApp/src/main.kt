package org.uci.proxy

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.SystemFont
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.application
import androidx.compose.ui.window.isTraySupported
import androidx.compose.ui.window.rememberWindowState
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.debounce
import org.uci.proxy.connection.TunnelShortcuts
import org.uci.proxy.core.port.KeyValueStore
import org.uci.proxy.desktop.EngineArguments
import org.uci.proxy.core.platform.JvmPlatformInfo
import org.uci.proxy.core.platform.JvmAppDirectories
import org.uci.proxy.di.initKoin
import org.uci.proxy.i18n.AppLanguageEnvironment
import org.uci.proxy.i18n.AppLanguageSetting
import org.uci.proxy.navigation.AppCommand
import org.uci.proxy.navigation.SidebarSettings
import org.uci.proxy.navigation.SidebarMode
import org.jetbrains.compose.resources.stringResource
import org.uci.proxy.resources.Res
import org.uci.proxy.resources.ui_sidebar_hide
import org.uci.proxy.resources.ui_sidebar_show
import androidx.compose.ui.unit.dp
import java.awt.EventQueue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import java.awt.Dimension
import java.nio.file.Files
import kotlin.io.path.Path
import kotlin.system.exitProcess
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay

private val WINDOW_SAVE_DELAY = 500.milliseconds
private val TEST_NOTIFICATION_DELAY = 3.seconds

private fun androidx.compose.ui.input.key.KeyEvent.modifiers() =
    Modifiers(ctrl = isCtrlPressed, alt = isAltPressed, shift = isShiftPressed, meta = isMetaPressed)

/**
 * En macOS, la letra del sistema (SF), la de Finder y Ajustes del Sistema. No se puede pedir por su nombre («SF Pro» no
 * existe para las apps): se pide como `.AppleSystemUIFont`. En Windows se queda Inter, la letra de la app.
 */
@OptIn(ExperimentalTextApi::class)
private val systemUiFont: FontFamily? = if (isMac) {
    FontFamily(
        listOf(FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold, FontWeight.Bold).map { SystemFont(".AppleSystemUIFont", it) },
    )
} else {
    null
}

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

    TestState.configure(args.toList())
    // Windows: la identidad de ProxyUCI, antes de crear ninguna ventana (ver WindowsAppIdentity).
    WindowsAppIdentity.apply()?.let { TestState.record("aumid", it) }

    // Una sola instancia: si ya hay una, se le pide que se muestre y esta sale antes de abrir nada. Las pruebas con
    // --ready-file no la usan, para no chocar con una app abierta en el mismo equipo.
    val showRequests = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
    val platformInfo = JvmPlatformInfo.fromSystemProperties()
    val instance = SingleInstance(JvmAppDirectories.fromSystem(platformInfo).dataDir)
    if (readyFile == null && !instance.acquire { showRequests.tryEmit(Unit) }) exitProcess(0)

    prepareSystemAppearance()
    val koin = initKoin {
        modules(desktopAppModule(platformInfo))
    }.koin
    val bounds = SavedWindowBounds(koin.get<KeyValueStore>())
    val tunnel = koin.get<TunnelShortcuts>()
    val language = koin.get<AppLanguageSetting>()
    val sidebarSettings = koin.get<SidebarSettings>()
    val notices = koin.get<DesktopNotices>()
    val filePicker = AwtFilePicker(koin.get())
    val developerMode = System.getenv("PROXYUCI_DEV") == "1"
    // macOS pide el permiso de notificaciones la primera vez que se abre la app empaquetada.
    val macNotifications = if (isMac) MacNotifications().also { it.start() } else null
    // Del menú y de los atajos a la navegación de la app.
    val commands = MutableSharedFlow<AppCommand>(extraBufferCapacity = 8)

    application {
        // Cerrar la ventana no cierra la app: el túnel sigue activo y se vuelve a abrir desde el icono de la barra de menús
        // (o de la bandeja de Windows) y, en macOS, desde el Dock, como en las demás apps de VPN. Se sale con «Salir» del
        // icono o con ⌘Q. Sin icono (un Windows sin bandeja) no habría dónde volver a abrirla: entonces cerrar sale.
        val hasTray = remember { isTraySupported }
        val keepsRunning = isMac || hasTray
        var windowVisible by remember { mutableStateOf(true) }
        // Cada «abrir» la trae delante, aunque ya estuviera visible detrás de otra app.
        var frontRequests by remember { mutableIntStateOf(0) }
        val openWindow: () -> Unit = {
            windowVisible = true
            frontRequests++
        }
        val showSettings: () -> Unit = {
            openWindow()
            commands.tryEmit(AppCommand.ShowSettings)
        }
        val closeWindow: () -> Unit = {
            if (keepsRunning) {
                windowVisible = false
            } else {
                exitApplication()
            }
        }
        // Lo que hace un atajo de teclado de Windows; true si era uno.
        val run: (ShortcutAction?) -> Boolean = { action ->
            when (action) {
                is ShortcutAction.Send -> commands.tryEmit(action.command)
                ShortcutAction.CloseWindow -> closeWindow()
                null -> Unit
            }
            action != null
        }
        // Otra instancia pidió mostrarse: se abre esta ventana y se trae delante.
        LaunchedEffect(Unit) {
            showRequests.collect {
                TestState.record("mostrar", "otra instancia")
                openWindow()
            }
        }
        remember {
            if (isMac) installMacAppHandlers(onPreferences = { showSettings() }, onReopen = { openWindow() })
        }
        val windowState = rememberWindowState(position = bounds.position, size = bounds.size)
        // Los menús leen sus textos fuera de App: hay que darles también el idioma elegido en Ajustes.
        val chosenLanguage by language.composeOverride.collectAsState()

        // Solo para pruebas: una notificación por el mismo camino que las de verdad, para que el CI compruebe a quién se la
        // atribuye el sistema.
        if (hasTray && TestState.notify) {
            LaunchedEffect(Unit) {
                delay(TEST_NOTIFICATION_DELAY)
                notices.post(DesktopNotice("ProxyUCI", "Notificación de prueba del CI."))
                TestState.record("notificacion", "enviada")
            }
        }
        if (hasTray) {
            AppLanguageEnvironment(chosenLanguage) {
                ProxyTray(tunnel = tunnel, notices = notices, macNotifications = macNotifications, developerMode = developerMode, onOpen = openWindow, onSettings = showSettings, onQuit = ::exitApplication)
            }
        }

        Window(
            onCloseRequest = closeWindow,
            visible = windowVisible,
            state = windowState,
            title = "ProxyUCI",
            // En Windows no hay barra de menús: los atajos (DesktopShortcuts.kt) se atienden aquí. Los de Ctrl y Alt, antes
            // que nadie; Esc, solo si nada de la pantalla lo usó (un campo, un menú o una alerta lo atienden primero).
            onPreviewKeyEvent = { event -> !isMac && event.type == KeyEventType.KeyDown && run(DesktopShortcuts.commandFor(event.key, event.modifiers())) },
            onKeyEvent = { event -> !isMac && event.type == KeyEventType.KeyDown && run(DesktopShortcuts.escape(event.key, event.modifiers())) },
        ) {
            var titleBarInset by remember {
                applyWindowIcon(window)
                window.minimumSize = Dimension(SavedWindowBounds.MIN_WIDTH, SavedWindowBounds.MIN_HEIGHT)
                mutableStateOf(blendTitleBar(window))
            }
            // macOS: el botón de la barra lateral, nativo, en la barra de título (ver MacToolbar.kt). Hasta que está
            // puesto, y si no se pudo poner, la app dibuja el suyo dentro de la barra lateral.
            var nativeSidebarToggle by remember { mutableStateOf(false) }
            if (isMac) {
                AppLanguageEnvironment(chosenLanguage) {
                    val sidebar by sidebarSettings.sidebar.collectAsState()
                    val toggleLabel = stringResource(
                        if (sidebar.mode == SidebarMode.HIDDEN) Res.string.ui_sidebar_show else Res.string.ui_sidebar_hide,
                    )
                    val toolbar = remember { MacSidebarToolbar(onToggle = { commands.tryEmit(AppCommand.ToggleSidebar) }) }
                    LaunchedEffect(Unit) {
                        toolbar.install(window.title, toggleLabel) { height ->
                            // Llega desde el hilo de AppKit: el estado de Compose se cambia en el de la interfaz.
                            EventQueue.invokeLater {
                                titleBarInset = height.toFloat().dp
                                nativeSidebarToggle = true
                            }
                        }
                    }
                    LaunchedEffect(toggleLabel) { toolbar.update(toggleLabel) }
                    MacMenuBar(
                        send = { commands.tryEmit(it) },
                        tunnel = tunnel,
                        sidebar = sidebar,
                        onCloseWindow = closeWindow,
                        onMinimize = { windowState.isMinimized = true },
                    )
                }
            }
            // Windows: el estado del túnel como un punto sobre el botón de la barra de tareas.
            if (!isMac) {
                val tunnelState by tunnel.state.collectAsState()
                val reportBadge = { status: TrayStatus, applied: Boolean ->
                    TestState.record(
                        "insignia",
                        when {
                            !TaskbarBadge.supported -> "no admitida"
                            applied -> status.name
                            else -> "${status.name} (sin botón todavía)"
                        },
                    )
                }
                DisposableEffect(window) {
                    val detach = TaskbarBadge.attach(window, reportBadge)
                    onDispose { detach() }
                }
                LaunchedEffect(tunnelState) {
                    val status = TestState.badge ?: TrayStatus.of(tunnelState)
                    reportBadge(status, TaskbarBadge.show(window, status))
                }
            }
            // Al abrirla (icono, Dock, «Ajustes…») se trae delante, aunque estuviera minimizada u otra app tuviera el foco.
            LaunchedEffect(windowVisible, frontRequests) {
                if (windowVisible) {
                    windowState.isMinimized = false
                    window.toFront()
                    bringAppToFront()
                }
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
                filePicker = filePicker,
                developerMode = developerMode,
                titleBarInset = titleBarInset,
                commands = commands,
                desktop = true,
                uiFont = systemUiFont,
                nativeSidebarToggle = nativeSidebarToggle,
                appIcon = remember { appIconPainter() },
                onScreenChange = if (TestState.enabled) ({ TestState.record("pantalla", it) }) else null,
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
