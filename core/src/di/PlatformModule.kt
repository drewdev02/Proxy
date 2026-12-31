package org.uci.proxy.core.di

import org.koin.core.module.Module
import org.koin.core.qualifier.named

/**
 * El [org.uci.proxy.core.port.KeyValueStore] de lo que se puede volver a pedir. Va en su propio archivo porque puede pesar
 * cientos de KB, y el de los ajustes se lee al arrancar y se reescribe entero con cada cambio.
 */
val CACHE_STORE = named("cache")

/**
 * Enlaza cada puerto de `org.uci.proxy.core.port` con su implementación de plataforma.
 * Es el único `expect` del proyecto: el resto del código depende solo de las interfaces.
 */
expect val platformModule: Module
