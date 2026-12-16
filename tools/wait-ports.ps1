# Espera a que algo escuche en cada puerto de 127.0.0.1, sin pasar de -TimeoutSeconds en total. Para los servidores de
# prueba que el CI arranca en segundo plano en Windows: en vez de una espera fija, se sigue en cuanto están listos.
param(
    [Parameter(Mandatory)] [int[]] $Ports,
    [int] $TimeoutSeconds = 30
)
$deadline = (Get-Date).AddSeconds($TimeoutSeconds)
foreach ($port in $Ports) {
    while ($true) {
        $client = New-Object System.Net.Sockets.TcpClient
        try {
            $client.Connect("127.0.0.1", $port)
            break
        } catch {
            if ((Get-Date) -gt $deadline) { throw "Nada escucha en el puerto $port tras $TimeoutSeconds s" }
        } finally {
            $client.Dispose()
        }
        Start-Sleep -Milliseconds 200
    }
}
