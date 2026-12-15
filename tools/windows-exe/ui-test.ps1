# Prueba ProxyUCI.exe como lo usa una persona en Windows: sin privilegios, con su ventana, su teclado y su bandeja.
#
# Lo que comprueba (falla si no):
#   - La identidad de la app (AppUserModelID) en la autoprueba y en el acceso directo del menú Inicio, que apunta al .exe.
#   - Una sola instancia: abrir el .exe otra vez trae la primera delante y no deja dos.
#   - Los atajos de teclado (Ctrl+2, Ctrl+N, Esc, Ctrl+4, Ctrl+1), si se pudo traer la ventana delante.
# Lo que anota sin fallar, porque depende del escritorio del ejecutor:
#   - Si Windows admite el punto de estado en la barra de tareas.
#   - A quién atribuye Windows la notificación de prueba (en su base de datos de notificaciones).
# Y deja capturas de pantalla en -OutDir, para mirarlas en los artefactos del trabajo.
#
# La app se lanza sin privilegios con `runas /trustlevel:0x20000`: el ejecutor de CI es Administrador, y el arranque no
# crea el acceso directo cuando corre elevado. Un proceso lanzado así no hereda las variables de entorno, así que el modo
# de prueba (TestState.kt) se le pasa con argumentos: --test-state, --test-notify y --software-render.
param(
    [Parameter(Mandatory)][string]$Exe,
    [string]$OutDir = $(Join-Path $(if ($env:RUNNER_TEMP) { $env:RUNNER_TEMP } else { [IO.Path]::GetTempPath() }) "ui-test")
)

$ErrorActionPreference = "Stop"
$Exe = (Resolve-Path $Exe).Path
New-Item -ItemType Directory -Force $OutDir | Out-Null
$OutDir = (Resolve-Path $OutDir).Path
if ("$Exe$OutDir" -match " ") { throw "Las rutas no pueden llevar espacios (runas las partiría): $Exe, $OutDir" }

$appId = "org.uci.proxy.desktop"
$state = Join-Path $OutDir "estado.txt"
$failures = New-Object System.Collections.Generic.List[string]

function Check([bool]$ok, [string]$what) {
    if ($ok) { "OK     $what" } else { "FALLO  $what"; $failures.Add($what) }
}
function Note([string]$what) { "INFO   $what" }
function StateLines { if (Test-Path $state) { @(Get-Content $state) } else { @() } }
function LastValue([string]$key) {
    $line = StateLines | Where-Object { $_ -like "$key=*" } | Select-Object -Last 1
    if ($line) { $line.Substring($key.Length + 1) } else { $null }
}
function WaitFor([scriptblock]$condition, [int]$seconds) {
    $deadline = (Get-Date).AddSeconds($seconds)
    while ((Get-Date) -lt $deadline) {
        if (& $condition) { return $true }
        Start-Sleep -Milliseconds 300
    }
    return [bool](& $condition)
}
function Shot([string]$name) {
    try {
        Add-Type -AssemblyName System.Windows.Forms, System.Drawing
        $bounds = [System.Windows.Forms.SystemInformation]::VirtualScreen
        $bitmap = New-Object System.Drawing.Bitmap $bounds.Width, $bounds.Height
        $graphics = [System.Drawing.Graphics]::FromImage($bitmap)
        $graphics.CopyFromScreen($bounds.Left, $bounds.Top, 0, 0, $bitmap.Size)
        $bitmap.Save((Join-Path $OutDir "$name.png"))
        $graphics.Dispose(); $bitmap.Dispose()
    } catch {
        Note "no se pudo capturar la pantalla ($name): $($_.Exception.Message)"
    }
}
# El rectángulo del botón de la barra de tareas cuyo nombre empieza por $name, o $null (UI Automation).
function TaskbarButton([string]$name) {
    try {
        Add-Type -AssemblyName UIAutomationClient, UIAutomationTypes, System.Drawing
        $automation = [System.Windows.Automation.AutomationElement]
        # Con ::new y no New-Object: New-Object desenvuelve el ControlType y el constructor lo rechaza.
        $tray = $automation::RootElement.FindFirst([System.Windows.Automation.TreeScope]::Children,
            [System.Windows.Automation.PropertyCondition]::new($automation::ClassNameProperty, "Shell_TrayWnd"))
        if (-not $tray) { return $null }
        $buttons = $tray.FindAll([System.Windows.Automation.TreeScope]::Descendants,
            [System.Windows.Automation.PropertyCondition]::new($automation::ControlTypeProperty, [System.Windows.Automation.ControlType]::Button))
        foreach ($button in $buttons) {
            if ($button.Current.Name -like "$name*") {
                $r = $button.Current.BoundingRectangle
                return [System.Drawing.Rectangle]::new([int]$r.X, [int]$r.Y, [int]$r.Width, [int]$r.Height)
            }
        }
    } catch {
        Write-Host "INFO   UI Automation no pudo leer la barra de tareas: $($_.Exception.Message)"
    }
    return $null
}
# Cuántos píxeles del rectángulo de la pantalla son del verde del punto (0x10B981, con margen).
function GreenPixels([System.Drawing.Rectangle]$rect) {
    Add-Type -AssemblyName System.Drawing
    $bitmap = New-Object System.Drawing.Bitmap $rect.Width, $rect.Height
    $graphics = [System.Drawing.Graphics]::FromImage($bitmap)
    $graphics.CopyFromScreen($rect.X, $rect.Y, 0, 0, $bitmap.Size)
    $null = $bitmap.Save((Join-Path $OutDir "boton-barra-de-tareas.png"))
    $count = 0
    for ($x = 0; $x -lt $bitmap.Width; $x++) {
        for ($y = 0; $y -lt $bitmap.Height; $y++) {
            $c = $bitmap.GetPixel($x, $y)
            if ($c.G -gt 140 -and $c.R -lt 80 -and $c.B -gt 90 -and $c.B -lt 170 -and $c.G - $c.B -gt 25) { $count++ }
        }
    }
    $graphics.Dispose(); $bitmap.Dispose()
    return $count
}
function StartUnelevated([string]$arguments) {
    $command = if ($arguments) { "$Exe $arguments" } else { $Exe }
    & runas.exe /trustlevel:0x20000 $command | Out-Null
}
function Launchers { @(Get-Process ProxyUCI -ErrorAction SilentlyContinue) }

$appArguments = "--test-state $state --test-notify --software-render --test-badge CONNECTED"
try {
    "Escritorio interactivo: $([Environment]::UserInteractive)"

    # 1. Identidad: la autoprueba sin privilegios (que además crea el acceso directo).
    $report = Join-Path $OutDir "autoprueba.txt"
    StartUnelevated "--self-test $report"
    $done = WaitFor { (Test-Path $report) -and ((Get-Content $report -TotalCount 1) -eq "OK") } 120
    Check $done "la autoprueba sin privilegios termina con OK"
    if ($done) { Check ((Get-Content $report -Raw) -match "aumid=$([regex]::Escape($appId))") "la app declara su identidad ($appId)" }

    $shortcut = Join-Path ([Environment]::GetFolderPath("Programs")) "ProxyUCI.lnk"
    $hasShortcut = WaitFor { Test-Path $shortcut } 10
    Check $hasShortcut "el acceso directo del menú Inicio existe ($shortcut)"
    if ($hasShortcut) {
        $folder = (New-Object -ComObject Shell.Application).NameSpace((Split-Path $shortcut))
        $item = $folder.ParseName((Split-Path $shortcut -Leaf))
        $shortcutId = $item.ExtendedProperty("System.AppUserModel.ID")
        Check ($shortcutId -eq $appId) "el acceso directo lleva la identidad de la app (tiene «$shortcutId»)"
        $target = (New-Object -ComObject WScript.Shell).CreateShortcut($shortcut).TargetPath
        Check ($target -eq $Exe) "el acceso directo apunta al .exe (apunta a «$target»)"
    }

    # 2. La app, como la abre una persona.
    Remove-Item $state -ErrorAction SilentlyContinue
    StartUnelevated $appArguments
    $started = WaitFor { (LastValue "pantalla") -eq "Connection" } 120
    Check $started "la ventana se abre en Conexión"
    if (-not $started) { throw "La app no llegó a mostrar Conexión; estado: $(StateLines -join ' | ')" }
    Check ((LastValue "aumid") -eq $appId) "el proceso de la ventana tiene la identidad de la app"
    # La notificación de prueba sale unos segundos después de abrir: se captura enseguida, antes de que se vaya.
    $notified = WaitFor { (LastValue "notificacion") -eq "enviada" } 20
    Start-Sleep -Milliseconds 1500
    Shot "01-conexion-y-notificacion"

    # 3. El punto de estado en la barra de tareas: --test-badge CONNECTED lo pone en verde. La app anota si lo pudo
    #    poner; luego se busca el botón de ProxyUCI en la barra con UI Automation y se cuentan sus píxeles verdes.
    Check (WaitFor { (LastValue "insignia") -eq "CONNECTED" } 15) "la app pone el punto en su botón de la barra de tareas (anotó: $(LastValue 'insignia'))"
    # Una función de PowerShell devuelve todo lo que escribe, no solo lo de return: se queda el rectángulo.
    $button = $null
    foreach ($attempt in 1..5) {
        $button = @(TaskbarButton "ProxyUCI") | Where-Object { $_ -is [System.Drawing.Rectangle] } | Select-Object -First 1
        if ($button) { break }
        Start-Sleep -Seconds 1
    }
    if (-not $button) {
        Note "no se encontró el botón de ProxyUCI en la barra de tareas: el punto no se puede mirar"
    } else {
        $green = @(GreenPixels $button) | Where-Object { $_ -is [int] } | Select-Object -Last 1
        Note "botón de la barra de tareas en $($button.X),$($button.Y) ($($button.Width)x$($button.Height)): $green píxeles verdes"
        Check ($green -ge 12) "el punto verde se ve en el botón de la barra de tareas ($green píxeles verdes)"
    }

    # 4. Atajos de teclado, si se puede traer la ventana delante.
    $shell = New-Object -ComObject WScript.Shell
    $activated = $shell.AppActivate("ProxyUCI")
    if (-not $activated) {
        Note "no se pudo traer la ventana delante: los atajos no se pueden probar en este ejecutor"
    } else {
        $keys = @(
            @{ Keys = "^2"; Screen = "Logs"; What = "Ctrl+2 abre Registros" },
            @{ Keys = "^n"; Screen = "ProfileEditor"; What = "Ctrl+N abre un perfil nuevo" },
            @{ Keys = "{ESC}"; Screen = "Logs"; What = "Esc vuelve atrás" },
            @{ Keys = "^4"; Screen = "Settings"; What = "Ctrl+4 abre Ajustes" },
            @{ Keys = "^1"; Screen = "Connection"; What = "Ctrl+1 vuelve a Conexión" }
        )
        # Si la pulsación no cambia la pantalla se trae la ventana delante y se repite una vez: en el ejecutor, a veces la
        # ventana aún no tiene el foco cuando llega la tecla. Se anota, para que un fallo de verdad no pase inadvertido.
        foreach ($step in $keys) {
            $screen = $step.Screen
            $changed = $false
            foreach ($attempt in 1, 2) {
                $shell.AppActivate("ProxyUCI") | Out-Null
                Start-Sleep -Milliseconds (300 * $attempt)
                $shell.SendKeys($step.Keys)
                if (WaitFor { (LastValue "pantalla") -eq $screen } 8) { $changed = $true; break }
            }
            $retried = if ($changed -and $attempt -eq 2) { ", al segundo intento" } else { "" }
            Check $changed "$($step.What) (pantalla: $(LastValue 'pantalla')$retried)"
            if ($step.Screen -in "Logs", "Settings") { Shot "02-$($step.Screen.ToLower())" }
        }
    }

    # 5. Una sola instancia: abrirla otra vez trae la primera delante y no deja dos.
    $before = (Launchers).Count
    StartUnelevated $appArguments
    Check (WaitFor { (LastValue "mostrar") -eq "otra instancia" } 30) "abrirla otra vez se lo pide a la que ya está abierta"
    Start-Sleep -Seconds 3
    $after = (Launchers).Count
    Check ($after -eq $before) "sigue habiendo una sola app abierta (antes $before, después $after)"
    Shot "03-segunda-instancia"

    # 6. La notificación de prueba: a quién la atribuye Windows. Se listan los dueños de todas las notificaciones que
    #    guarda Windows (no solo la nuestra, por si el texto se guarda en otra codificación).
    if ($notified) {
        $db = Join-Path $env:LOCALAPPDATA "Microsoft\Windows\Notifications\wpndatabase.db"
        if (Test-Path $db) {
            $copy = Join-Path $OutDir "wpndatabase.db"
            Copy-Item $db $copy -Force
            foreach ($suffix in "-wal", "-shm") { if (Test-Path "$db$suffix") { Copy-Item "$db$suffix" "$copy$suffix" -Force } }
            $query = @'
import sqlite3, sys
db = sqlite3.connect(sys.argv[1])
rows = db.execute("SELECT h.PrimaryId, n.Payload FROM Notification n JOIN NotificationHandler h ON n.HandlerId = h.RecordId").fetchall()
def text(payload):
    raw = payload if isinstance(payload, bytes) else str(payload).encode()
    return raw.decode("utf-8", "ignore") + raw.decode("utf-16-le", "ignore")
owners = sorted({r[0] for r in rows})
ours = sorted({r[0] for r in rows if "prueba del CI" in text(r[1])})
print("con nuestra notificación: " + (", ".join(ours) or "ninguna") + " | todas: " + (", ".join(owners) or "ninguna"))
'@
            $owner = $query | python - $copy
            Note "Windows guarda la notificación de prueba como de: $owner (esperado: $appId)"
            Remove-Item "$copy*" -ErrorAction SilentlyContinue
        } else {
            Note "no hay base de datos de notificaciones en este ejecutor"
        }
    } else {
        Note "la app no llegó a enviar la notificación de prueba (¿sin bandeja?)"
    }
} finally {
    Get-Process ProxyUCI, javaw -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue
    "--- estado anotado por la app"
    StateLines
}

if ($failures.Count -gt 0) { throw "Fallaron $($failures.Count) comprobaciones: $($failures -join '; ')" }
"Todas las comprobaciones pasaron"
