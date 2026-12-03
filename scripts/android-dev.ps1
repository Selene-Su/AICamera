#requires -Version 5.1
<#
.SYNOPSIS
Build, install and inspect the Android camera application.
.EXAMPLE
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\android-dev.ps1 -Action Build
.EXAMPLE
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\android-dev.ps1 -Action Doctor
.EXAMPLE
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\android-dev.ps1 -Action Install -ApkPath .\artifacts\docker\<timestamp>\app-debug.apk
.NOTES
Does not replace the Android SDK, change machine environment variables, grant
phone permissions, clear Logcat, uninstall the application, or restart ADB.
Each invocation preserves evidence under artifacts/android/<timestamp>/.
#>
[CmdletBinding()]
param(
    [ValidateSet('Doctor', 'Build', 'Install', 'Launch', 'Screenshot', 'Logs', 'Inspect')]
    [string]$Action = 'Doctor',
    [string]$AdbPath,
    [string]$JavaHome,
    [string]$Serial,
    [string]$ApkPath,
    [string]$ConfigPath = '',
    [string]$OutputDirectory,
    [ValidateRange(30, 3600)][int]$BuildTimeoutSeconds = 900
)

Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$script:ScriptsDirectory = $PSScriptRoot
if (-not $script:ScriptsDirectory) { $script:ScriptsDirectory = Split-Path $MyInvocation.MyCommand.Path -Parent }
$script:ProjectRoot = Split-Path $script:ScriptsDirectory -Parent
if (-not $ConfigPath) { $ConfigPath = Join-Path $script:ScriptsDirectory 'android.local.psd1' }
$script:Package = 'com.example.ai_camera'
$script:Component = "$($script:Package)/.MainActivity"
$script:RunId = Get-Date -Format 'yyyyMMdd-HHmmss-fff'
if (-not $OutputDirectory) {
    $OutputDirectory = Join-Path $script:ProjectRoot "artifacts\android\$($script:RunId)"
}
$script:Output = [IO.Path]::GetFullPath($OutputDirectory)
New-Item -ItemType Directory -Path $script:Output -Force | Out-Null
$script:CommandLog = Join-Path $script:Output 'commands.log'
$script:SelectedSerial = $null
$script:AppPid = $null
$script:AdbValidated = $false
$script:Summary = [ordered]@{
    action = $Action; startedAt = (Get-Date).ToString('o'); success = $false
    artifacts = $script:Output; package = $script:Package
    screenshots = @()
}

function Write-Utf8([string]$Path, [string]$Text) {
    [IO.File]::WriteAllText($Path, $Text, (New-Object Text.UTF8Encoding($false)))
}

function Write-CommandLog([string]$Text) {
    [IO.File]::AppendAllText($script:CommandLog, $Text + [Environment]::NewLine,
        (New-Object Text.UTF8Encoding($false)))
}

function ConvertTo-NativeArgument([AllowEmptyString()][string]$Value) {
    $escaped = [regex]::Replace($Value, '(\\*)"', '$1$1\"')
    $escaped = [regex]::Replace($escaped, '(\\+)$', '$1$1')
    return '"' + $escaped + '"'
}

function Invoke-Native {
    param(
        [Parameter(Mandatory = $true)][string]$FilePath,
        [string[]]$Arguments = @(),
        [int]$TimeoutSeconds = 30,
        [hashtable]$Environment = @{},
        [switch]$AllowFailure,
        [string]$RawArguments
    )
    $psi = New-Object Diagnostics.ProcessStartInfo
    $psi.FileName = $FilePath
    $psi.Arguments = if ($PSBoundParameters.ContainsKey('RawArguments')) { $RawArguments } else {
        ($Arguments | ForEach-Object { ConvertTo-NativeArgument $_ }) -join ' '
    }
    $psi.WorkingDirectory = $script:ProjectRoot
    $psi.UseShellExecute = $false
    $psi.CreateNoWindow = $true
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    $psi.StandardOutputEncoding = New-Object Text.UTF8Encoding($false)
    $psi.StandardErrorEncoding = New-Object Text.UTF8Encoding($false)
    foreach ($key in $Environment.Keys) { $psi.EnvironmentVariables[$key] = $Environment[$key] }
    Write-CommandLog ("`r`n[{0}] {1} {2}" -f (Get-Date).ToString('o'), $FilePath, $psi.Arguments)
    $process = New-Object Diagnostics.Process
    $process.StartInfo = $psi
    try {
        if (-not $process.Start()) { throw "Failed to start $FilePath" }
        # Read both pipes concurrently, including for legacy ADB. Never use
        # PowerShell binary redirection for screenshots.
        $stdoutTask = $process.StandardOutput.ReadToEndAsync()
        $stderrTask = $process.StandardError.ReadToEndAsync()
        if (-not $process.WaitForExit($TimeoutSeconds * 1000)) {
            # Kill only this invocation's process tree, never an existing ADB
            # server or another Gradle invocation.
            & "$env:SystemRoot\System32\taskkill.exe" /PID $process.Id /T /F 2>&1 | Out-Null
            Write-CommandLog "TIMEOUT after $TimeoutSeconds seconds"
            throw "Timed out after ${TimeoutSeconds}s: $FilePath. See $script:CommandLog"
        }
        if (-not $stdoutTask.Wait(5000) -or -not $stderrTask.Wait(5000)) {
            throw "Output pipe did not close: $FilePath. See $script:CommandLog"
        }
        $result = [pscustomobject]@{
            ExitCode = $process.ExitCode; StdOut = $stdoutTask.Result; StdErr = $stderrTask.Result
        }
        Write-CommandLog ("exit={0}`r`n{1}{2}" -f $result.ExitCode, $result.StdOut, $result.StdErr)
        if ($result.ExitCode -ne 0 -and -not $AllowFailure) {
            $detail = ($result.StdErr + $result.StdOut).Trim()

            if ($detail.Length -gt 1500) { $detail = $detail.Substring($detail.Length - 1500) }
            throw "Native command failed (exit $($result.ExitCode)): $FilePath`n$detail"
        }
        return $result
    } finally { $process.Dispose() }
}

function Read-AdbProtocolVersion {
    # host:version is a read-only ADB server protocol request. Unlike starting
    # an adb client, it cannot replace/restart an incompatible server.
    $client = New-Object Net.Sockets.TcpClient
    try {
        $connect = $client.ConnectAsync('127.0.0.1', 5037)
        try {
            if (-not $connect.Wait(1000)) { throw 'Timed out inspecting the existing ADB server on localhost:5037.' }
            [void]$connect.GetAwaiter().GetResult()
        } catch {
            $base = $_.Exception.GetBaseException()
            if ($base -is [Net.Sockets.SocketException] -and $base.SocketErrorCode -eq [Net.Sockets.SocketError]::ConnectionRefused) {
                return $null
            }
            throw
        }
        $stream = $client.GetStream()
        $stream.ReadTimeout = 1500
        $stream.WriteTimeout = 1500
        $request = [Text.Encoding]::ASCII.GetBytes('000chost:version')
        $stream.Write($request, 0, $request.Length)
        $response = New-Object byte[] 12
        $offset = 0
        while ($offset -lt $response.Length) {
            $read = $stream.Read($response, $offset, $response.Length - $offset)
            if ($read -le 0) { throw 'ADB server closed the version handshake unexpectedly.' }
            $offset += $read
        }
        $text = [Text.Encoding]::ASCII.GetString($response)
        if ($text -notmatch '^OKAY0004([0-9a-fA-F]{4})$') { throw "Unrecognized ADB server version response: $text" }
        return [Convert]::ToInt32($Matches[1], 16)
    } finally { $client.Dispose() }
}

function Assert-AdbServer {
    # Merely invoking an incompatible adb client can restart the existing
    # server. Inspect before every invocation, even though we never request a
    # server restart ourselves.
    $pathUnavailable = $false
    foreach ($adbProcess in @(Get-Process -Name adb -ErrorAction SilentlyContinue)) {
        $serverPath = $null
        try { $serverPath = $adbProcess.Path } catch { }
        if (-not $serverPath) {
            $pathUnavailable = $true
            continue
        }
        if (-not [string]::Equals([IO.Path]::GetFullPath($serverPath), $script:AdbPath,
                [StringComparison]::OrdinalIgnoreCase)) {
            throw "Conflicting running ADB: $serverPath. Pinned client: $script:AdbPath. Stopped before an automatic client/server version switch; preserve or reconcile the existing scrcpy session first."
        }
    }
    $protocol = Read-AdbProtocolVersion
    if ($null -ne $protocol -and $protocol -ne 40) {
        throw "Existing ADB server uses protocol $protocol, expected 40. Stopped before the legacy client could automatically restart it; preserve or reconcile the current scrcpy session first."
    }
    if ($pathUnavailable -and $null -eq $protocol) {
        throw 'Cannot inspect a running adb executable or confirm its server protocol. No ADB command was sent.'
    }
}

function Initialize-Adb {
    if ($env:ADB_SERVER_SOCKET -or ($env:ANDROID_ADB_SERVER_PORT -and $env:ANDROID_ADB_SERVER_PORT -ne '5037')) {
        throw 'Custom ADB server environment detected. This script inspects localhost:5037 before any ADB command; run it without ADB_SERVER_SOCKET or a non-default ANDROID_ADB_SERVER_PORT.'
    }
    if (-not $script:AdbPath -or -not (Test-Path -LiteralPath $script:AdbPath -PathType Leaf)) {
        throw 'Set -AdbPath or scripts/android.local.psd1 to the existing standalone ADB 1.0.40 executable.'
    }
    $script:AdbPath = [IO.Path]::GetFullPath($script:AdbPath)
    Assert-AdbServer
    $version = Invoke-Native -FilePath $script:AdbPath -Arguments @('version') -TimeoutSeconds 10
    if (($version.StdOut + $version.StdErr) -notmatch 'Android Debug Bridge version 1\.0\.40\b') {
        throw "Expected the confirmed ADB 1.0.40; refused $script:AdbPath. No device command was sent."
    }
    $script:AdbValidated = $true
    $script:Summary.adbPath = $script:AdbPath
    $script:Summary.adbVersion = $version.StdOut.Trim()
    Write-Host $version.StdOut.Trim()
}

function Invoke-Adb {
    param([string[]]$Arguments, [int]$TimeoutSeconds = 30, [switch]$AllowFailure, [switch]$NoSerial)
    if (-not $script:AdbValidated) { throw 'ADB has not been validated.' }
    Assert-AdbServer
    $deviceArguments = @()
    if (-not $NoSerial) {
        if (-not $script:SelectedSerial) { throw 'No authorized device has been selected.' }
        $deviceArguments += @('-s', $script:SelectedSerial)
    }
    $deviceArguments += $Arguments
    return Invoke-Native -FilePath $script:AdbPath -Arguments $deviceArguments -TimeoutSeconds $TimeoutSeconds -AllowFailure:$AllowFailure
}

function Select-Device {
    $listing = Invoke-Adb -Arguments @('devices', '-l') -NoSerial
    Write-Utf8 (Join-Path $script:Output 'devices.txt') $listing.StdOut
    Write-Host $listing.StdOut.Trim()
    $devices = @()
    foreach ($line in ($listing.StdOut -split '\r?\n')) {
        if ($line -match '^(\S+)\s+(device|unauthorized|offline|recovery|sideload|bootloader)\b(.*)$') {
            $devices += [pscustomobject]@{ Serial = $Matches[1]; State = $Matches[2]; Details = $Matches[3].Trim() }
        }
    }
    $script:Summary.devices = @($devices)
    if ($script:RequestedSerial) {
        $matchesSerial = @($devices | Where-Object { $_.Serial -eq $script:RequestedSerial })
        if ($matchesSerial.Count -ne 1) { throw "Requested device $script:RequestedSerial is not connected." }
        $selected = $matchesSerial[0]
    } else {
        if ($devices.Count -eq 0) { throw 'No ADB device connected. Connect the phone, unlock it, enable USB debugging, and approve the RSA prompt if shown.' }
        if ($devices.Count -ne 1) { throw 'Multiple ADB devices are connected. Select one explicitly with -Serial.' }
        $selected = $devices[0]
    }
    if ($selected.State -eq 'unauthorized') { throw "Device $($selected.Serial) is unauthorized. Unlock the phone and approve the USB debugging RSA prompt." }
    if ($selected.State -ne 'device') { throw "Device $($selected.Serial) is $($selected.State). Reconnect or unlock it before retrying." }
    $script:SelectedSerial = $selected.Serial
    $script:Summary.serial = $selected.Serial
    $model = Invoke-Adb -Arguments @('shell', 'getprop', 'ro.product.model')
    $sdk = Invoke-Adb -Arguments @('shell', 'getprop', 'ro.build.version.sdk')
    $script:Summary.deviceModel = $model.StdOut.Trim()
    $script:Summary.deviceApi = $sdk.StdOut.Trim()
}

function Get-JavaEnvironment {
    if (-not $script:JavaHome) { throw 'Set -JavaHome or scripts/android.local.psd1 to the existing JDK 25 home.' }
    $java = Join-Path $script:JavaHome 'bin\java.exe'
    if (-not (Test-Path -LiteralPath $java -PathType Leaf)) { throw "JDK executable is missing: $java" }
    $script:Summary.javaHome = $script:JavaHome
    return @{ JAVA_HOME = $script:JavaHome; PATH = (Join-Path $script:JavaHome 'bin') + ';' + $env:PATH }
}

function Invoke-Gradle([string]$Task, [string]$LogName) {
    $javaEnvironment = Get-JavaEnvironment
    $wrapper = Join-Path $script:ProjectRoot 'gradlew.bat'
    # cmd.exe is used only for the project's batch wrapper. Task values are
    # constants owned by this script, never input interpolated into a shell.
    $command = '/d /s /c ""' + $wrapper + '" ' + $Task + ' --console=plain"'
    $result = Invoke-Native -FilePath "$env:SystemRoot\System32\cmd.exe" -RawArguments $command -Environment $javaEnvironment -TimeoutSeconds $BuildTimeoutSeconds -AllowFailure
    $combined = $result.StdOut + $result.StdErr
    Write-Utf8 (Join-Path $script:Output $LogName) $combined
    # Some file-access/encryption failures can dump large amounts of binary
    # data into compiler diagnostics. Preserve the full evidence on disk,
    # while keeping console output bounded and stripping control characters.
    $limit = if ($result.ExitCode -ne 0) { 3000 } else { 6000 }
    $tail = if ($combined.Length -gt $limit) { $combined.Substring($combined.Length - $limit) } else { $combined }
    $tail = [regex]::Replace($tail, '[\x00-\x08\x0B\x0C\x0E-\x1F\x7F]', '?')
    $tail = [regex]::Replace($tail, '\uFFFD{4,}', '[unreadable output]')
    if ($combined.Length -gt $limit) { Write-Host "Showing the last $limit characters. Full output: $(Join-Path $script:Output $LogName)" }
    if ($tail.Trim()) { Write-Host $tail.Trim() }
    if ($result.ExitCode -ne 0) {
        $hint = ''
        if ($combined -match '%TSD-Header') {
            $script:Summary.failureKind = 'build-tool-file-access'
            $hint = ' Transparent-encryption header %TSD-Header was read as file content. The existing build tools need file-read authorization in the organization transparent-encryption policy (java.exe, javac.exe, jar.exe, aapt2.exe, and Gradle workers). Ask the policy administrator to authorize those developer tools, then rerun Build with the existing JDK and SDK.'
            $script:Summary.failureHint = $hint.Trim()
        }
        throw "Gradle failed with exit $($result.ExitCode). See $LogName in $script:Output.$hint"
    }
}

function Build-App {
    $script:Summary.phase = 'Build'
    Write-Host 'Building Debug APK with the existing Gradle wrapper and SDK...'
    Invoke-Gradle ':app:assembleDebug' 'build.log'
    $apk = Join-Path $script:ProjectRoot 'app\build\outputs\apk\debug\app-debug.apk'
    if (-not (Test-Path -LiteralPath $apk -PathType Leaf)) { throw "Gradle finished but APK is missing: $apk" }
    $script:Summary.apk = $apk
    $script:Summary.apkSha256 = (Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash
    Write-Host "APK: $apk"
}

function Install-App {
    $script:Summary.phase = 'Install'
    $apk = if ($ApkPath) { [IO.Path]::GetFullPath($ApkPath) } else {
        Join-Path $script:ProjectRoot 'app\build\outputs\apk\debug\app-debug.apk'
    }
    if (-not (Test-Path -LiteralPath $apk -PathType Leaf)) {
        throw "Debug APK is missing: $apk. Run Build first, or use -Action Install -ApkPath with an existing APK."
    }
    $script:Summary.apk = $apk
    $script:Summary.apkSha256 = (Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash
    $result = Invoke-Adb -Arguments @('install', '-r', $apk) -TimeoutSeconds 120 -AllowFailure
    Write-Utf8 (Join-Path $script:Output 'install.log') ($result.StdOut + $result.StdErr)
    if ($result.ExitCode -ne 0 -or ($result.StdOut + $result.StdErr) -notmatch '(?m)^Success\s*$') {
        throw "Install failed (exit $($result.ExitCode)) or did not report Success. Check the phone for the Xiaomi USB installation authorization prompt and inspect install.log."
    }
    $script:Summary.installed = $true
    Write-Host $result.StdOut.Trim()
}

function Update-AppPid {
    $result = Invoke-Adb -Arguments @('shell', 'pidof', $script:Package) -AllowFailure
    $script:AppPid = $null
    if ($result.StdOut.Trim() -match '^\d+(?:\s+\d+)*$') { $script:AppPid = ($result.StdOut.Trim() -split '\s+')[0] }
}

function Launch-App {
    Invoke-Adb -Arguments @('shell', 'am', 'force-stop', $script:Package) | Out-Null
    $result = Invoke-Adb -Arguments @('shell', 'am', 'start', '-W', '-n', $script:Component) -TimeoutSeconds 45
    Write-Utf8 (Join-Path $script:Output 'launch.log') ($result.StdOut + $result.StdErr)
    if (($result.StdOut + $result.StdErr) -match '(?im)(^Error:|Exception|Status:\s*(?!ok)\S+)') {
        throw 'Android did not launch the activity successfully. See launch.log.'
    }
    Update-AppPid
    if (-not $script:AppPid) { throw 'App process is not running after launch. Collect -Action Logs for crash details.' }
    $script:Summary.appPid = $script:AppPid
    Write-Host $result.StdOut.Trim()
}

function Get-AppLog {
    param([switch]$AllTags)
    if (-not $script:AppPid) { Update-AppPid }
    if (-not $script:AppPid) { return '' }
    $arguments = @('logcat', '-d', '-v', 'threadtime', '--pid', $script:AppPid)
    if (-not $AllTags) { $arguments += @('-s', 'AICamera:I', 'AndroidRuntime:E') }
    $result = Invoke-Adb -Arguments $arguments
    return $result.StdOut
}

function Save-Logs {
    $log = Invoke-Adb -Arguments @('logcat', '-d', '-v', 'threadtime', '-s', 'AICamera:I', 'AndroidRuntime:E')
    Write-Utf8 (Join-Path $script:Output 'logcat.txt') $log.StdOut
    Write-Utf8 (Join-Path $script:Output 'app-logcat.txt') (Get-AppLog -AllTags)
    $crash = Invoke-Adb -Arguments @('logcat', '-b', 'crash', '-d', '-v', 'threadtime') -AllowFailure
    Write-Utf8 (Join-Path $script:Output 'crash-logcat.txt') ($crash.StdOut + $crash.StdErr)
    foreach ($entry in @(
        @{ Args = @('shell', 'dumpsys', 'activity', 'activities'); Name = 'activities.txt' },
        @{ Args = @('shell', 'dumpsys', 'package', $script:Package); Name = 'package.txt' },
        @{ Args = @('shell', 'wm', 'size'); Name = 'display-size.txt' },
        @{ Args = @('shell', 'wm', 'density'); Name = 'display-density.txt' }
    )) {
        $result = Invoke-Adb -Arguments $entry.Args -AllowFailure
        Write-Utf8 (Join-Path $script:Output $entry.Name) ($result.StdOut + $result.StdErr)
    }
}

function Inspect-Device {
    foreach ($entry in @(
        @{ Args = @('shell', 'getprop', 'ro.product.model'); Name = 'model.txt' },
        @{ Args = @('shell', 'getprop', 'ro.build.version.release'); Name = 'android-release.txt' },
        @{ Args = @('shell', 'getprop', 'ro.build.version.sdk'); Name = 'android-api.txt' },
        @{ Args = @('shell', 'getprop', 'ro.product.cpu.abi'); Name = 'abi.txt' },
        @{ Args = @('shell', 'pm', 'list', 'features'); Name = 'device-features.txt' },
        @{ Args = @('shell', 'dumpsys', '-l'); Name = 'services.txt' }
    )) {
        $result = Invoke-Adb -Arguments $entry.Args -AllowFailure
        Write-Utf8 (Join-Path $script:Output $entry.Name) ($result.StdOut + $result.StdErr)
    }
    $script:Summary.inspectionCompleted = $true
}

function Save-Screenshot([string]$Name = 'screen') {
    $remote = "/sdcard/aicamera-environment-$($script:RunId)-$Name.png"
    $local = Join-Path $script:Output "$Name.png"
    Invoke-Adb -Arguments @('shell', 'screencap', '-p', $remote) | Out-Null
    Invoke-Adb -Arguments @('pull', $remote, $local) | Out-Null
    if (-not (Test-Path -LiteralPath $local -PathType Leaf) -or (Get-Item -LiteralPath $local).Length -lt 8) {
        throw 'Screenshot file is missing or empty.'
    }
    $bytes = [IO.File]::ReadAllBytes($local)
    if ([BitConverter]::ToString($bytes, 0, 8) -ne '89-50-4E-47-0D-0A-1A-0A') {
        throw 'Screenshot is not a valid PNG. No binary stdout redirection was used.'
    }
    Add-Type -AssemblyName System.Drawing
    $image = [Drawing.Image]::FromFile($local)
    try {
        if ($image.Width -le 0 -or $image.Height -le 0) { throw 'Screenshot has invalid dimensions.' }
        $script:Summary.screenshots += [ordered]@{ path = $local; width = $image.Width; height = $image.Height }
    } finally { $image.Dispose() }
    Write-Host "Screenshot: $local"
    return $local
}

function Save-Ui([string]$Name = 'ui') {
    $remote = "/sdcard/aicamera-environment-$($script:RunId)-$Name.xml"
    $local = Join-Path $script:Output "$Name.xml"
    $dump = Invoke-Adb -Arguments @('shell', 'uiautomator', 'dump', $remote) -TimeoutSeconds 30
    if (($dump.StdOut + $dump.StdErr) -match '(?i)ERROR:') { throw "UI hierarchy dump failed: $($dump.StdOut) $($dump.StdErr)" }
    Invoke-Adb -Arguments @('pull', $remote, $local) | Out-Null
    return [xml](Get-Content -LiteralPath $local -Raw -Encoding UTF8)
}

$failure = $null
try {
    if ($PSBoundParameters.ContainsKey('ApkPath') -and ($Action -ne 'Install' -or -not $ApkPath.Trim())) {
        throw '-ApkPath requires -Action Install and a nonempty APK path. Build always uses its own output path.'
    }
    $config = @{}
    if (Test-Path -LiteralPath $ConfigPath -PathType Leaf) { $config = Import-PowerShellDataFile -LiteralPath $ConfigPath }
    $script:AdbPath = if ($AdbPath) { $AdbPath } elseif ($config.ContainsKey('AdbPath')) { [string]$config.AdbPath } else { '' }
    $script:JavaHome = if ($JavaHome) { $JavaHome } elseif ($config.ContainsKey('JavaHome')) { [string]$config.JavaHome } else { $env:JAVA_HOME }
    $script:RequestedSerial = if ($Serial) { $Serial } elseif ($config.ContainsKey('Serial')) { [string]$config.Serial } else { '' }
    Write-Host "Action: $Action`nArtifacts: $script:Output"
    if ($Action -eq 'Build') {
        Build-App
    } elseif ($Action -eq 'Doctor') {
        $javaEnvironment = Get-JavaEnvironment
        $java = Invoke-Native -FilePath (Join-Path $script:JavaHome 'bin\java.exe') -Arguments @('-version') -Environment $javaEnvironment
        Write-Utf8 (Join-Path $script:Output 'java-version.txt') ($java.StdOut + $java.StdErr)
        Write-Host ($java.StdOut + $java.StdErr).Trim()
        Invoke-Gradle '--version' 'gradle-version.txt'
        Write-Utf8 (Join-Path $script:Output 'sdk-config.txt') (Get-Content (Join-Path $script:ProjectRoot 'local.properties') -Raw)
        Initialize-Adb
        Select-Device
    } else {
        Initialize-Adb
        Select-Device
        switch ($Action) {
            'Install' { Install-App }
            'Launch' { Launch-App }
            'Screenshot' { Save-Screenshot | Out-Null; Save-Ui | Out-Null }
            # Logs are collected once in finally, for every device action.
            'Logs' { }
            'Inspect' { Inspect-Device }
        }
    }
    $script:Summary.success = $true
} catch {
    $failure = $_
    $script:Summary.error = $_.Exception.Message
    Write-Host "FAILED: $($_.Exception.Message)" -ForegroundColor Red
} finally {
    if ($script:SelectedSerial) {
        try { Save-Logs } catch {
            $script:Summary.logCollectionError = $_.Exception.Message
            if (-not $failure) {
                $failure = $_
                $script:Summary.success = $false
                $script:Summary.error = "Evidence collection failed: $($_.Exception.Message)"
                Write-Host $script:Summary.error -ForegroundColor Red
            }
        }
        if ($failure) {
            # Capture a failed launch only if this application remains visible.
            $captureFailureUi = $true
            $activityFile = Join-Path $script:Output 'activities.txt'
            if ($Action -eq 'Launch' -and (Test-Path -LiteralPath $activityFile)) {
                $activityText = Get-Content -Raw -Encoding UTF8 $activityFile
                $captureFailureUi = $activityText -match '(?m)(mResumedActivity|topResumedActivity|ResumedActivity:).*com\.example\.ai_camera/'
            }
            if ($captureFailureUi) {
                try { Save-Screenshot 'failure' | Out-Null } catch { $script:Summary.screenshotError = $_.Exception.Message }
                try { Save-Ui 'failure-ui' | Out-Null } catch { $script:Summary.uiCollectionError = $_.Exception.Message }
            } else { $script:Summary.failureUiSkipped = 'Application was not the resumed activity.' }
        }
    }
    $script:Summary.finishedAt = (Get-Date).ToString('o')
    Write-Utf8 (Join-Path $script:Output 'summary.json') ($script:Summary | ConvertTo-Json -Depth 8)
    Write-Host "Evidence: $script:Output"
}
if ($failure) { exit 1 }
exit 0
