package org.uci.proxy.core.platform

import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

/**
 * La arquitectura de CPU de las librerías nativas que se empaquetan (`amd64` o `arm64`) que corresponde a `os.arch` de
 * la JVM, o null si no se empaqueta ninguna para ella.
 */
fun nativeArchitecture(osArch: String): String? = when (osArch.lowercase()) {
    "amd64", "x86_64" -> "amd64"
    "aarch64", "arm64" -> "arm64"
    else -> null
}

/**
 * Copia una librería nativa de la app a una carpeta nueva y comprueba su SHA-256 antes de entregarla para cargarla.
 *
 * La usa el motor de escritorio, que corre con privilegios: nunca reutiliza un archivo que ya exista. Cada vez crea bajo
 * la raíz una carpeta nueva de nombre aleatorio (en Unix, solo accesible para este usuario), escribe ahí la librería y
 * comprueba su huella, de modo que otro proceso no pueda dejar en su lugar una ajena.
 */
object VerifiedLibraryExtractor {
    /** Por qué no se pudo extraer. */
    sealed interface Failure {
        /** No se pudo crear la carpeta. */
        class Directory(val error: IOException) : Failure

        /** No se pudo escribir la librería. */
        class Write(val error: IOException) : Failure

        /** Lo escrito no tiene la huella esperada; ya se ha borrado. */
        class Mismatch(val actualSha256: String) : Failure
    }

    /**
     * @param root dónde crear la carpeta nueva.
     * @param prepareRoot deja [root] lista antes de usarla (en el motor elevado de Windows, protegida para que nadie más
     *   pueda escribir en ella y cambiar la librería entre la comprobación y la carga).
     * @param prefix el principio del nombre de la carpeta nueva.
     * @param expectedSha256 la huella esperada, en hexadecimal en minúsculas.
     * @param write escribe la librería en la ruta que recibe.
     * @param fail lanza el error de quien llama para cada [Failure].
     * @param load usa la librería ya comprobada (la carga, o la devuelve). Al volver, la librería y su carpeta se borran
     *   al salir de la JVM: mientras esté cargada, Windows no deja borrarla antes.
     */
    fun <T> extract(
        root: Path,
        prepareRoot: (Path) -> Path,
        prefix: String,
        fileName: String,
        expectedSha256: String,
        write: (Path) -> Unit,
        fail: (Failure) -> Nothing,
        load: (Path) -> T,
    ): T {
        val base = prepareRoot(root)
        val directory = try {
            Files.createDirectories(base)
            Files.createTempDirectory(base, prefix)
        } catch (e: IOException) {
            fail(Failure.Directory(e))
        }
        val library = directory.resolve(fileName)
        try {
            write(library)
        } catch (e: IOException) {
            fail(Failure.Write(e))
        }
        val actual = sha256(Files.readAllBytes(library))
        if (actual != expectedSha256) {
            Files.deleteIfExists(library)
            fail(Failure.Mismatch(actual))
        }
        val loaded = load(library)
        library.toFile().deleteOnExit()
        directory.toFile().deleteOnExit()
        return loaded
    }

    /** La huella SHA-256 de [bytes], en hexadecimal en minúsculas. */
    fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
