package org.uci.proxy.profile

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.uci.proxy.core.model.LogLevel
import org.uci.proxy.core.ovpn.OvpnProviders
import org.uci.proxy.core.port.Logger
import org.uci.proxy.core.port.OvpnAccess
import org.uci.proxy.core.port.OvpnAccount
import org.uci.proxy.core.port.OvpnAccountStore
import org.uci.proxy.core.port.OvpnCatalog
import org.uci.proxy.core.port.OvpnCredentials
import org.uci.proxy.core.port.OvpnFetch
import org.uci.proxy.core.port.OvpnFile
import org.uci.proxy.core.port.OvpnLogin
import org.uci.proxy.core.port.OvpnLoginResult
import org.uci.proxy.core.port.OvpnRoute
import org.uci.proxy.core.port.OvpnServer
import org.uci.proxy.core.port.OvpnSession
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

/** Cómo terminó de pedirse la lista de servidores. */
sealed interface OvpnListing {
    class Ready(val servers: List<OvpnServer>) : OvpnListing

    /** La persona cerró el inicio de sesión. */
    data object Cancelled : OvpnListing

    class Failed(val failure: OvpnImportFailure) : OvpnListing
}

/** Cómo terminó una descarga. */
sealed interface OvpnDownload {
    class Ready(val file: OvpnFile, val credentials: OvpnCredentials) : OvpnDownload

    class Failed(val failure: OvpnFetch.Failure) : OvpnDownload
}

/**
 * Obtiene un `.ovpn` de los proveedores registrados: inicia sesión, pide los servidores y baja el archivo del elegido.
 *
 * El listado y las credenciales de cada proveedor quedan en memoria hasta [forget] y en el [OvpnAccountStore] hasta que
 * caducan o se olvidan, para elegir servidor sin otro inicio de sesión. La sesión no sale de [signInAndOpen], que siempre
 * la cierra. Hay uno por editor; se usa desde un solo hilo.
 */
class OvpnImporter(
    providers: OvpnProviders,
    private val login: OvpnLogin,
    private val store: OvpnAccountStore,
    private val clock: Clock,
    private val logger: Logger,
) {
    private val providers = providers.all.associateBy { it.id }
    private val accounts = mutableMapOf<String, OvpnAccount>()

    /** Los proveedores cuya cuenta guardada ya no vale: si no se pudo borrar, tampoco se vuelve a leer. */
    private val discarded = mutableSetOf<String>()

    /** Los proveedores que se pueden usar en esta plataforma. */
    val sources: List<OvpnSource>
        get() = providers.values.mapNotNull { provider ->
            when (val access = provider.access) {
                is OvpnAccess.Web -> OvpnSource(provider.id, provider.name, access.pageUrl)
                is OvpnAccess.Catalog -> OvpnSource(provider.id, provider.name)
                is OvpnAccess.BrowserLogin -> OvpnSource(provider.id, provider.name, hasAccount = true).takeIf { login.available }
            }
        }

    /** Los servidores de la cuenta recordada, sin red; null si no hay o ya caducó. */
    suspend fun remembered(source: OvpnSource): OvpnListing.Ready? {
        val account = accounts[source.id] ?: if (source.id in discarded) null else store.load(source.id)
        currentCoroutineContext().ensureActive()
        if (account == null) return null
        val age = clock.now() - account.savedAt
        // Una fecha futura es un reloj que cambió: no se sabe cuánto hace, así que no se da por buena.
        if (age.isNegative() || age >= LISTING_LIFETIME) {
            discard(source)
            currentCoroutineContext().ensureActive()
            return null
        }
        accounts[source.id] = account
        return OvpnListing.Ready(if (age < LOAD_LIFETIME) account.servers else account.servers.map { it.copy(load = null) })
    }

    /**
     * Pide al proveedor los servidores de [source] a los que llega el plan, iniciando sesión si la necesita, y sustituye con
     * ellos lo recordado. Si falla o se cancela, lo recordado no cambia.
     */
    suspend fun refresh(source: OvpnSource, route: OvpnRoute): OvpnListing {
        val result = when (val access = providers[source.id]?.access) {
            is OvpnAccess.BrowserLogin -> signInAndOpen(source, access, route)
            is OvpnAccess.Catalog -> when (val credentials = attempt { access.catalog.credentials(null, route) }) {
                is OvpnFetch.Success -> open(source, access.catalog, credentials.value, null, route)
                is OvpnFetch.Failure -> Fetched.Not(failed(source, "las credenciales", credentials))
            }
            is OvpnAccess.Web, null -> error("${source.id} no tiene catálogo")
        }
        // Un cierre de sesión no se interrumpe: si se canceló mientras tanto, el resultado ya no le interesa a nadie.
        currentCoroutineContext().ensureActive()
        return when (result) {
            is Fetched.Not -> result.listing
            is Fetched.Account -> {
                accounts[source.id] = result.account
                // Entero o nada: que lo guardado y lo que hay en memoria no se separen porque se cancele a medias.
                val saved = withContext(NonCancellable) { store.save(source.id, result.account) }
                if (saved) discarded -= source.id else discarded += source.id
                currentCoroutineContext().ensureActive()
                OvpnListing.Ready(result.account.servers)
            }
        }
    }

    /** Lo que se obtuvo del proveedor, todavía sin recordar. */
    private sealed interface Fetched {
        class Account(val account: OvpnAccount) : Fetched

        class Not(val listing: OvpnListing) : Fetched
    }

    /** Baja el archivo de [server], uno de los que dieron [remembered] o [refresh], sin sesión. */
    suspend fun download(source: OvpnSource, server: OvpnServer, route: OvpnRoute): OvpnDownload {
        val account = accounts[source.id] ?: return OvpnDownload.Failed(OvpnFetch.InvalidSession("Sin listado"))
        val catalog = when (val access = providers[source.id]?.access) {
            is OvpnAccess.BrowserLogin -> access.catalog
            is OvpnAccess.Catalog -> access.catalog
            is OvpnAccess.Web, null -> error("${source.id} no tiene catálogo")
        }
        val result = attempt { catalog.download(server, null, route) }
        currentCoroutineContext().ensureActive()
        return when (result) {
            is OvpnFetch.Success -> OvpnDownload.Ready(result.value, account.credentials)
            is OvpnFetch.Failure -> {
                log(source, "el archivo", result)
                // Con lo guardado ya no se puede seguir: la próxima vez se inicia sesión.
                if (result is OvpnFetch.InvalidSession) discard(source)
                OvpnDownload.Failed(result)
            }
        }
    }

    /** Olvida lo que hay en memoria; lo guardado en el dispositivo sigue ahí. */
    fun forget() = accounts.clear()

    /** La persona pide olvidar la cuenta de [source]. Si algo pudo quedar guardado da false, y la lista sigue sirviendo. */
    suspend fun forgetAccount(source: OvpnSource): Boolean {
        val account = accounts[source.id]
        val deleted = discard(source)
        if (!deleted && account != null) accounts[source.id] = account
        return deleted
    }

    private suspend fun discard(source: OvpnSource): Boolean {
        accounts -= source.id
        discarded += source.id
        return withContext(NonCancellable) { store.delete(source.id) }
    }

    private suspend fun signInAndOpen(source: OvpnSource, access: OvpnAccess.BrowserLogin, route: OvpnRoute): Fetched {
        // Lo que habrá que cerrar: también una sesión que no se llegó a comprobar, porque podría ser buena.
        var session: OvpnSession? = null
        var accepted: OvpnCredentials? = null
        try {
            val result = contained({ OvpnLoginResult.Failed(it) }) {
                login.signIn(access, route) { candidate ->
                    session = candidate
                    when (val answer = attempt { access.catalog.credentials(candidate, route) }) {
                        is OvpnFetch.Success -> accepted = answer.value
                        is OvpnFetch.InvalidSession -> session = null
                        // Puede ser pasajero: el inicio de sesión sigue abierto y se volverá a preguntar.
                        is OvpnFetch.Failure -> log(source, "las credenciales", answer)
                    }
                    accepted != null
                }
            }
            return when (result) {
                OvpnLoginResult.Cancelled -> Fetched.Not(OvpnListing.Cancelled)
                is OvpnLoginResult.Failed -> {
                    logger.log(LogLevel.WARN, TAG, "${source.id}: falló el inicio de sesión: ${result.message}")
                    Fetched.Not(OvpnListing.Failed(OvpnImportFailure.LoginFailed))
                }
                is OvpnLoginResult.SignedIn -> {
                    session = result.session
                    val credentials = accepted ?: return Fetched.Not(OvpnListing.Failed(OvpnImportFailure.LoginFailed))
                    open(source, access.catalog, credentials, result.session, route)
                }
            }
        } finally {
            session?.let { open ->
                withContext(NonCancellable) {
                    val closed = attempt { access.catalog.signOut(open, route) }
                    if (closed is OvpnFetch.Failure) log(source, "el cierre de la sesión", closed)
                }
            }
        }
    }

    private suspend fun open(
        source: OvpnSource,
        catalog: OvpnCatalog,
        credentials: OvpnCredentials,
        session: OvpnSession?,
        route: OvpnRoute,
    ): Fetched {
        val servers = when (val result = attempt { catalog.servers(session, route) }) {
            is OvpnFetch.Success -> result.value.filter { it.tier <= credentials.maxTier }
            is OvpnFetch.Failure -> return Fetched.Not(failed(source, "los servidores", result))
        }
        if (servers.isEmpty()) return Fetched.Not(OvpnListing.Failed(OvpnImportFailure.NoServersInPlan))
        return Fetched.Account(OvpnAccount(credentials, servers, clock.now()))
    }

    private fun failed(source: OvpnSource, what: String, failure: OvpnFetch.Failure): OvpnListing {
        log(source, what, failure)
        return OvpnListing.Failed(OvpnImportFailure.Fetch(failure))
    }

    private fun log(source: OvpnSource, what: String, failure: OvpnFetch.Failure) =
        logger.log(LogLevel.WARN, TAG, "${source.id}: no se obtuvo $what (${failure::class.simpleName}): ${failure.message}")

    private suspend fun <T> attempt(block: suspend () -> OvpnFetch<T>): OvpnFetch<T> =
        contained({ OvpnFetch.UnexpectedAnswer(it) }, block)

    /** Una excepción inesperada es un fallo más. De ella solo se cuenta la clase: su mensaje podría citar la respuesta. */
    private suspend fun <T> contained(onFailure: (String) -> T, block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        // Un tiempo agotado también llega así: solo es una cancelación si se canceló quien llama.
        currentCoroutineContext().ensureActive()
        onFailure(e::class.simpleName.orEmpty())
    } catch (e: Exception) {
        onFailure(e::class.simpleName.orEmpty())
    }

    private companion object {
        const val TAG = "Proveedores"

        /** Los servidores cambian poco; pasado esto se vuelve a pedir la lista. */
        val LISTING_LIFETIME = 7.days

        /** La carga cambia mucho antes: una vieja engaña más que no mostrarla. */
        val LOAD_LIFETIME = 1.hours
    }
}
