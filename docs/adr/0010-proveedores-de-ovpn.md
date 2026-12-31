# 0010. Proveedores de `.ovpn`, con Proton VPN como primero

Estado: aceptada
Fecha: 2026-12-31

## Contexto

Para usar «Otro País» con OpenVPN hay que entrar en la página del servicio, encontrar el archivo y elegirlo en el editor.
Se quiere que la app lo consiga sola, hoy de Proton VPN y mañana de otro. La API de la web de Proton no está documentada:
da el archivo sin sesión, pero el listado de servidores y las credenciales de OpenVPN la piden.

## Decisión

- **Un proveedor solo consigue el texto de un `.ovpn`.** No es un motor: el archivo sigue el camino del elegido a mano, y
  ni el túnel ni los perfiles guardados cambian.
- **`OvpnProvider`** (puerto) tiene id, nombre y forma de acceso: `Web` (se importa a mano), `Catalog` (API abierta) o
  `BrowserLogin` (API tras iniciar sesión en un navegador). Solo las dos últimas llevan un `OvpnCatalog`.
- **Mismo reparto que la cuota ([ADR 0005](0005-cuota-uci-en-core-y-cliente-http-en-shared.md)):** `ProtonApi` (rutas,
  cabeceras y lectura) en `core`, y `ProtonOvpnProvider` y `OvpnHttp`, con Ktor, en `shared`.
- **La sesión son las cookies del navegador y vive solo en memoria;** no se guarda nunca. `toString()` no enseña sesión ni credenciales, los
  mensajes de error no citan la respuesta y no se sigue ninguna redirección.
- **Puede haber varias sesiones de Proton a la vez,** porque da una cookie `AUTH-` antes de iniciar sesión. Se prueban, las
  últimas primero y cuatro como mucho, solo mientras Proton rechace la sesión (401, o 403 con su código en el JSON); al
  salir se cierran todas. Solo lo sabe lo de Proton.
- **La ruta va en cada petición:** `Direct` o por el proxy de un perfil. Para lo segundo se reutiliza `LocalConnectProxy`,
  que ya sabía salir con NTLM para Tailscale; `LocalProxyGateway` lo abre solo mientras dura la petición.
- **El editor lo pide con `OvpnImporter`**, uno por formulario: inicia sesión, lee credenciales y servidores y cierra
  siempre la sesión, también al fallar o cancelar. El archivo se baja después sin sesión, y de su comentario se toma solo el sufijo que Proton pide por servidor
  (`+b:0`), porque el usuario que lo acompaña es de relleno. Se añade al de la cuenta.

### Lo que se guarda de la cuenta

Con `OvpnAccountStore` (puerto; `StoredOvpnAccountStore` en `data`), para no iniciar sesión cada vez que se abre el editor:

| Qué | Dónde | Clave |
|---|---|---|
| Usuario y contraseña de OpenVPN y nivel del plan | `SecretStore` | `ovpn.<proveedor>.credentials` |
| Servidores del plan y fecha | `KeyValueStore` de caché (`CACHE_STORE`) | `ovpn.<proveedor>.catalog` |

- **La caché va en un archivo aparte.** 1700 servidores ocupan cientos de KB. Los tres `KeyValueStore` admiten ese tamaño,
  pero el archivo de ajustes se lee al arrancar y, en escritorio y Android, se reescribe entero con cada cambio. El de
  caché solo se abre al usar un proveedor: `cache.properties` en escritorio, `proxyuci.cache` en Android y la suite
  `org.uci.proxy.cache` en iOS.
- **Las dos partes llevan versión y la misma marca,** nueva en cada guardado. Si falta una, no coinciden, están dañadas o
  son de otra versión, no hay cuenta y se borra lo que quede. Al cambiar el formato se sube la versión, sin migración.
- **El listado caduca a los 7 días** y la carga deja de mostrarse a la hora. Una fecha futura cuenta como caducada.
- **«Actualizar» sustituye la cuenta solo al terminar bien,** con la sesión ya cerrada. «Olvidar cuenta» y una
  `InvalidSession` al descargar borran las dos partes. Los perfiles guardados tienen su copia y no cambian.
- **Un fallo del almacén no corta nada:** se registra solo la clase de la excepción, porque su mensaje podría citar lo
  guardado, y se sigue en memoria. Solo se avisa si falla «Olvidar cuenta», porque entonces quedan datos en el equipo.

### El inicio de sesión en Android

- **Un WebView en una pantalla propia** (`AndroidOvpnLogin`, `WebViewLoginBrowser` y `OvpnLoginActivity`). El WebView es
  del inicio de sesión y no de la Activity: girar o ir a la app del segundo factor no pierde nada. Si el proceso muere, la
  pantalla que Android rehace se cierra y borra las cookies.
- **Cuándo termina lo decide `WebLogin`**, en `core` y sin Android. Proton da una cookie `AUTH-` antes de iniciar sesión, así
  que cada juego de cookies se comprueba con `accept`, de uno en uno. Se repite al navegar y, sin cambios, tres veces más
  cada vez más separadas; si van muchas, una cada 30 segundos como mucho.
- **Por el proxy del perfil, con `ProxyController`** (`androidx.webkit`) y un `LocalConnectProxy` abierto mientras dura. El
  WebView contesta a su 407 en `onReceivedHttpAuthRequest`, así que el token sigue siendo obligatorio; la documentación no
  lo dice, se comprobó con WebView 157. No hay salida directa de reserva: si el WebView no sabe usar un proxy, da `Failed`.
- **Se borra todo antes y después:** cookies, almacenamiento, caché, historial y formularios. Es de la app entera, y vale
  porque no usa WebView para nada más; si algún día lo usa, hay que separarlo con un perfil de WebView.
- **Solo https y solo el dominio del servicio;** el resto se abre en el navegador del sistema. Los iframes no se tocan: el
  CAPTCHA es uno. Un certificado no válido no se puede aceptar, y la pantalla no admite capturas.

### El inicio de sesión en el escritorio

- **El Chrome, Edge o Chromium que la persona ya tenga** (`DesktopOvpnLogin` y `DesktopLoginBrowser`), en un proceso aparte y
  con un perfil temporal: el suyo ni se lee. Cuándo termina lo decide el mismo `WebLogin`. Sin navegador compatible queda la
  importación a mano. En Linux no valen los de snap y flatpak, porque su encierro no les deja usar ese perfil.
- **Se maneja con CDP, por un puerto y no por `--remote-debugging-pipe`:** Java no puede dar a un proceso los descriptores 3 y
  4 que pide el pipe sin una shell o código nativo. El navegador elige un puerto libre de 127.0.0.1 y lo escribe en
  `DevToolsActivePort`. Mientras dura el inicio de sesión, otro programa del equipo podría conectarse a ese puerto y leer la
  sesión; los permisos del perfil temporal no lo impiden.
- **De CDP solo se usa** abrir la dirección, saber que la página cambió o se cerró, pedir las cookies de una dirección y
  contestar al proxy. No se lee la página ni se inyecta nada. El navegador se declara automatizado (`navigator.webdriver`) y
  no se oculta: si un servicio lo rechaza, queda importar a mano.
- **Con un perfil, todo sale por un `LocalConnectProxy`** abierto mientras dura, sin excepciones, sin QUIC y sin UDP de
  WebRTC. Su token no va en los argumentos, que otros usuarios pueden ver: se da por CDP, y solo a ese proxy. CDP avisa de la
  autenticación solo en lo que intercepta, así que se intercepta la primera petición; después el navegador recuerda la
  respuesta. Si una política de la organización impone otro proxy, el `LocalConnectProxy` no ve pasar nada y da `Failed`.
- **Al terminar se cierra el navegador con sus hijos y se borra el perfil,** también si se cierra la app. Si la app muere de
  golpe, lo borra el siguiente inicio de sesión, cuando ni esa app ni ese navegador sigan vivos.

## Descartado

- **Iniciar sesión desde la app con usuario y contraseña:** obliga a implementar SRP, el segundo factor y la verificación
  humana de Proton, y a pedir la contraseña de la cuenta.
- **Hacerse pasar por una app oficial** en `x-pm-appversion`: `Other` funciona.
- **Que Ktor hable con el proxy del perfil:** sus motores no hacen NTLM ni piden las IP por nombre.

- **Guardar la sesión,** que ahorraría también el inicio de sesión de cada semana: da acceso a la cuenta entera, no solo a
  la VPN.

## Consecuencias

- Otro servicio es una clase y una línea en `uiModule`.
- Proton puede cambiar su API sin aviso: se vería como `UnexpectedAnswer`, y queda la importación a mano.
- El proxy local acepta su token también como `Bearer`, porque Java no manda `Basic` al abrir un túnel.
- `ProxyController` no cubre WebRTC, que podría intentar salir por UDP sin el proxy. La web de Proton no lo necesita para
  iniciar sesión, y Android no deja apagarlo.
- En iOS solo hay ruta directa: Ktor no admite HTTPS por un proxy HTTP con Darwin. Allí tampoco hay cliente OpenVPN.
