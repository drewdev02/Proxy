# 0009. Lo que Java no da en macOS, con AppKit por JNA

Estado: aceptada
Fecha: 2026-12-14

## Contexto

Dos cosas que una app de macOS debe tener no se pueden hacer con lo que ofrecen Java y Compose Desktop:

- **El botón de la barra lateral junto a los botones de la ventana**, donde lo ponen Finder y Mail y donde lo piden las
  Human Interface Guidelines. La ventana dibuja su contenido por debajo de una barra de título transparente, y macOS se
  queda los clics de esa franja para arrastrar la ventana: no le llegan a Java ([JDK-6491619](https://bugs.openjdk.org/browse/JDK-6491619)).
  Solo el runtime de JetBrains (JBR) tiene una barra de título propia que lo resuelve.
- **Las notificaciones.** `TrayIcon.displayMessage` usa `UNUserNotificationCenter` desde JDK 16, pero cuando macOS no las
  permite no dice por qué: el aviso se pierde sin rastro.

La app ya usa JNA para Windows (la barra de título con `dwmapi`) y para el motor.

## Decisión

Se habla con AppKit directamente por JNA, en dos clases de `desktopApp`:

- `MacToolbar.kt` (`MacSidebarToolbar`): le pone a la ventana una `NSToolbar` unificada con un `NSToolbarItem` del
  sistema (símbolo `sidebar.left`). La app deja libre arriba el alto que mide la barra en la ventana.
- `MacNotifications.kt`: pide permiso y envía avisos con `UNUserNotificationCenter`, deja en el registro lo que contesta
  macOS y, con un delegado, los muestra también con la app delante.

Reglas para este código:

- `objc_msgSend` se declara con **aridad fija**, una sobrecarga por forma de llamada: en Apple Silicon una función
  variádica pasa los argumentos por la pila y no por los registros, y la llamada llega mal.
- Todo lo de AppKit corre en su **hilo principal** (`dispatch_async_f` sobre `_dispatch_main_q`), que en Java no es el de
  Swing.
- Las funciones que AppKit llama más tarde (métodos de clases creadas en tiempo de ejecución, bloques) se guardan en
  campos: si el recolector se las llevara, AppKit saltaría a memoria liberada.
- Si algo falla, **la app sigue como sin ello**: el botón vuelve a dibujarse dentro de la barra lateral y las
  notificaciones no se envían, y queda dicho en el registro.

## Descartado

- **El runtime de JetBrains (JBR).** Resuelve la barra de título, pero ata la app a otro JDK, con sus propias versiones y
  su recorte con `jlink`, solo por un botón.
- **Un ayudante nativo en Swift.** Sería lo más limpio para AppKit, pero añade otro lenguaje y otra compilación al
  proyecto (como ya pasa con Go para Tailscale), y otra pieza que firmar.
- **Quedarse con lo de Java.** El botón dentro de la barra lateral no es lo que pide Apple, y las notificaciones fallaban
  sin que se pudiera saber por qué.

## Consecuencias

- Es código frágil: depende de nombres de clases y métodos de AppKit y de cómo JNA pasa los argumentos. Una versión nueva
  de macOS o de Java puede romperlo, y el respaldo lo deja en «sin el botón nativo» o «sin notificaciones», no en un
  fallo de la app.
- No se ha probado en un Mac con Intel.
- Con la app firmada solo en local (firma *ad hoc*), macOS contesta «Notifications are not allowed for this application».
  Queda por comprobar con la firma de Apple Developer.
