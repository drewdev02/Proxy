# Pantallas de la nueva interfaz

Capturas de las pantallas rediseñadas, con datos de ejemplo. Son las mismas imágenes que usan las pruebas de capturas
(`shared/test@jvm`), así que siempre muestran el aspecto actual: si una pantalla cambia sin querer, la prueba falla; si
cambia a propósito, se regeneran con:

```
UPDATE_SNAPSHOTS=1 ./kotlin test -m shared -p jvm
```

Están dibujadas en macOS a 412 dp de ancho (móvil) y, cuando aplica, a 1100 dp (escritorio y tableta).

## Conexión (inicio)

| Desconectado | Conectando | Conectado |
|---|---|---|
| ![](../../shared/test@jvm/snapshots/macos/connection/phone-disconnected.png) | ![](../../shared/test@jvm/snapshots/macos/connection/phone-connecting.png) | ![](../../shared/test@jvm/snapshots/macos/connection/phone-connected.png) |

| Otro País caído | Sitios que salen por el proxy | Falló | Sin perfiles | Sin túnel (iOS) |
|---|---|---|---|---|
| ![](../../shared/test@jvm/snapshots/macos/connection/phone-vpn-down.png) | ![](../../shared/test@jvm/snapshots/macos/connection/phone-via-proxy.png) | ![](../../shared/test@jvm/snapshots/macos/connection/phone-failed.png) | ![](../../shared/test@jvm/snapshots/macos/connection/phone-no-profiles.png) | ![](../../shared/test@jvm/snapshots/macos/connection/phone-no-tunnel.png) |

Escritorio y tableta (dos columnas, barra lateral):

![](../../shared/test@jvm/snapshots/macos/connection/desktop-connected.png)

Con el túnel activo, «Tráfico en vivo» muestra las velocidades del último minuto, las conexiones abiertas por el proxy y
lo transferido en la sesión. Captura real en el emulador de Android, navegando a través del simulador del proxy:

![](android/conexion-trafico-en-vivo.png)

## Consumo

Lo que pasó por el túnel cada día, por salida (proxy u Otro País), por destino y por app (solo Android). Se abre desde
el botón de la gráfica en la cabecera de Conexión o desde «Consumo» en el tráfico en vivo.

| 7 días | 30 días | Sin consumo |
|---|---|---|
| ![](../../shared/test@jvm/snapshots/macos/usage/phone-week.png) | ![](../../shared/test@jvm/snapshots/macos/usage/phone-month.png) | ![](../../shared/test@jvm/snapshots/macos/usage/phone-empty.png) |

Escritorio:

![](../../shared/test@jvm/snapshots/macos/usage/desktop-week.png)

Capturas reales en el emulador de Android:

| Resumen y días | Destinos y apps |
|---|---|
| ![](android/consumo.png) | ![](android/consumo-destinos-apps.png) |

### Cuota de la UCI

Con un perfil de la UCI, Consumo empieza por la cuota de navegación de la cuenta: lo consumido y lo que queda. Se
consulta al servicio de cuotas de la UCI (el mismo que usaba UCIProxy) con el usuario y la contraseña del perfil. La
cuota no se renueva en una fecha: lo consumido baja solo con el tiempo y puede pasar del 100 %, así que la app no
calcula fechas. Avisa al 50, 75 y 90 % (cada aviso, una vez hasta que el consumo baje) y, si se pide en Ajustes,
desconecta al llegar al 90 %.

| Con cuota | Pasada del 100 %, en pausa y sin poder actualizar | Contraseña rechazada |
|---|---|---|
| ![](../../shared/test@jvm/snapshots/macos/usage/phone-quota.png) | ![](../../shared/test@jvm/snapshots/macos/usage/phone-quota-paused.png) | ![](../../shared/test@jvm/snapshots/macos/usage/phone-quota-wrong-password.png) |

Escritorio, y Conexión en pausa por la cuota:

![](../../shared/test@jvm/snapshots/macos/usage/desktop-quota.png)

![](../../shared/test@jvm/snapshots/macos/connection/phone-quota-paused.png)

Captura real en el emulador, contra el simulador del servicio (`tools/test_cuotas.py serve --tls`):

![](android/consumo-cuota.png)

Cómo se ve la app de escritorio, con su barra lateral y sus controles: [Escritorio](#escritorio).

## Perfiles

| Con un perfil conectado | Sin perfiles | Con fallos (túnel y borrado) |
|---|---|---|
| ![](../../shared/test@jvm/snapshots/macos/profile-list/phone-connected.png) | ![](../../shared/test@jvm/snapshots/macos/profile-list/phone-empty.png) | ![](../../shared/test@jvm/snapshots/macos/profile-list/phone-errors.png) |

## Editar perfil

| Perfil nuevo con errores | OpenVPN y reglas de salida | Reglas sin Otro País | Tailscale con nodos encontrados |
|---|---|---|---|
| ![](../../shared/test@jvm/snapshots/macos/profile-editor/phone-new-with-errors.png) | ![](../../shared/test@jvm/snapshots/macos/profile-editor/phone-openvpn-rules.png) | ![](../../shared/test@jvm/snapshots/macos/profile-editor/phone-rules-without-country.png) | ![](../../shared/test@jvm/snapshots/macos/profile-editor/phone-tailscale-nodes.png) |

Obtener el `.ovpn` de un proveedor:

| Los proveedores | El proxy no deja llegar | Elegir país | Descargando de un servidor |
|---|---|---|---|
| ![](../../shared/test@jvm/snapshots/macos/profile-editor/phone-providers.png) | ![](../../shared/test@jvm/snapshots/macos/profile-editor/phone-providers-failed.png) | ![](../../shared/test@jvm/snapshots/macos/profile-editor/phone-ovpn-countries.png) | ![](../../shared/test@jvm/snapshots/macos/profile-editor/phone-ovpn-servers-downloading.png) |

Con la cuenta guardada, la lista se abre sin iniciar sesión:

| Actualizando la lista | Sin la carga, que caduca a la hora |
|---|---|
| ![](../../shared/test@jvm/snapshots/macos/profile-editor/phone-ovpn-countries-refreshing.png) | ![](../../shared/test@jvm/snapshots/macos/profile-editor/phone-ovpn-servers-without-load.png) |

## Registro

| En vivo | En pausa, solo avisos y errores | Vacío |
|---|---|---|
| ![](../../shared/test@jvm/snapshots/macos/logs/phone-live.png) | ![](../../shared/test@jvm/snapshots/macos/logs/phone-paused-filtered.png) | ![](../../shared/test@jvm/snapshots/macos/logs/phone-empty.png) |

Escritorio:

![](../../shared/test@jvm/snapshots/macos/logs/desktop-live.png)

## Ajustes

| Servicios de nombres con pruebas | Servicios de nombres apagados |
|---|---|
| ![](../../shared/test@jvm/snapshots/macos/settings/phone-services.png) | ![](../../shared/test@jvm/snapshots/macos/settings/phone-names-off.png) |

Escritorio:

![](../../shared/test@jvm/snapshots/macos/settings/desktop-services.png)

## Escritorio

La app de escritorio usa las mismas pantallas con el tema en modo escritorio: barra lateral como la del Finder, letra a
13 pt (en macOS, la del sistema), controles de tamaño de escritorio, un velo al pasar el ratón y un anillo de foco con
el teclado. Cómo está hecho: [«El escritorio»](../architecture.md#el-escritorio).

En macOS la barra de título es transparente y la app ocupa toda la ventana; el botón de la barra lateral es el del
sistema, junto a los de cerrar, minimizar y ampliar (captura real de la ventana, no de las pruebas). En Windows 11 la
barra de título se pinta del color del fondo y el botón va arriba de la barra lateral.

![](escritorio/macos-ajustes.png)

La barra lateral se oculta (botón o ⌃⌘S), se pliega en iconos (Visualización › Solo iconos o el clic derecho) y se
ensancha arrastrando su borde. Con la ventana estrecha se muestra en iconos sola:

| Completa | Más ancha | Solo iconos | Oculta |
|---|---|---|---|
| ![](../../shared/test@jvm/snapshots/macos/desktop/sidebar-wide.png) | ![](../../shared/test@jvm/snapshots/macos/desktop/sidebar-wider.png) | ![](../../shared/test@jvm/snapshots/macos/desktop/sidebar-icons.png) | ![](../../shared/test@jvm/snapshots/macos/desktop/sidebar-hidden.png) |

Las confirmaciones son alertas como las de macOS (el icono de la app arriba, Cancelar a la izquierda, Return para el
botón predeterminado, Esc para cancelar), y el foco del teclado se ve con un anillo:

| Alerta | Anillo de foco |
|---|---|
| ![](../../shared/test@jvm/snapshots/macos/desktop/alert.png) | ![](../../shared/test@jvm/snapshots/macos/desktop/button-focused.png) |

Los componentes en modo escritorio:

| Botones | Formularios | Listas |
|---|---|---|
| ![](../../shared/test@jvm/snapshots/macos/desktop-catalog/buttons.png) | ![](../../shared/test@jvm/snapshots/macos/desktop-catalog/forms.png) | ![](../../shared/test@jvm/snapshots/macos/desktop-catalog/lists.png) |

## Catálogo de componentes

Todos los componentes `Uci` en todos sus estados. El catálogo vive en las pruebas (`shared/test@jvm/ui/catalog`) y no entra en la app: estas capturas son la forma de verlo.

| Colores y tipografía | Contenedores | Botones | Botón de conexión |
|---|---|---|---|
| ![](../../shared/test@jvm/snapshots/macos/catalog/foundations.png) | ![](../../shared/test@jvm/snapshots/macos/catalog/containers.png) | ![](../../shared/test@jvm/snapshots/macos/catalog/buttons.png) | ![](../../shared/test@jvm/snapshots/macos/catalog/power.png) |

| Estado | Formularios | Listas | Navegación | Datos |
|---|---|---|---|---|
| ![](../../shared/test@jvm/snapshots/macos/catalog/status.png) | ![](../../shared/test@jvm/snapshots/macos/catalog/forms.png) | ![](../../shared/test@jvm/snapshots/macos/catalog/lists.png) | ![](../../shared/test@jvm/snapshots/macos/catalog/navigation.png) | ![](../../shared/test@jvm/snapshots/macos/catalog/data.png) |
