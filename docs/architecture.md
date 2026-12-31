# Arquitectura

Cómo está organizado el código y qué reglas se comprueban solas. Qué hace cada pieza y por qué está así está en
[`PLAN.md`](../PLAN.md); el estado de cada función, en [`ROADMAP.md`](../ROADMAP.md); las decisiones, una a una, en
[`docs/adr`](adr/README.md).

## Módulos

```mermaid
flowchart TD
    androidApp --> shared
    desktopApp --> shared
    iosApp --> shared
    desktopApp --> desktopEngine
    shared --> core
    shared --> database
    database --> core
    desktopEngine --> core
    core -.->|solo pruebas| coreTesting
    desktopEngine -.->|solo pruebas| coreTesting
    shared -.->|solo pruebas| coreTesting
    desktopApp -.->|solo pruebas| coreTesting
    coreTesting --> core
```

| Módulo | Tipo | Qué contiene |
|---|---|---|
| `core` | `kmp/lib` (jvm, android, iOS) | El motor, sin Compose. Lo enlaza también la extensión de iOS, que tiene un límite de memoria estricto |
| `database` | `kmp/lib` | El registro y el consumo guardados con Room. Aparte de `core` para que la extensión de iOS no cargue SQLite |
| `shared` | `kmp/lib` con Compose | La interfaz: pantallas, view models, `uiModule` |
| `desktopEngine` | `jvm/lib` | Cómo la ventana de escritorio lanza el motor con permisos de administrador y habla con él por un socket local |
| `coreTesting` | `kmp/lib` | Dobles de prueba de `core` y el soporte de las pruebas de Windows |
| `androidApp`, `desktopApp`, `iosApp` | apps | Los puntos de entrada de cada sistema |

`coreTesting` existe porque Amper no tiene *test fixtures*: un módulo no puede usar el código de prueba de otro. Ver
[ADR 0007](adr/0007-modulos-coretesting-y-desktopengine.md).

## Capas de `core`

`core/src` es el código común. Sus paquetes están en capas y **cada una solo puede importar de las de abajo**:

```mermaid
flowchart BT
    base["base: model, common, packet, auth"]
    port["port"] --> base
    data["data"] --> port
    proto["protocolos: routing, dns, tcp, net, proxy, vpn"] --> port
    feat["funciones: log, profile, settings, traffic, quota, ovpn"] --> proto
    engine["engine"] --> feat
    di["di"] --> engine
    di --> data
```

| Capa | Paquetes | Qué hay | Puede importar |
|---|---|---|---|
| base | `model`, `common`, `packet`, `auth` | Datos (`ProxyProfile`, `AppSettings`, `LogEntry`, `UciQuota`, `TunnelState`, `TunnelFailure`…), `AppDispatchers`, paquetes IP y NTLM | nada del proyecto |
| `port` | `port` | Las interfaces hacia fuera: almacenes, repositorios, red, túnel, avisos | base |
| `data` | `data` | Las implementaciones que guardan en esos almacenes (`Stored*`, `EncryptedSecretStore`) | base y `port` |
| protocolos | `routing`, `dns`, `tcp`, `net`, `proxy`, `vpn` | Lo que habla con la red | base, `port` y entre ellos |
| funciones | `log`, `profile`, `settings`, `traffic`, `quota`, `ovpn` | La lógica de cada parte de la app | lo anterior, sin `data` |
| `engine` | `engine`, `engine/handler` | Monta el túnel con todo lo anterior | lo anterior, sin `data` |
| `di` | `di` | Lo conecta todo con Koin | todo |

La regla la comprueba `core/test@jvm/architecture/LayersTest.kt`: recorre los `import` y falla si una capa importa de otra
de arriba, o si aparece un paquete sin capa asignada. **Un paquete nuevo hay que registrarlo ahí.** Por qué las capas y no
más módulos: [ADR 0004](adr/0004-capas-de-core.md).

Las implementaciones de cada plataforma están junto a `src/`: `src@android`, `src@jvm` (macOS y Windows),
`src@jvmAndAndroid` (criptografía, TLS, aleatoriedad, resolución de nombres y direcciones locales, que comparten) y `src@ios`. Cada una aporta su `actual val platformModule`.

## Inyección de dependencias

Con Koin, siempre por constructor. Los adaptadores son interfaces (puertos) y el único `expect` del proyecto es
`platformModule`. Reglas:

1. **Todo por constructor.** Nada de `KoinComponent`, `by inject()` ni `get()` fuera de los puntos de la regla 3.
2. **El núcleo depende de interfaces.** Los puertos viven en `core/src/port`; las implementaciones de plataforma, en
   `core/src@<plataforma>`.
3. **Koin solo en la raíz de composición:** los paquetes `di/` y los puntos de entrada que el sistema instancia
   (`Application` y `ProxyVpnService` en Android, la extensión de iOS, `main` en escritorio, `koinViewModel()`).
4. **Lo que necesita datos de ejecución lo crea una fábrica inyectada** (`TunnelEngineFactory`), no Koin.
5. **Sin estado global.** Reloj, aleatoriedad y dispatchers se inyectan.

| Módulo de Koin | Dónde | Qué enlaza |
|---|---|---|
| `platformModule` (`expect`) | `core/src@<plataforma>/di` | Dispatchers, `PlatformInfo`, `Logger`, almacenes (el de caché, aparte, con `CACHE_STORE`), aleatoriedad, criptografía de OpenVPN, direcciones locales |
| `coreModule` | `core/src/di` | Reloj, `LogBuffer`, `TrafficStore`, repositorios, `OvpnAccountStore`, conectores de proxy (`ProxyConnectors`), `ProxyDialer`, `LocalProxyGateway`, `TailscaleEngine`, `CountryEngineCatalog`, `ProxyTester` |
| `tunnelModule` | `core/src/di` | Solo procesos que ejecutan el túnel: `TunnelRunner`, `TunnelEngineFactory`, `OpenVpnEngine`, `CountryEngines`, `DnsTransport` y `PublicRoutes` (todo el IPv4 público; el motor de escritorio lo sobrescribe con `--routes`) |
| `databaseModule` | `database/src/di` | Room, `LogHistory`, `TrafficHistory` y sus grabadores |
| `uiModule` | `shared/src/di` | View models, `QuotaMonitor`, el servicio de la cuota, los proveedores de `.ovpn` (`OvpnProviders`) y `OvpnImporter` (uno por editor), `TunnelShortcuts` y `SidebarSettings` |
| `androidAppModule`, `desktopAppModule` | las apps | El `TunnelControl` real de cada sistema; en Android, también el `OvpnLogin` con WebView; en escritorio, también `DesktopNotices` como `QuotaNotifier` y el `OvpnLogin` con el navegador de la persona |

El túnel corre en un proceso distinto de la interfaz en escritorio (y lo hará en iOS), así que cada proceso arranca su
propio Koin:

| Proceso | Módulos |
|---|---|
| App Android (con `ProxyVpnService`) | `platformModule`, `coreModule`, `databaseModule`, `uiModule`, `tunnelModule`, `androidAppModule` |
| App iOS | `platformModule`, `coreModule`, `databaseModule`, `uiModule` |
| Extensión `PacketTunnel` de iOS (pendiente) | `platformModule`, `coreModule`, `tunnelModule`, sin Compose ni Room |
| Ventana de escritorio | `platformModule`, `coreModule`, `databaseModule`, `uiModule`, `desktopAppModule` |
| Proceso `--engine` de escritorio | `platformModule`, `coreModule`, `tunnelModule`, `engineProcessModule` (la interfaz utun o Wintun según `PlatformInfo`, el reenvío de nombres a la ventana, `--routes`) |

Los `single` de Koin son perezosos: un proceso solo crea lo que usa, aunque el módulo declare más. Dos pruebas vigilan el
grafo: `KoinVerifyTest` (dependencias sin enlazar en los módulos de la interfaz y en los de los procesos del túnel; los parámetros que los módulos pasan a mano, como las `List`, se declaran en la prueba) y `CoreGraphTest` (que el catálogo y el túnel compartan el mismo `TailscaleEngine` y `ProxyDialer`).

### Cómo se aplica SOLID

| Principio | En este proyecto |
|---|---|
| Responsabilidad única | Los conectores, los esquemas de autenticación y el relé son clases separadas; `TunnelEngine` solo reparte paquetes |
| Abierto/cerrado | Un `ProxyConnector` por protocolo y un esquema de autenticación por tipo: añadir uno es una clase nueva más una línea en el módulo |
| Sustitución de Liskov | Las pruebas de `TunDevice` corren contra el doble en memoria y, en CI, contra Wintun real |
| Segregación de interfaces | `PacketReader`/`PacketWriter`, `TunnelControl`/`TunnelMonitor`, `SecretStore`/`KeyValueStore`: cada uno ve solo lo que usa |
| Inversión de dependencias | El núcleo define los puertos y las plataformas los implementan; ninguna clase común importa API de plataforma ni Koin |

## La interfaz (`shared`)

Un paquete por pantalla (`connection`, `profile`, `settings`, `usage`, `logs`) más `quota` (la tarjeta y el cliente HTTP de
la cuota), `ovpn` (los clientes HTTP de los proveedores de `.ovpn`, ver [ADR 0010](adr/0010-proveedores-de-ovpn.md)), `navigation`, `i18n`, `theme` y `ui` (componentes `Uci*` e iconos; el catálogo de componentes está en `shared/test@jvm`, fuera de la app). Cada pantalla tiene su
`ViewModel` y recibe sus eventos como contratos `on…` (`ProfileEditorActions`), no el `ViewModel` entero. El editor de
perfil guarda cada sección en un borrador con funciones puras (`RoutingDraft`, `VpnDraft`, `TailscaleDraft`); el
`ViewModel` solo decide cuándo llamarlas; lo que se pide a un proveedor de `.ovpn` está en `OvpnImporter`. Ver [ADR 0006](adr/0006-borradores-con-funciones-puras.md).

## El escritorio

La app de escritorio usa las mismas pantallas que el móvil con el tema en **modo escritorio**
(`ProxyUciTheme(desktop = true)`): velo al pasar el ratón y anillo de foco en lugar de la onda de Material, letra a 13 pt
(en macOS, la del sistema), controles de tamaño de escritorio y la barra lateral como navegación. Android e iOS no lo
activan y no cambian. Ver [ADR 0008](adr/0008-modo-escritorio-en-el-tema.md).

Lo que es solo del escritorio vive en `desktopApp/src`:

| Archivo | Qué hace |
|---|---|
| `main.kt` | La ventana, que al cerrarla no cierra la app (el túnel sigue y se vuelve a abrir desde el Dock o el icono), y recuerda su posición y tamaño (`SavedWindowBounds.kt`) |
| `WindowChrome.kt` | Lo propio de la ventana en cada sistema: en macOS, el botón nativo de la barra lateral y el menú (`MacWindowChrome`); en Windows, la insignia del botón de la barra de tareas (`WindowsWindowChrome`). El sistema llega una vez desde `main` (`PlatformInfo.kind`) |
| `EngineMain.kt`, `EngineProcessModule.kt` | El proceso `--engine`: lee los argumentos y arranca Koin con `engineProcessModule`, que elige la interfaz de red de cada sistema |
| `MacMenu.kt` | El menú de la app en macOS (Archivo, Conexión, Visualización, Ventana, Ayuda) con sus atajos, y «Ajustes…» y la reapertura desde el Dock |
| `TrayIcon.kt`, `TrayIcons.kt`, `TrayMenuModel.kt` | El icono de la barra de menús o de la bandeja: estado del túnel, conectar, elegir perfil, abrir y salir |
| `DesktopNotices.kt` | Qué cambios del túnel merecen notificación (`TunnelNotice`) y la cola de avisos, que también recibe los de la cuota |
| `MacToolbar.kt`, `MacNotifications.kt` | Lo que Java no da en macOS, con AppKit por JNA: el botón nativo de la barra lateral y las notificaciones. Ver [ADR 0009](adr/0009-appkit-por-jna.md) |
| `TitleBar.kt` | La barra de título integrada, el icono de la ventana y del Dock, y las propiedades de macOS que hay que fijar antes de crear ventanas |

El menú y los atajos no tocan la navegación directamente: mandan una `AppCommand` que `App` aplica a la pila de pantallas
o a la barra lateral. Conectar, desconectar y elegir perfil desde el menú o desde el icono pasan por `TunnelShortcuts`
(`shared/src/connection`), con las mismas reglas que la pantalla de Conexión. La barra lateral (completa, en iconos u
oculta, y su ancho) sigue las reglas de `SidebarState` y se guarda con `SidebarSettings` (`shared/src/navigation`).

Los iconos de todas las plataformas salen de `assets/icon/proxyuci.svg` (y `proxyuci-full.svg` para iOS) con
`tools/icons/build-icons.sh`; lo generado está en el repositorio.

## Pruebas

| Dónde | Qué prueba |
|---|---|
| `core/test` | Lógica común, con dobles en memoria de `coreTesting` |
| `core/test@jvm` | Lo propio de la JVM: red real, Wintun, utun, Llavero; `LayersTest` y `CoreGraphTest` |
| `desktopEngine/test` | La ventana y el motor elevado, de punta a punta con un motor falso |
| `shared/test` | View models y borradores |
| `shared/test@jvm` | Capturas de cada pantalla (`snapshots/`), que sirven de referencia visual; `DesktopSnapshotTest`, las del modo escritorio |
| `desktopApp/test` | Las reglas del escritorio: ventana, menú del icono, notificaciones |
| `database/test@jvm`, `database/test@ios` | Room, y en la JVM que el esquema exportado (`database/schemas`, lo escribe KSP al compilar) coincide con el código y que la migración desde la versión 1 llega a él. En Android no hay pruebas locales: ver `database/module.yaml` |

El CI (`.github/workflows/ci.yml`, con los pasos que se repiten en acciones de `.github/actions`: la caché del toolchain y la librería de Tailscale) corre en la JVM las pruebas de `core`, `desktopEngine`, `shared`, `desktopApp` y `database` en Linux, macOS y Windows, más un
trabajo de Windows con el túnel real. `tools/check_docs.py` comprueba que los documentos no apunten a rutas que ya no
existen.
