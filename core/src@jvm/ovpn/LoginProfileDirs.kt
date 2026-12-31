package org.uci.proxy.core.ovpn

import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.ConcurrentHashMap

/** Un proceso, sin confundirlo con otro que herede su número: [startedAt] son milisegundos, o 0 si no se sabe. */
internal data class ProcessId(val pid: Long, val startedAt: Long) {
    fun isAlive(): Boolean {
        val handle = ProcessHandle.of(pid).filter { it.isAlive }.orElse(null) ?: return false
        val started = handle.startedAt()
        return startedAt == 0L || started == 0L || started == startedAt
    }

    companion object {
        fun of(handle: ProcessHandle) = ProcessId(handle.pid(), handle.startedAt())

        private fun ProcessHandle.startedAt() = info().startInstant().map { it.toEpochMilli() }.orElse(0L)
    }
}

/**
 * Los perfiles temporales del navegador, uno por inicio de sesión. Cada uno lleva un archivo que dice qué app lo creó y qué
 * navegador lo usa: así se pueden borrar los de una app que murió sin tocar los que siguen en uso.
 */
internal class LoginProfileDirs(
    private val base: Path = Path.of(System.getProperty("java.io.tmpdir")),
    private val self: ProcessId = ProcessId.of(ProcessHandle.current()),
    private val isAlive: (ProcessId) -> Boolean = ProcessId::isAlive,
) {
    /** Los que esta misma app está usando. */
    private val active: MutableSet<Path> = ConcurrentHashMap.newKeySet()

    /** Uno nuevo. En macOS y Linux nace legible solo por el usuario; en Windows hereda los permisos de su carpeta temporal. */
    fun create(): Path {
        val dir = Files.createTempDirectory(base, PREFIX)
        active.add(dir)
        writeOwners(dir, self)
        return dir
    }

    fun usedBy(dir: Path, browser: ProcessId) = writeOwners(dir, self, browser)

    /** Borra [dir], con reintentos: Windows no deja borrar los archivos que un proceso recién terminado aún no soltó. */
    fun delete(dir: Path): Boolean {
        var deleted = tryDelete(dir)
        var left = DELETE_RETRIES
        while (!deleted && left-- > 0) {
            Thread.sleep(DELETE_WAIT_MS)
            deleted = tryDelete(dir)
        }
        // Aunque quedara, el navegador ya no lo usa: lo borrará el siguiente inicio de sesión.
        active.remove(dir)
        return deleted
    }

    /** Borra los que dejó una app muerta, o esta si no pudo. Los que no se sabe de quién son se dejan. */
    fun deleteOrphans() {
        val found = try {
            Files.newDirectoryStream(base, "$PREFIX*").use { it.toList() }
        } catch (_: IOException) {
            return
        }
        found.filter { it !in active && isMine(it) && !isInUse(it) }.forEach(::tryDelete)
    }

    private fun isMine(dir: Path): Boolean = try {
        // El directorio temporal de Linux es de todos: otro usuario podría dejar ahí uno con este nombre, o un enlace.
        val posix = "posix" in dir.fileSystem.supportedFileAttributeViews()
        Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS) &&
            (!posix || Files.getOwner(dir, LinkOption.NOFOLLOW_LINKS) == Files.getOwner(Path.of(System.getProperty("user.home"))))
    } catch (_: IOException) {
        false
    }

    private fun isInUse(dir: Path): Boolean {
        val owners = readOwners(dir) ?: return true
        return owners.any { it != self && isAlive(it) }
    }

    private fun writeOwners(dir: Path, vararg owners: ProcessId) {
        Files.writeString(dir.resolve(OWNERS), owners.joinToString("\n") { "${it.pid} ${it.startedAt}" })
    }

    private fun readOwners(dir: Path): List<ProcessId>? = try {
        Files.readAllLines(dir.resolve(OWNERS))
            .map { line -> line.split(' ').map(String::toLong).let { (pid, startedAt) -> ProcessId(pid, startedAt) } }
            .takeIf { it.isNotEmpty() }
    } catch (_: IOException) {
        null
    } catch (_: RuntimeException) {
        // A medio escribir, o no es nuestro.
        null
    }

    private fun tryDelete(dir: Path): Boolean = try {
        // No sigue los enlaces: el navegador deja alguno dentro.
        Files.walkFileTree(
            dir,
            object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    // El de los dueños, el último: si algo no se deja borrar, tiene que seguir sabiéndose de quién es.
                    if (file != dir.resolve(OWNERS)) Files.deleteIfExists(file)
                    return FileVisitResult.CONTINUE
                }

                override fun postVisitDirectory(visited: Path, exc: IOException?): FileVisitResult {
                    if (exc != null) throw exc
                    if (visited == dir) Files.deleteIfExists(dir.resolve(OWNERS))
                    Files.deleteIfExists(visited)
                    return FileVisitResult.CONTINUE
                }
            },
        )
        true
    } catch (_: NoSuchFileException) {
        // Si lo que falta es algo de dentro, el siguiente intento termina de borrar.
        !Files.exists(dir, LinkOption.NOFOLLOW_LINKS)
    } catch (_: IOException) {
        false
    }

    internal companion object {
        const val PREFIX = "proxyuci-login-"
        const val OWNERS = "proxyuci-owners"
        private const val DELETE_RETRIES = 20
        private const val DELETE_WAIT_MS = 250L
    }
}
