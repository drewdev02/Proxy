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
# crea el acceso directo cuando corre elevado. Las variables de prueba (TestState.kt) se le pasan como variables de
# entorno del usuario, que es lo que hereda un proceso lanzado así; se borran al terminar.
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
function StartUnelevated([string]$arguments) {
    $command = if ($arguments) { "$Exe $arguments" } else { $Exe }
    & runas.exe /trustlevel:0x20000 $command | Out-Null
}
function Launchers { @(Get-Process ProxyUCI -ErrorAction SilentlyContinue) }

$testVariables = @{ PROXYUCI_TEST_STATE = $state; PROXYUCI_TEST_NOTIFY = "1"; SKIKO_RENDER_API = "SOFTWARE_COMPAT" }
try {
    foreach ($name in $testVariables.Keys) { [Environment]::SetEnvironmentVariable($name, $testVariables[$name], "User") }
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
    StartUnelevated ""
    $started = WaitFor { (LastValue "pantalla") -eq "Connection" } 120
    Check $started "la ventana se abre en Conexión"
    if (-not $started) { throw "La app no llegó a mostrar Conexión; estado: $(StateLines -join ' | ')" }
    Check ((LastValue "aumid") -eq $appId) "el proceso de la ventana tiene la identidad de la app"
    Start-Sleep -Seconds 2
    Shot "01-conexion"

    # 3. El punto de estado en la barra de tareas (sin túnel no lleva punto; se anota si Windows lo admite).
    Note "insignia en la barra de tareas: $(LastValue 'insignia')"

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
        foreach ($step in $keys) {
            $shell.AppActivate("ProxyUCI") | Out-Null
            Start-Sleep -Milliseconds 300
            $shell.SendKeys($step.Keys)
            $screen = $step.Screen
            Check (WaitFor { (LastValue "pantalla") -eq $screen } 10) "$($step.What) (pantalla: $(LastValue 'pantalla'))"
            if ($step.Screen -in "Logs", "Settings") { Shot "02-$($step.Screen.ToLower())" }
        }
    }

    # 5. Una sola instancia: abrirla otra vez trae la primera delante y no deja dos.
    $before = (Launchers).Count
    StartUnelevated ""
    Check (WaitFor { (LastValue "mostrar") -eq "otra instancia" } 30) "abrirla otra vez se lo pide a la que ya está abierta"
    Start-Sleep -Seconds 3
    $after = (Launchers).Count
    Check ($after -eq $before) "sigue habiendo una sola app abierta (antes $before, después $after)"
    Shot "03-segunda-instancia"

    # 6. La notificación de prueba: a quién la atribuye Windows.
    if (WaitFor { (LastValue "notificacion") -eq "enviada" } 20) {
        Start-Sleep -Seconds 3
        Shot "04-notificacion"
        $db = Join-Path $env:LOCALAPPDATA "Microsoft\Windows\Notifications\wpndatabase.db"
        if (Test-Path $db) {
            $copy = Join-Path $OutDir "wpndatabase.db"
            Copy-Item $db $copy -Force
            Get-ChildItem "$db-*" -ErrorAction SilentlyContinue | ForEach-Object { Copy-Item $_.FullName "$copy$($_.Name.Substring((Split-Path $db -Leaf).Length))" -Force }
            $query = @"
import sqlite3, sys
db = sqlite3.connect(sys.argv[1])
rows = db.execute("SELECT h.PrimaryId, n.Payload FROM Notification n JOIN NotificationHandler h ON n.HandlerId = h.RecordId").fetchall()
mine = [r[0] for r in rows if b'prueba del CI' in (r[1] if isinstance(r[1], bytes) else str(r[1]).encode())]
print('; '.join(mine) if mine else 'ninguna')
"@
            $owner = $query | python - $copy
            Note "Windows atribuye la notificación de prueba a: $owner (esperado: $appId)"
            Remove-Item "$copy*" -ErrorAction SilentlyContinue
        } else {
            Note "no hay base de datos de notificaciones en este ejecutor"
        }
    } else {
        Note "la app no llegó a enviar la notificación de prueba (¿sin bandeja?)"
    }
} finally {
    foreach ($name in $testVariables.Keys) { [Environment]::SetEnvironmentVariable($name, $null, "User") }
    Get-Process ProxyUCI, javaw -ErrorAction SilentlyContinue | Stop-Process -Force -ErrorAction SilentlyContinue
    "--- estado anotado por la app"
    StateLines
}

if ($failures.Count -gt 0) { throw "Fallaron $($failures.Count) comprobaciones: $($failures -join '; ')" }
"Todas las comprobaciones pasaron"
