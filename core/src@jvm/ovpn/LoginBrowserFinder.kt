package org.uci.proxy.core.ovpn

import org.uci.proxy.core.port.PlatformKind
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

/**
 * El navegador basado en Chromium que la persona ya tiene, o null. Solo mira si existen sus rutas habituales; no ejecuta nada.
 *
 * En Linux no se busca el Chromium de snap ni el de flatpak: su encierro no les deja usar un perfil en el directorio temporal.
 */
internal fun findLoginBrowser(
    platform: PlatformKind,
    env: (String) -> String? = System::getenv,
    home: String = System.getProperty("user.home").orEmpty(),
    isExecutable: (String) -> Boolean = ::isExecutableFile,
): String? = candidates(platform, env, home).firstOrNull(isExecutable)

private fun candidates(platform: PlatformKind, env: (String) -> String?, home: String): List<String> = when (platform) {
    PlatformKind.MACOS -> listOf("Google Chrome", "Microsoft Edge", "Chromium").flatMap { name ->
        listOf("/Applications", "$home/Applications").map { "$it/$name.app/Contents/MacOS/$name" }
    }
    PlatformKind.WINDOWS -> listOf("Google\\Chrome\\Application\\chrome.exe", "Microsoft\\Edge\\Application\\msedge.exe", "Chromium\\Application\\chrome.exe").flatMap { program ->
        listOf("ProgramFiles", "ProgramFiles(x86)", "LOCALAPPDATA").mapNotNull { env(it)?.takeIf(String::isNotBlank) }.map { "$it\\$program" }
    }
    PlatformKind.LINUX -> listOf(
        "/opt/google/chrome/chrome",
        "/opt/microsoft/msedge/msedge",
        "/usr/lib/chromium/chromium",
        "/usr/lib64/chromium-browser/chromium-browser",
        "/usr/bin/google-chrome-stable",
        "/usr/bin/microsoft-edge-stable",
        "/usr/bin/chromium",
    )
    else -> emptyList()
}

private fun isExecutableFile(path: String): Boolean = try {
    Path.of(path).let { Files.isRegularFile(it) && Files.isExecutable(it) }
} catch (_: InvalidPathException) {
    false
}
