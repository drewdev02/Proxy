package org.uci.proxy.core.vpn.tailscale

/** Los métodos nativos de libtsbridge (tools/tsbridge/jni). Los nombres tienen que coincidir con los de la librería. */
internal object TsBridgeNative {
    @JvmStatic external fun version(): String

    @JvmStatic external fun start(config: String): String

    @JvmStatic external fun cancelStart()

    @JvmStatic external fun write(handle: Long, packet: ByteArray, length: Int): Int

    @JvmStatic external fun read(handle: Long, buffer: ByteArray, timeoutMs: Int): Int

    @JvmStatic external fun exitNodes(handle: Long): String

    @JvmStatic external fun close(handle: Long)

    @JvmStatic external fun nextLog(timeoutMs: Int): String?
}

/**
 * La librería nativa libtsbridge. Se carga la primera vez que se pregunta por [isAvailable]; si no está o no carga, es
 * false y la app no ofrece Tailscale.
 *
 * - En escritorio va en los recursos de la app (`fromResource`, en `src@jvm`) y se copia a un directorio propio antes de
 *   cargarla.
 * - En Android va en `jniLibs` ([fromSystem]): Android la instala con la app y basta con [System.loadLibrary].
 *
 * @param load carga la librería y devuelve false si no existe; lanza si existe pero no carga.
 */
class NativeTailscaleBridge(
    private val description: String,
    private val load: () -> Boolean,
    private val onLoadError: (String) -> Unit = {},
) : TailscaleBridge {
    override val isAvailable: Boolean by lazy {
        try {
            load() && TsBridgeNative.version().isNotEmpty()
        } catch (e: LinkageError) {
            // UnsatisfiedLinkError: la librería no es de esta plataforma o le falta algo. Sin Tailscale, pero la app sigue.
            loadFailed(e)
        } catch (e: Exception) {
            // Un recurso ilegible o que no se pudo copiar.
            loadFailed(e)
        }
    }

    private fun loadFailed(e: Throwable): Boolean {
        onLoadError("No se pudo cargar la librería de Tailscale ($description): ${e.message}")
        return false
    }

    // En Android es la caché de la app; en escritorio, el temporal del sistema.
    override val tempDir: String = System.getProperty("java.io.tmpdir").orEmpty()

    override fun start(configJson: String): String = TsBridgeNative.start(configJson)

    override fun cancelStart() = TsBridgeNative.cancelStart()

    override fun write(handle: Long, packet: ByteArray, length: Int): Int = TsBridgeNative.write(handle, packet, length)

    override fun read(handle: Long, buffer: ByteArray, timeoutMs: Int): Int = TsBridgeNative.read(handle, buffer, timeoutMs)

    override fun exitNodes(handle: Long): String = TsBridgeNative.exitNodes(handle)

    override fun close(handle: Long) = TsBridgeNative.close(handle)

    override fun nextLog(timeoutMs: Int): String? = TsBridgeNative.nextLog(timeoutMs)

    companion object {
        /** Una librería que instala el sistema con la app (los `jniLibs` de Android). */
        fun fromSystem(name: String, onLoadError: (String) -> Unit = {}) = NativeTailscaleBridge("lib$name.so", load = {
            try {
                System.loadLibrary(name)
                true
            } catch (_: UnsatisfiedLinkError) {
                // No viene en esta compilación (o no hay para esta ABI): Tailscale no se ofrece, sin que sea un error.
                false
            }
        }, onLoadError)
    }
}
