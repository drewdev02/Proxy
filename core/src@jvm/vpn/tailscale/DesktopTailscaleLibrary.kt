package org.uci.proxy.core.vpn.tailscale

import org.uci.proxy.core.platform.VerifiedLibraryExtractor
import org.uci.proxy.core.platform.nativeArchitecture
import java.nio.file.Files
import java.nio.file.Path

/**
 * Desde los recursos: `native/tsbridge/<resourceDir>/<fileName>`. Como con `wintun.dll`, se copia con
 * [VerifiedLibraryExtractor] a una carpeta nueva dentro de [root], se comprueba que lo escrito es idéntico al recurso y se
 * carga con [System.load]. Nada de reutilizar una copia anterior: el motor de escritorio corre con privilegios y no debe
 * cargar algo que otro proceso haya podido dejar o cambiar.
 *
 * @param prepareRoot deja [root] lista antes de usarla (en Windows, protegida para que nadie más pueda escribir).
 */
fun NativeTailscaleBridge.Companion.fromResource(
    resourceDir: String,
    fileName: String,
    root: Path = Path.of(System.getProperty("java.io.tmpdir"), "proxyuci-native"),
    onLoadError: (String) -> Unit = {},
    prepareRoot: (Path) -> Path = { it },
): NativeTailscaleBridge {
    val resource = "/native/tsbridge/$resourceDir/$fileName"
    return NativeTailscaleBridge(resource, load = {
        val bytes = NativeTailscaleBridge::class.java.getResourceAsStream(resource)?.use { it.readBytes() }
        if (bytes == null) {
            false
        } else {
            VerifiedLibraryExtractor.extract(
                root = root,
                prepareRoot = prepareRoot,
                prefix = "tsbridge-",
                fileName = fileName,
                expectedSha256 = VerifiedLibraryExtractor.sha256(bytes),
                write = { Files.write(it, bytes) },
                fail = { failure ->
                    when (failure) {
                        is VerifiedLibraryExtractor.Failure.Directory -> throw failure.error
                        is VerifiedLibraryExtractor.Failure.Write -> throw failure.error
                        is VerifiedLibraryExtractor.Failure.Mismatch -> error("la copia de $fileName no coincide con la de la app")
                    }
                },
                load = { library ->
                    System.load(library.toAbsolutePath().toString())
                    true
                },
            )
        }
    }, onLoadError)
}

/** La carpeta de la JVM de escritorio para este sistema y arquitectura, o null si no hay librería para él. */
fun NativeTailscaleBridge.Companion.desktopResourceDir(
    osName: String = System.getProperty("os.name").orEmpty(),
    arch: String = System.getProperty("os.arch").orEmpty(),
): Pair<String, String>? {
    val cpu = nativeArchitecture(arch) ?: return null
    val os = osName.lowercase()
    return when {
        os.startsWith("mac") -> "macos-$cpu" to "libtsbridge.dylib"
        os.startsWith("windows") -> "windows-$cpu" to "tsbridge.dll"
        os.startsWith("linux") -> "linux-$cpu" to "libtsbridge.so"
        else -> null
    }
}
