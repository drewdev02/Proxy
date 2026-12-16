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
    /**
     * Extrae la librería y la devuelve ya comprobada. La librería y su carpeta se borran al salir de la JVM: mientras esté
     * cargada, Windows no deja borrarla antes.
     *
     * @param root dónde crear la carpeta nueva.
     * @param prepareRoot deja [root] lista antes de usarla (en el motor elevado de Windows, protegida para que nadie más
     *   pueda escribir en ella y cambiar la librería entre la comprobación y la carga).
     * @param prefix el principio del nombre de la carpeta nueva.
     * @param expectedSha256 la huella esperada, en hexadecimal en minúsculas.
     * @param write escribe la librería en la ruta que recibe.
     * @throws VerifiedLibraryException si no se pudo crear la carpeta, escribir o la huella no es la esperada.
     */
    fun extract(root: Path, prepareRoot: (Path) -> Path, prefix: String, fileName: String, expectedSha256: String, write: (Path) -> Unit): Path {
        val base = prepareRoot(root)
        val directory = try {
            Files.createDirectories(base)
            Files.createTempDirectory(base, prefix)
        } catch (e: IOException) {
            throw VerifiedLibraryException(VerifiedLibraryException.Kind.DIRECTORY, e.message, e)
        }
        val library = directory.resolve(fileName)
        try {
            write(library)
        } catch (e: IOException) {
            throw VerifiedLibraryException(VerifiedLibraryException.Kind.WRITE, e.message, e)
        }
        val actual = sha256(Files.readAllBytes(library))
        if (actual != expectedSha256) {
            Files.deleteIfExists(library)
            throw VerifiedLibraryException(VerifiedLibraryException.Kind.MISMATCH, actual)
        }
        // La JVM borra al salir en el orden inverso: así se borra antes la librería y después la carpeta, ya vacía.
        directory.toFile().deleteOnExit()
        library.toFile().deleteOnExit()
        return library
    }

    /** La huella SHA-256 de [bytes], en hexadecimal en minúsculas. */
    fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

/**
 * No se pudo extraer una librería nativa.
 *
 * @param message lo que dijo el sistema al crear la carpeta o escribir, o la huella de lo escrito si no es la esperada.
 */
class VerifiedLibraryException(val kind: Kind, message: String?, cause: Throwable? = null) : Exception(message, cause) {
    enum class Kind { DIRECTORY, WRITE, MISMATCH }
}
