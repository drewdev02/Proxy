package org.uci.proxy.core.model

/**
 * El DNS de la red real del equipo: sus servidores y sus dominios de búsqueda (`uci.cu`). Se lee antes de que el túnel
 * capture el DNS, porque después el sistema solo ve el del túnel.
 */
data class LocalDnsConfig(
    /** IPv4 en notación con puntos, por orden de preferencia. */
    val servers: List<String> = emptyList(),
    /** En minúsculas y sin puntos sobrantes. */
    val searchDomains: List<String> = emptyList(),
) {
    companion object {
        val NONE = LocalDnsConfig()
    }
}
