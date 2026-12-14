package org.uci.proxy.navigation

import androidx.navigation3.runtime.NavKey

/**
 * Órdenes que llegan de fuera de las pantallas: el menú de la app y sus atajos de teclado en el escritorio. La app las
 * recibe por [org.uci.proxy.App] y las aplica a su pila de pantallas.
 */
sealed interface AppCommand {
    data object ShowConnection : AppCommand

    data object ShowLogs : AppCommand

    data object ShowProfiles : AppCommand

    data object ShowSettings : AppCommand

    /** Abre el editor con un perfil nuevo, encima de lo que se esté viendo. */
    data object NewProfile : AppCommand

    /** Lo mismo que el botón o el gesto de atrás: cierra la pantalla de detalle o vuelve a Conexión. */
    data object Back : AppCommand
}

/** Aplica [command] a la pila de pantallas. */
internal fun MutableList<NavKey>.perform(command: AppCommand) {
    when (command) {
        AppCommand.ShowConnection -> selectTab(Route.Connection)
        AppCommand.ShowLogs -> selectTab(Route.Logs)
        AppCommand.ShowProfiles -> selectTab(Route.ProfileList)
        AppCommand.ShowSettings -> selectTab(Route.Settings)
        // Pulsar dos veces el atajo no abre dos editores vacíos.
        AppCommand.NewProfile -> if (lastOrNull() != Route.ProfileEditor(profileId = null)) add(Route.ProfileEditor(profileId = null))
        // Conexión es siempre la base: desde ella no hay a dónde volver (en el escritorio, atrás no cierra la app).
        AppCommand.Back -> if (size > 1) removeAt(lastIndex)
    }
}
