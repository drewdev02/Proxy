package org.uci.proxy.core.data

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import org.uci.proxy.core.common.AppDispatchers
import org.uci.proxy.core.common.IdGenerator
import org.uci.proxy.core.model.LogLevel
import org.uci.proxy.core.port.KeyValueStore
import org.uci.proxy.core.port.Logger
import org.uci.proxy.core.port.OvpnAccount
import org.uci.proxy.core.port.OvpnAccountStore
import org.uci.proxy.core.port.OvpnCredentials
import org.uci.proxy.core.port.OvpnServer
import org.uci.proxy.core.port.SecretStore
import kotlin.time.Instant

/**
 * Las credenciales van al [SecretStore] y el listado, que no es secreto y ocupa cientos de KB, a un [KeyValueStore] de
 * caché. Cada guardado pone la misma marca en las dos partes: si no coinciden, no hay cuenta.
 *
 * @param cache perezoso porque abrirlo ya puede fallar, y eso tampoco debe impedir que se abra el editor.
 */
class StoredOvpnAccountStore(
    cache: Lazy<KeyValueStore>,
    private val secrets: SecretStore,
    private val ids: IdGenerator,
    private val dispatchers: AppDispatchers,
    private val logger: Logger,
) : OvpnAccountStore {
    private val cache by cache
    private val lock = Mutex()

    @Serializable
    private class SavedCredentials(val version: Int, val stamp: String, val username: String, val password: String, val maxTier: Int)

    @Serializable
    private class SavedCatalog(val version: Int, val stamp: String, val savedAtMillis: Long, val servers: List<SavedServer>)

    @Serializable
    private class SavedServer(
        val id: String,
        val name: String,
        val country: String,
        val city: String? = null,
        val tier: Int = 0,
        val load: Int? = null,
    )

    override suspend fun load(providerId: String): OvpnAccount? = locked {
        var account: OvpnAccount? = null
        val read = attempt(providerId, "leer la cuenta") {
            val secret = secrets.get(credentialsKey(providerId))
            val catalog = cache.getString(catalogKey(providerId))
            if (secret != null || catalog != null) {
                account = decode(secret, catalog)
                if (account == null) {
                    logger.log(LogLevel.WARN, TAG, "$providerId: la cuenta guardada está incompleta, dañada o es de otra versión; se borra")
                    erase(providerId)
                }
            }
        }
        account.takeIf { read }
    }

    override suspend fun save(providerId: String, account: OvpnAccount): Boolean = locked {
        val stamp = ids.newId()
        val saved = attempt(providerId, "guardar la cuenta") {
            val credentials = account.credentials
            secrets.put(
                credentialsKey(providerId),
                StoredJson.encodeToString(
                    SavedCredentials.serializer(),
                    SavedCredentials(VERSION, stamp, credentials.username, credentials.password, credentials.maxTier),
                ),
            )
            cache.writeJson(
                catalogKey(providerId),
                SavedCatalog.serializer(),
                SavedCatalog(
                    VERSION,
                    stamp,
                    account.savedAt.toEpochMilliseconds(),
                    account.servers.map { SavedServer(it.id, it.name, it.country, it.city, it.tier, it.load) },
                ),
            )
        }
        // Ni una parte suelta ni la cuenta de antes, que la persona acaba de sustituir.
        if (!saved) erase(providerId)
        saved
    }

    override suspend fun delete(providerId: String): Boolean = locked { erase(providerId) }

    /** Las dos partes por separado: aunque una falle, la otra se borra y lo que quede ya no es una cuenta. */
    private fun erase(providerId: String): Boolean {
        val credentials = attempt(providerId, "borrar las credenciales") { secrets.remove(credentialsKey(providerId)) }
        val catalog = attempt(providerId, "borrar el listado") { cache.remove(catalogKey(providerId)) }
        return credentials && catalog
    }

    private fun decode(secret: String?, catalog: String?): OvpnAccount? {
        if (secret == null || catalog == null) return null
        return try {
            val credentials = StoredJson.decodeFromString(SavedCredentials.serializer(), secret)
            val listing = StoredJson.decodeFromString(SavedCatalog.serializer(), catalog)
            if (credentials.version != VERSION || listing.version != VERSION) return null
            if (credentials.stamp != listing.stamp || listing.servers.isEmpty()) return null
            OvpnAccount(
                OvpnCredentials(credentials.username, credentials.password, credentials.maxTier),
                listing.servers.map { OvpnServer(it.id, it.name, it.country, it.city, it.tier, it.load) },
                Instant.fromEpochMilliseconds(listing.savedAtMillis),
            )
        } catch (_: IllegalArgumentException) {
            // JSON roto. Su mensaje cita el texto, así que no se registra.
            null
        }
    }

    private suspend fun <T> locked(block: () -> T): T = withContext(dispatchers.background) { lock.withLock { block() } }

    /** Cada plataforma lanza lo suyo. Del fallo solo se cuenta la clase: el mensaje podría citar lo guardado. */
    private fun attempt(providerId: String, what: String, block: () -> Unit): Boolean = try {
        block()
        true
    } catch (e: Exception) {
        logger.log(LogLevel.WARN, TAG, "$providerId: no se pudo $what (${e::class.simpleName})")
        false
    }

    internal companion object {
        private const val TAG = "Proveedores"

        /** Se sube al cambiar lo guardado; lo de otra versión se descarta y se vuelve a pedir. */
        const val VERSION = 1

        fun credentialsKey(providerId: String) = "ovpn.$providerId.credentials"

        fun catalogKey(providerId: String) = "ovpn.$providerId.catalog"
    }
}
