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
- **La sesión son las cookies del navegador y vive solo en memoria.** `toString()` no enseña sesión ni credenciales, los
  mensajes de error no citan la respuesta y no se sigue ninguna redirección.
- **Puede haber varias sesiones de Proton a la vez,** porque da una cookie `AUTH-` antes de iniciar sesión. Se prueban, las
  últimas primero y cuatro como mucho, solo mientras Proton rechace la sesión (401, o 403 con su código en el JSON); al
  salir se cierran todas. Solo lo sabe lo de Proton.
- **La ruta va en cada petición:** `Direct` o por el proxy de un perfil. Para lo segundo se reutiliza `LocalConnectProxy`,
  que ya sabía salir con NTLM para Tailscale; `LocalProxyGateway` lo abre solo mientras dura la petición.
- **El editor lo pide con `OvpnImporter`**, uno por formulario: inicia sesión, lee credenciales y servidores y cierra
  siempre la sesión, también al fallar o cancelar. El listado y las credenciales quedan en memoria mientras el editor siga
  abierto; el archivo se baja después sin sesión, y de su comentario se toma solo el sufijo que Proton pide por servidor
  (`+b:0`), porque el usuario que lo acompaña es de relleno. Se añade al de la cuenta.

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

## Descartado

- **Iniciar sesión desde la app con usuario y contraseña:** obliga a implementar SRP, el segundo factor y la verificación
  humana de Proton, y a pedir la contraseña de la cuenta.
- **Hacerse pasar por una app oficial** en `x-pm-appversion`: `Other` funciona.
- **Que Ktor hable con el proxy del perfil:** sus motores no hacen NTLM ni piden las IP por nombre.

## Consecuencias

- Otro servicio es una clase y una línea en `uiModule`.
- Proton puede cambiar su API sin aviso: se vería como `UnexpectedAnswer`, y queda la importación a mano.
- El proxy local acepta su token también como `Bearer`, porque Java no manda `Basic` al abrir un túnel.
- `ProxyController` no cubre WebRTC, que podría intentar salir por UDP sin el proxy. La web de Proton no lo necesita para
  iniciar sesión, y Android no deja apagarlo.
- En iOS solo hay ruta directa: Ktor no admite HTTPS por un proxy HTTP con Darwin. Allí tampoco hay cliente OpenVPN.
