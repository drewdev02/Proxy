# 0008. El aspecto de escritorio como un modo del tema

Estado: aceptada
Fecha: 2026-12-14

## Contexto

La interfaz de `shared` se diseñó para el móvil: la onda de Material al pulsar, áreas de toque de 48 dp, texto de 14 a
16 sp, campos de 56 dp y navegación con barra inferior o una franja de iconos. En la app de escritorio todo eso se nota
ajeno: en macOS los controles miden unos 22 a 32 pt, el texto normal va a 13 pt, nada reacciona con una onda y la
navegación es una barra lateral como la del Finder. Las Human Interface Guidelines piden además un anillo de foco al
moverse con el teclado y que los botones de solo icono digan qué hacen.

Las pantallas son las mismas en todas las plataformas y usan casi solo los componentes `Uci*`.

## Decisión

`ProxyUciTheme(desktop = true)`, que solo activa la app de escritorio, cambia cómo se comportan y miden los componentes:

- La interacción: sin la onda de Material (`LocalRippleConfiguration` a null) y con `DesktopIndication`, un velo al pasar
  el ratón y al pulsar, y un anillo del color de acento con el foco del teclado. Sin el área de toque mínima de 48 dp.
- La escala de letra de macOS (`proxyUciDesktopTypography`) y, si la app la pasa, otra familia (`uiFont`): en macOS, la
  del sistema, pedida como `.AppleSystemUIFont`.
- Los componentes `Uci*` leen `ProxyUciTheme.desktop` y ajustan su tamaño (botones, filas, interruptores) o cambian de
  pieza donde Material no baja de cierto tamaño (`DesktopFieldBox` para los campos, la alerta de macOS en
  `UciConfirmDialog`).
- `UciNavigationScaffold` usa la barra lateral de escritorio (`UciSidebar.kt`), con sus reglas en `SidebarState`.
- Lo que solo tiene sentido con ratón (`scrollIndicator`, `UciContextMenuArea`) no hace nada fuera del modo escritorio.

Android e iOS no pasan el parámetro y no cambian. Las capturas del móvil siguen siendo las mismas, y `DesktopSnapshotTest`
guarda las del escritorio.

## Descartado

- **Pantallas de escritorio aparte.** Duplicaría cada pantalla para cambiar tamaños y reacciones, y las dos copias se
  separarían con el tiempo.
- **Comprobar la plataforma dentro de cada componente.** Las pruebas de capturas, que corren en la JVM, no podrían dibujar
  el aspecto del móvil, y las vistas previas tampoco.
- **Swing o los controles nativos de cada sistema.** Toda la interfaz es Compose; mezclar dos sistemas de controles en la
  misma ventana sería más difícil de mantener y no se vería igual en macOS y en Windows.

## Consecuencias

- Un componente nuevo tiene que pensar sus dos tallas. Si usa un control de Material, tiene que poner `desktopIndication`
  con su forma: con la onda desactivada, sin él no reaccionaría al ratón.
- Las pantallas casi no cambian: la diferencia vive en el tema y en los componentes.
- La comparación de capturas tolera un pequeño porcentaje de píxeles distintos: un cambio pequeño en escritorio (un botón
  nuevo) puede pasar sin regenerar las referencias. Hay que regenerarlas y mirarlas cuando se cambia algo a propósito.
