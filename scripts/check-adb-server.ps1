param([ValidateRange(1,999)][int]$ClientProtocol, [switch]$ReportProtocol)
$ErrorActionPreference = 'Stop'
$client = [System.Net.Sockets.TcpClient]::new()
try {
    $pending = $client.ConnectAsync('127.0.0.1', 5037)
    if (-not $pending.Wait(2000)) { throw 'Timed out inspecting Windows ADB service.' }
    [void]$pending.GetAwaiter().GetResult()
    $stream = $client.GetStream()
    $stream.ReadTimeout = 2000
    $stream.WriteTimeout = 2000
    $request = [Text.Encoding]::ASCII.GetBytes('000chost:version')
    $stream.Write($request, 0, $request.Length)
    $buffer = [byte[]]::new(12)
    $offset = 0
    while ($offset -lt 12) {
        $count = $stream.Read($buffer, $offset, 12 - $offset)
        if ($count -eq 0) { throw 'ADB service closed its handshake.' }
        $offset += $count
    }
    $response = [Text.Encoding]::ASCII.GetString($buffer)
    if ($response -notmatch '^OKAY0004([0-9a-fA-F]{4})$') { throw 'Unrecognized ADB service handshake.' }
    $serverProtocol = [Convert]::ToInt32($Matches[1], 16)
    if ($ReportProtocol) { Write-Output $serverProtocol; exit 0 }
    if ($serverProtocol -ne $ClientProtocol) {
        throw "ADB server uses protocol $serverProtocol, client uses $ClientProtocol; no device command sent. Select the matching client with AICAMERA_ADB."
    }
} catch {
    $cause = $_.Exception
    while ($cause.InnerException) { $cause = $cause.InnerException }
    if ($cause -is [System.Net.Sockets.SocketException] -and $cause.SocketErrorCode -eq [System.Net.Sockets.SocketError]::ConnectionRefused) {
        exit 0
    }
    [Console]::Error.WriteLine($_.Exception.Message)
    exit 2
} finally {
    $client.Dispose()
}
