package org.uci.proxy.core.ovpn

import org.uci.proxy.core.port.OvpnProvider

/** Los servicios de los que se puede obtener un `.ovpn`, en el orden en que se ofrecen. */
class OvpnProviders(val all: List<OvpnProvider>)
