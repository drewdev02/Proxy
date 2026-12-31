package org.uci.proxy.core.ovpn

import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LoginProfileDirsTest {
    private val base = Files.createTempDirectory("perfiles")
    private val me = ProcessId(100, 1)
    private val browser = ProcessId(200, 2)
    private val alive = mutableSetOf(me)
    private val dirs = LoginProfileDirs(base, me) { it in alive }

    /** Los que dejaría otra ejecución de la app. */
    private fun other(app: ProcessId) = LoginProfileDirs(base, app) { it in alive }

    @AfterTest
    fun cleanUp() {
        base.toFile().deleteRecursively()
    }

    @Test
    fun `a new profile is only for the user and is deleted with everything inside`() {
        val dir = dirs.create()
        if ("posix" in dir.fileSystem.supportedFileAttributeViews()) {
            assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(dir)))
        }
        Files.createDirectories(dir.resolve("Default/Cache"))
        Files.writeString(dir.resolve("Default/Cache/x"), "x")

        assertTrue(dirs.delete(dir))
        assertFalse(Files.exists(dir))
        assertTrue(dirs.delete(dir), "borrarlo dos veces no es un fallo")
    }

    @Test
    fun `what a dead app left is deleted`() {
        val orphan = other(ProcessId(50, 5)).run { create().also { usedBy(it, browser) } }

        dirs.deleteOrphans()

        assertFalse(Files.exists(orphan))
    }

    @Test
    fun `what is in use is kept`() {
        val live = ProcessId(60, 6).also { alive += it }
        val ofLiveApp = other(live).create()
        val ofLiveBrowser = other(ProcessId(50, 5)).run { create().also { usedBy(it, browser) } }
        alive += browser
        val mine = dirs.create()

        dirs.deleteOrphans()

        assertTrue(listOf(ofLiveApp, ofLiveBrowser, mine).all(Files::exists))
    }

    @Test
    fun `one this app could not delete goes the next time`() {
        val left = other(me).create()

        dirs.deleteOrphans()

        assertFalse(Files.exists(left))
    }

    @Test
    fun `what is not known to be ours is kept`() {
        val unmarked = Files.createDirectory(base.resolve(LoginProfileDirs.PREFIX + "sin-dueño"))
        val garbled = Files.createDirectory(base.resolve(LoginProfileDirs.PREFIX + "raro"))
        Files.writeString(garbled.resolve(LoginProfileDirs.OWNERS), "no son números")
        val file = Files.writeString(base.resolve(LoginProfileDirs.PREFIX + "archivo"), "x")
        val unrelated = Files.createDirectory(base.resolve("otra-cosa"))

        dirs.deleteOrphans()

        assertTrue(listOf(unmarked, garbled, file, unrelated).all(Files::exists))
    }

    @Test
    fun `links are not followed`() {
        val precious = Files.createDirectory(base.resolve("de-la-persona"))
        val inside = Files.writeString(precious.resolve("foto"), "x")
        val dir = dirs.create()
        val link = base.resolve(LoginProfileDirs.PREFIX + "enlace")
        try {
            Files.createSymbolicLink(dir.resolve("enlace"), precious)
            Files.createSymbolicLink(link, precious)
        } catch (_: java.io.IOException) {
            return // Windows sin permiso para crear enlaces.
        }

        assertTrue(dirs.delete(dir))
        dirs.deleteOrphans()

        assertTrue(Files.exists(inside))
        assertTrue(Files.exists(link, LinkOption.NOFOLLOW_LINKS))
    }

    @Test
    fun `it retries while a file is locked`() {
        val dir = dirs.create()
        val locked = Files.createDirectory(dir.resolve("bloqueado"))
        // Un proceso que sigue escribiendo: el directorio nunca está vacío hasta que para.
        val writer = thread {
            val until = System.nanoTime() + 600_000_000
            var n = 0
            while (System.nanoTime() < until) runCatching { Files.writeString(locked.resolve("${n++}"), "x") }
        }

        val deleted = dirs.delete(dir)
        writer.join()

        assertTrue(deleted)
    }

    @Test
    fun `a process is told apart from another with its number`() {
        val current = ProcessId.of(ProcessHandle.current())

        assertTrue(current.isAlive())
        if (current.startedAt != 0L) assertFalse(current.copy(startedAt = current.startedAt - 60_000).isAlive())
    }
}
