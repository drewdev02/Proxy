package org.uci.proxy.navigation

import androidx.navigation3.runtime.NavKey
import kotlin.test.Test
import kotlin.test.assertEquals

class AppCommandTest {
    @Test
    fun `the tab commands select their tab and close the detail screens`() {
        val stack = mutableListOf<NavKey>(Route.Connection, Route.ProfileList, Route.ProfileEditor("p1"))

        stack.perform(AppCommand.ShowSettings)

        assertEquals(listOf<NavKey>(Route.Connection, Route.Settings), stack)
    }

    @Test
    fun `each tab command goes to its own tab`() {
        val tabs = mapOf(
            AppCommand.ShowConnection to listOf<NavKey>(Route.Connection),
            AppCommand.ShowLogs to listOf(Route.Connection, Route.Logs),
            AppCommand.ShowProfiles to listOf(Route.Connection, Route.ProfileList),
            AppCommand.ShowSettings to listOf(Route.Connection, Route.Settings),
        )
        for ((command, expected) in tabs) {
            val stack = mutableListOf<NavKey>(Route.Connection, Route.Logs)
            stack.perform(command)
            assertEquals(expected, stack, "$command")
        }
    }

    @Test
    fun `new profile opens an empty editor on top of what is shown`() {
        val stack = mutableListOf<NavKey>(Route.Connection, Route.Logs)

        stack.perform(AppCommand.NewProfile)

        assertEquals(listOf<NavKey>(Route.Connection, Route.Logs, Route.ProfileEditor(null)), stack)
    }

    @Test
    fun `new profile twice does not open a second empty editor`() {
        val stack = mutableListOf<NavKey>(Route.Connection, Route.ProfileEditor(null))

        stack.perform(AppCommand.NewProfile)

        assertEquals(listOf<NavKey>(Route.Connection, Route.ProfileEditor(null)), stack)
    }

    @Test
    fun `back closes the top screen but never connection`() {
        val stack = mutableListOf<NavKey>(Route.Connection, Route.ProfileList, Route.ProfileEditor("p1"))

        stack.perform(AppCommand.Back)
        assertEquals(listOf<NavKey>(Route.Connection, Route.ProfileList), stack)
        stack.perform(AppCommand.Back)
        stack.perform(AppCommand.Back)
        assertEquals(listOf<NavKey>(Route.Connection), stack)
    }
}
