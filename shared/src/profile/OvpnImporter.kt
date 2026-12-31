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
import org.uci.proxy.core.port.OvpnCatalog
import org.uci.proxy.core.port.OvpnCredentials
import org.uci.proxy.core.port.OvpnFetch
import org.uci.proxy.core.port.OvpnFile
import org.uci.proxy.core.port.OvpnLogin
import org.uci.proxy.core.port.OvpnLoginResult
import org.uci.proxy.core.port.OvpnRoute
import org.uci.proxy.core.port.OvpnServer
import org.uci.proxy.core.port.OvpnSession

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
 * Guarda en memoria el listado y las credenciales de cada proveedor, para cambiar de servidor sin otro inicio de sesión,
 * hasta [forget]. La sesión no sale de [signInAndOpen], que siempre la cierra. Hay uno por editor; se usa desde un solo hilo.
 */
class OvpnImporter(
    providers: OvpnProviders,
    private val login: OvpnLogin,
    private val logger: Logger,
) {
    private val providers = providers.all.associateBy { it.id }
    private val accounts = mutableMapOf<String, Account>()

    private class Account(val catalog: OvpnCatalog, val servers: List<OvpnServer>, val credentials: OvpnCredentials)

    /** Los proveedores que se pueden usar en esta plataforma. */
    val sources: List<OvpnSource>
        get() = providers.values.mapNotNull { provider ->
            when (val access = provider.access) {
                is OvpnAccess.Web -> OvpnSource(provider.id, provider.name, access.pageUrl)
                is OvpnAccess.Catalog -> OvpnSource(provider.id, provider.name)
                is OvpnAccess.BrowserLogin -> OvpnSource(provider.id, provider.name).takeIf { login.available }
            }
        }

    /** Los servidores de [source] a los que llega el plan, iniciando sesión si hace falta. */
    suspend fun list(source: OvpnSource, route: OvpnRoute): OvpnListing {
        accounts[source.id]?.let { return OvpnListing.Ready(it.servers) }
        val listing = when (val access = providers[source.id]?.access) {
            is OvpnAccess.BrowserLogin -> signInAndOpen(source, access, route)
            is OvpnAccess.Catalog -> when (val credentials = attempt { access.catalog.credentials(null, route) }) {
                is OvpnFetch.Success -> open(source, access.catalog, credentials.value, null, route)
                is OvpnFetch.Failure -> failed(source, "las credenciales", credentials)
            }
            is OvpnAccess.Web, null -> error("${source.id} no tiene catálogo")
        }
        // Un cierre de sesión no se interrumpe: si se canceló mientras tanto, el resultado ya no le interesa a nadie.
        currentCoroutineContext().ensureActive()
        return listing
    }

    /** Baja el archivo de [server], uno de los que dio [list], sin sesión. */
    suspend fun download(source: OvpnSource, server: OvpnServer, route: OvpnRoute): OvpnDownload {
        val account = accounts[source.id] ?: return OvpnDownload.Failed(OvpnFetch.InvalidSession("Sin listado"))
        val result = attempt { account.catalog.download(server, null, route) }
        currentCoroutineContext().ensureActive()
        return when (result) {
            is OvpnFetch.Success -> OvpnDownload.Ready(result.value, account.credentials)
            is OvpnFetch.Failure -> {
                log(source, "el archivo", result)
                // Con lo guardado ya no se puede seguir: la próxima vez se inicia sesión.
                if (result is OvpnFetch.InvalidSession) accounts -= source.id
                OvpnDownload.Failed(result)
            }
        }
    }

    /** Olvida los listados y las credenciales. */
    fun forget() = accounts.clear()

    private suspend fun signInAndOpen(source: OvpnSource, access: OvpnAccess.BrowserLogin, route: OvpnRoute): OvpnListing {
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
                OvpnLoginResult.Cancelled -> OvpnListing.Cancelled
                is OvpnLoginResult.Failed -> {
                    logger.log(LogLevel.WARN, TAG, "${source.id}: falló el inicio de sesión: ${result.message}")
                    OvpnListing.Failed(OvpnImportFailure.LoginFailed)
                }
                is OvpnLoginResult.SignedIn -> {
                    session = result.session
                    val credentials = accepted ?: return OvpnListing.Failed(OvpnImportFailure.LoginFailed)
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
    ): OvpnListing {
        val servers = when (val result = attempt { catalog.servers(session, route) }) {
            is OvpnFetch.Success -> result.value.filter { it.tier <= credentials.maxTier }
            is OvpnFetch.Failure -> return failed(source, "los servidores", result)
        }
        if (servers.isEmpty()) return OvpnListing.Failed(OvpnImportFailure.NoServersInPlan)
        // Si se canceló, quien lo hizo pudo llamar antes a forget(): no se guarda nada después.
        currentCoroutineContext().ensureActive()
        accounts[source.id] = Account(catalog, servers, credentials)
        return OvpnListing.Ready(servers)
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
    }
}
