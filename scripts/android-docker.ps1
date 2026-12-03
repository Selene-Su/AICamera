#requires -Version 5.1
<#
.SYNOPSIS
Builds the v0.1 Android camera using one reusable local Linux container.
Leaves Windows SDK/ADB unchanged. -RunChecks runs unit tests and Android Lint.
.EXAMPLE
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\android-docker.ps1 -Action Build
.EXAMPLE
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\android-docker.ps1 -Action Build -RunChecks
#>
[CmdletBinding()]
param(
    [ValidateSet('Doctor', 'Build')][string]$Action = 'Doctor',
    [string]$DockerPath,
    [string]$Image = 'eclipse-temurin@sha256:83f4a7fc27df94dcc7b8de04d14cbbba8da14406f921e966969c3b09000aa507',
    [string]$LicenseDirectory,
    [string]$DebugKeystore,
    [string]$OutputDirectory,
    [switch]$RunChecks,
    [ValidateRange(120, 7200)][int]$TimeoutSeconds = 3600
)
Set-StrictMode -Version Latest
$ErrorActionPreference = 'Stop'
$scriptsDirectory = $PSScriptRoot
if (-not $scriptsDirectory) { $scriptsDirectory = Split-Path $MyInvocation.MyCommand.Path -Parent }
$projectRoot = Split-Path $scriptsDirectory -Parent
$runId = Get-Date -Format 'yyyyMMdd-HHmmss-fff'
$container = 'aicamera-build'
$managedLabel = 'com.aicamera.managed'
$managedLabelValue = 'android-build-v1'
if (-not $OutputDirectory) { $OutputDirectory = Join-Path $projectRoot "artifacts\docker\$runId" }
$output = [IO.Path]::GetFullPath($OutputDirectory)
New-Item -ItemType Directory -Path $output -Force | Out-Null
$commandLog = Join-Path $output 'commands.log'
$summary = [ordered]@{
    action = $Action; startedAt = (Get-Date).ToString('o'); success = $false
    artifacts = $output; image = $Image; container = $container
    volumes = @('aicamera-linux-sdk', 'aicamera-linux-gradle', 'aicamera-linux-work', 'aicamera-linux-android-user')
    sourceReadOnly = $true; exposedPorts = @(); usbAccess = $false
    projectState = 'v0.1'
    checksRequested = [bool]$RunChecks; checkScope = 'JVM unit tests and Android Lint'
    checked = $false; checksPassed = $false
}
$containerOwned = $false
$hostLock = $null

function Write-Utf8([string]$Path, [string]$Text) {
    [IO.File]::WriteAllText($Path, $Text, (New-Object Text.UTF8Encoding($false)))
}
function Quote-Native([AllowEmptyString()][string]$Value) {
    $escaped = [regex]::Replace($Value, '(\\*)"', '$1$1\"')
    $escaped = [regex]::Replace($escaped, '(\\+)$', '$1$1')
    return '"' + $escaped + '"'
}
function Invoke-Docker {
    param([string[]]$Arguments, [int]$Timeout = 60, [switch]$AllowFailure, [string]$LogName)
    $psi = New-Object Diagnostics.ProcessStartInfo
    $psi.FileName = $script:DockerPath
    $psi.Arguments = ($Arguments | ForEach-Object { Quote-Native $_ }) -join ' '
    $psi.WorkingDirectory = $projectRoot
    $psi.UseShellExecute = $false
    $psi.CreateNoWindow = $true
    $psi.RedirectStandardOutput = $true
    $psi.RedirectStandardError = $true
    $psi.StandardOutputEncoding = New-Object Text.UTF8Encoding($false)
    $psi.StandardErrorEncoding = New-Object Text.UTF8Encoding($false)
    [IO.File]::AppendAllText($commandLog, "`r`n[$((Get-Date).ToString('o'))] docker $($psi.Arguments)`r`n")
    $process = New-Object Diagnostics.Process
    $process.StartInfo = $psi
    try {
        if (-not $process.Start()) { throw 'Failed to start Docker CLI.' }
        $stdoutTask = $process.StandardOutput.ReadToEndAsync()
        $stderrTask = $process.StandardError.ReadToEndAsync()
        if (-not $process.WaitForExit($Timeout * 1000)) {
            try { $process.Kill() } catch { }
            throw "Docker CLI timed out after ${Timeout}s. Any named build container will be stopped in finally."
        }
        if (-not $stdoutTask.Wait(5000) -or -not $stderrTask.Wait(5000)) { throw 'Docker output pipe did not close.' }
        $result = [pscustomobject]@{ ExitCode = $process.ExitCode; StdOut = $stdoutTask.Result; StdErr = $stderrTask.Result }
        $combined = $result.StdOut + $result.StdErr
        [IO.File]::AppendAllText($commandLog, "exit=$($result.ExitCode)`r`n$combined`r`n", (New-Object Text.UTF8Encoding($false)))
        if ($LogName) { Write-Utf8 (Join-Path $output $LogName) $combined }
        if ($result.ExitCode -ne 0 -and -not $AllowFailure) {
            $tail = if ($combined.Length -gt 3000) { $combined.Substring($combined.Length - 3000) } else { $combined }
            $tail = [regex]::Replace($tail, '[\x00-\x08\x0B\x0C\x0E-\x1F\x7F]', '?')
            throw "Docker failed (exit $($result.ExitCode)): $tail"
        }
        return $result
    } finally { $process.Dispose() }
}

function Normalize-BindPath([string]$Path) {
    $normalized = $Path.Replace('\', '/').TrimEnd('/').ToLowerInvariant()
    # Docker Desktop versions report either Windows paths or their Linux aliases.
    if ($normalized -match '^([a-z]):/(.*)$') { return "/$($Matches[1])/$($Matches[2])" }
    if ($normalized -match '^/(?:run/desktop/mnt/host|host_mnt|mnt)/([a-z])/(.*)$') { return "/$($Matches[1])/$($Matches[2])" }
    return $normalized
}

function Assert-ReusableContainer($Info, [string]$ExpectedImageId, [object[]]$ExpectedMounts) {
    $label = if ($null -ne $Info.Config.Labels) { $Info.Config.Labels.PSObject.Properties[$managedLabel] } else { $null }
    if (-not $label -or $label.Value -ne $managedLabelValue) {
        throw "Container '$container' is not managed by this build script. It was left untouched; rename that container before retrying."
    }
    if ($Info.Image -ne $ExpectedImageId -or $Info.Config.Image -ne $Image) {
        throw "Container '$container' uses a different image. It was left untouched; remove this managed container explicitly before changing -Image."
    }
    if (@($Info.Config.Entrypoint).Count -ne 1 -or $Info.Config.Entrypoint[0] -ne 'sleep' -or
        @($Info.Config.Cmd).Count -ne 1 -or $Info.Config.Cmd[0] -ne 'infinity' -or $Info.Config.WorkingDir -ne '/work') {
        throw "Container '$container' has an incompatible command or working directory and was left untouched."
    }
    $actualMounts = @($Info.Mounts)
    if ($actualMounts.Count -ne $ExpectedMounts.Count) {
        throw "Container '$container' has incompatible mounts and was left untouched. Recreate the managed container explicitly after changing source, license or signing-key paths."
    }
    foreach ($expectedMount in $ExpectedMounts) {
        $actualMount = @($actualMounts | Where-Object { $_.Destination -eq $expectedMount.Target })
        $valid = $actualMount.Count -eq 1
        if ($valid) {
            $actual = $actualMount[0]
            $valid = $actual.Type -eq $expectedMount.Type -and [bool]$actual.RW -eq [bool]$expectedMount.Writable
            if ($expectedMount.Type -eq 'bind') {
                $valid = $valid -and (Normalize-BindPath $actual.Source) -eq (Normalize-BindPath $expectedMount.Source)
            } else {
                $valid = $valid -and $actual.Name -eq $expectedMount.Source
            }
        }
        if (-not $valid) {
            throw "Container '$container' has an incompatible mount at '$($expectedMount.Target)' and was left untouched. Recreate the managed container explicitly after changing its inputs."
        }
    }
    $hasPortBindings = $null -ne $Info.HostConfig.PortBindings -and @($Info.HostConfig.PortBindings.PSObject.Properties).Count -gt 0
    $hasDevices = @($Info.HostConfig.Devices | Where-Object { $null -ne $_ }).Count -gt 0
    if ($Info.HostConfig.Privileged -or $hasDevices -or
        $Info.HostConfig.PublishAllPorts -or $hasPortBindings -or
        $Info.HostConfig.NetworkMode -notin @('default', 'bridge')) {
        throw "Container '$container' has incompatible device, port or network settings and was left untouched."
    }
    if ($Info.State.Paused -or $Info.State.Restarting -or $Info.State.Dead) {
        throw "Container '$container' is paused, restarting or dead and was left untouched. Resolve its state before building."
    }
}

$failure = $null
try {
    if ($RunChecks -and $Action -ne 'Build') { throw '-RunChecks is supported only with -Action Build.' }
    if (-not $DockerPath) {
        $command = Get-Command docker.exe -ErrorAction SilentlyContinue
        if ($command) { $DockerPath = $command.Source }
        if (-not $DockerPath) {
            foreach ($candidate in @('C:\Program Files\Docker\Docker\resources\bin\docker.exe', (Join-Path $env:LOCALAPPDATA 'Programs\DockerDesktop\resources\bin\docker.exe'))) {
                if (Test-Path -LiteralPath $candidate -PathType Leaf) { $DockerPath = $candidate; break }
            }
        }
    }
    if (-not $DockerPath -or -not (Test-Path -LiteralPath $DockerPath -PathType Leaf)) { throw 'Docker CLI was not found. Supply -DockerPath for the installed Docker Desktop CLI.' }
    $script:DockerPath = [IO.Path]::GetFullPath($DockerPath)
    $summary.dockerPath = $script:DockerPath
    Write-Host "Action: $Action`nArtifacts: $output"
    $engine = Invoke-Docker -Arguments @('info', '--format', '{{.OSType}}') -LogName 'docker-engine.txt'
    if ($engine.StdOut.Trim() -ne 'linux') { throw 'Docker Desktop must already be running with its Linux engine. This script does not change Docker engine settings.' }
    $imageInfo = Invoke-Docker -Arguments @('image', 'inspect', $Image, '--format', '{{json .RepoDigests}}') -AllowFailure
    if ($imageInfo.ExitCode -ne 0) {
        if ($Action -eq 'Doctor') { throw "Pinned official JDK image is not cached. Build will pull $Image from the official repository." }
        Write-Host 'Pulling the pinned official Eclipse Temurin JDK 25 image...'
        Invoke-Docker -Arguments @('pull', $Image) -Timeout 1200 -LogName 'image-pull.log' | Out-Null
        $imageInfo = Invoke-Docker -Arguments @('image', 'inspect', $Image, '--format', '{{json .RepoDigests}}')
    }
    $summary.imageRepoDigests = @($imageInfo.StdOut | ConvertFrom-Json | ForEach-Object { $_ })
    Write-Utf8 (Join-Path $output 'image-digests.json') $imageInfo.StdOut
    if (-not $LicenseDirectory) {
        $sdkLine = @(Get-Content (Join-Path $projectRoot 'local.properties') | Where-Object { $_ -match '^sdk\.dir=' })
        if ($sdkLine.Count -eq 1) {
            $sdkDirectory = $sdkLine[0].Substring('sdk.dir='.Length).Replace('\:', ':').Replace('\\', '\')
            $LicenseDirectory = Join-Path $sdkDirectory 'licenses'
        }
    }
    if (-not $LicenseDirectory -or -not (Test-Path -LiteralPath $LicenseDirectory -PathType Container)) { throw 'Supply -LicenseDirectory pointing to the existing Windows SDK licenses directory. No new license terms are automatically accepted.' }
    $LicenseDirectory = [IO.Path]::GetFullPath($LicenseDirectory)
    $summary.licenseDirectory = $LicenseDirectory
    # Windows debug keys may themselves be protected by transparent encryption.
    # Reuse one only when explicitly requested; otherwise keep the Linux key
    # stable in its named volume across builds.
    if ($DebugKeystore -and -not (Test-Path -LiteralPath $DebugKeystore -PathType Leaf)) { throw "Debug signing key is missing: $DebugKeystore" }
    if ($DebugKeystore) { $summary.existingDebugKeystore = [IO.Path]::GetFullPath($DebugKeystore) }
    if ($Action -eq 'Build') {
        # The open handle serializes create/start/exec/export/stop across host
        # invocations. Keep the file after closing to avoid lock deletion races.
        $lockDirectory = Join-Path $projectRoot 'artifacts\docker'
        New-Item -ItemType Directory -Path $lockDirectory -Force | Out-Null
        $lockPath = Join-Path $lockDirectory '.build.lock'
        try {
            $hostLock = [IO.File]::Open($lockPath, [IO.FileMode]::OpenOrCreate, [IO.FileAccess]::ReadWrite, [IO.FileShare]::None)
        } catch [IO.IOException] {
            throw 'Another AICamera Docker build owns the host lock. Retry after that build finishes; its container was left untouched.'
        }
        $summary.phase = 'ContainerBuild'
        $expectedMounts = @(
            @{ Type = 'bind'; Source = $projectRoot; Target = '/source'; Writable = $false },
            @{ Type = 'bind'; Source = $LicenseDirectory; Target = '/licenses'; Writable = $false },
            @{ Type = 'volume'; Source = 'aicamera-linux-sdk'; Target = '/opt/android-sdk'; Writable = $true },
            @{ Type = 'volume'; Source = 'aicamera-linux-gradle'; Target = '/root/.gradle'; Writable = $true },
            @{ Type = 'volume'; Source = 'aicamera-linux-work'; Target = '/work'; Writable = $true },
            @{ Type = 'volume'; Source = 'aicamera-linux-android-user'; Target = '/root/.android'; Writable = $true }
        )
        if ($DebugKeystore) { $expectedMounts += @{ Type = 'bind'; Source = [IO.Path]::GetFullPath($DebugKeystore); Target = '/host-debug.keystore'; Writable = $false } }
        $expectedImage = Invoke-Docker -Arguments @('image', 'inspect', $Image, '--format', '{{.Id}}')
        $existing = Invoke-Docker -Arguments @('container', 'ls', '--all', '--filter', "name=^/${container}$", '--format', '{{.ID}}')
        if (-not $existing.StdOut.Trim()) {
            $arguments = @('create', '--name', $container, '--label', "$managedLabel=$managedLabelValue",
            '--mount', "type=bind,source=$projectRoot,target=/source,readonly",
            '--mount', "type=bind,source=$LicenseDirectory,target=/licenses,readonly",
            '--mount', 'type=volume,source=aicamera-linux-sdk,target=/opt/android-sdk',
            '--mount', 'type=volume,source=aicamera-linux-gradle,target=/root/.gradle',
            '--mount', 'type=volume,source=aicamera-linux-work,target=/work',
            '--mount', 'type=volume,source=aicamera-linux-android-user,target=/root/.android',
            '--workdir', '/work')
            if ($DebugKeystore) { $arguments += @('--mount', "type=bind,source=$([IO.Path]::GetFullPath($DebugKeystore)),target=/host-debug.keystore,readonly") }
            $arguments += @('--entrypoint', 'sleep', $Image, 'infinity')
            Invoke-Docker -Arguments $arguments | Out-Null
            $summary.containerReused = $false
        } else {
            $summary.containerReused = $true
        }
        $inspection = Invoke-Docker -Arguments @('container', 'inspect', $container)
        $containerInfo = @($inspection.StdOut | ConvertFrom-Json)[0]
        Assert-ReusableContainer $containerInfo $expectedImage.StdOut.Trim() $expectedMounts
        if ($containerInfo.State.Running) {
            # A previously interrupted host process may have left an exec build
            # running. Never stop it merely because its host handle disappeared.
            $cacheLock = Invoke-Docker -Arguments @('exec', $container, 'flock', '-n', '/work/aicamera-build.lock', 'true') -AllowFailure
            if ($cacheLock.ExitCode -ne 0) { throw 'The reusable container is still running a Linux build. It was left untouched; retry after that build finishes.' }
        }
        $containerOwned = $true
        if (-not $containerInfo.State.Running) { Invoke-Docker -Arguments @('start', $container) | Out-Null }
        Write-Host 'Building AICamera v0.1 inside local Linux volumes. First run downloads official SDK and Maven/Gradle dependencies; full output is saved.'
        $checksValue = if ($RunChecks) { '1' } else { '0' }
        $build = Invoke-Docker -Arguments @('exec', '--env', "AICAMERA_RUN_ID=$runId", '--env', "AICAMERA_RUN_CHECKS=$checksValue", '--env', "AICAMERA_IMAGE=$Image", $container, 'bash', '/source/docker/build-android.sh') -Timeout $TimeoutSeconds -AllowFailure -LogName 'container-build.log'
        $summary.buildExitCode = $build.ExitCode
        $tail = $build.StdOut + $build.StdErr
        if ($tail.Length -gt 3000) { $tail = $tail.Substring($tail.Length - 3000) }
        Write-Host ([regex]::Replace($tail, '[\x00-\x08\x0B\x0C\x0E-\x1F\x7F]', '?')).Trim()
        # Copy available reports even when Android Lint fails. The entrypoint
        # exports an APK only after Gradle and all requested checks succeed.
        $export = Invoke-Docker -Arguments @('cp', "${container}:/work/runs/$runId/export/.", $output) -Timeout 120 -AllowFailure
        if ($export.ExitCode -ne 0) { $summary.exportError = ($export.StdOut + $export.StdErr).Trim() }
        if ($RunChecks -and (Test-Path -LiteralPath (Join-Path $output 'checks\gradle-exit-code.txt') -PathType Leaf)) {
            $lintReports = @(Get-ChildItem (Join-Path $output 'checks\reports') -Recurse -File -Filter 'lint-results-debug.*' -ErrorAction SilentlyContinue)
            $summary.lintReportAvailable = $lintReports.Count -gt 0
            $testReports = @(Get-ChildItem (Join-Path $output 'checks\test-results') -Recurse -File -Filter 'TEST-*.xml' -ErrorAction SilentlyContinue)
            $summary.unitTestReportsAvailable = $testReports.Count -gt 0
            $summary.checked = $summary.lintReportAvailable -and $summary.unitTestReportsAvailable
            $summary.checksPassed = $summary.checked -and ((Get-Content (Join-Path $output 'checks\gradle-exit-code.txt') -Raw).Trim() -eq '0')
        }
        if ($build.ExitCode -ne 0) { throw "Linux build failed. Build exec exit=$($build.ExitCode). Inspect container-build.log and any exported checks/reports." }
        if ($export.ExitCode -ne 0) { throw 'Linux build finished but output export failed. See commands.log.' }
        if ($RunChecks -and -not $summary.checksPassed) { throw 'Unit tests/Lint did not pass or expected reports were not exported. Inspect checks/reports, checks/test-results and checks/gradle-exit-code.txt.' }
        $summary.phase = 'Export'
        # docker cp writes the binary APK directly. No PowerShell binary pipe
        # and no writable host build directory is mounted in the container.
        $apk = Join-Path $output 'app-debug.apk'
        if (-not (Test-Path -LiteralPath $apk -PathType Leaf)) { throw 'Container succeeded but exported APK is missing.' }
        $header = [IO.File]::ReadAllBytes($apk)
        if ($header.Length -lt 4 -or [BitConverter]::ToString($header, 0, 4) -ne '50-4B-03-04') { throw 'Exported APK has an invalid ZIP header.' }
        $expected = ((Get-Content (Join-Path $output 'app-debug.apk.sha256') -Raw).Trim() -split '\s+')[0]
        $actual = (Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash.ToLowerInvariant()
        if ($expected -ne $actual) { throw 'APK SHA256 differs between Linux output and Windows export. No validated APK is available.' }
        $summary.apk = $apk
        $summary.apkSha256 = $actual
        $summary.apkBytes = (Get-Item -LiteralPath $apk).Length
        Write-Host "Validated APK: $apk`nSHA256: $actual"
    }
    $summary.success = $true
} catch {
    $failure = $_
    $summary.error = $_.Exception.Message
    Write-Host "FAILED: $($_.Exception.Message)" -ForegroundColor Red
} finally {
    if ($containerOwned) {
        # Retain exactly this one managed container, stopped between builds.
        # The host lock remains held through cleanup so another invocation
        # cannot start work while this invocation is stopping the container.
        try {
            $stopped = Invoke-Docker -Arguments @('stop', '--time', '10', $container) -Timeout 30 -AllowFailure
            if ($stopped.ExitCode -ne 0) { throw "Could not stop reusable container: $($stopped.StdOut + $stopped.StdErr)" }
            $summary.containerStopped = $true
        } catch {
            $summary.containerStopError = $_.Exception.Message
            $summary.success = $false
            if (-not $failure) { $failure = $_; $summary.error = $_.Exception.Message }
        }
        if ($failure -and -not (Test-Path -LiteralPath (Join-Path $output 'container-build.log') -PathType Leaf)) {
            # Exec output is not in docker logs; the build tees its own log to
            # the Linux volume, including before a host CLI timeout.
            try {
                Invoke-Docker -Arguments @('cp', "${container}:/work/runs/$runId/export/build.log", (Join-Path $output 'container-build.log')) -Timeout 30 -AllowFailure | Out-Null
            } catch { $summary.containerLogRecoveryError = $_.Exception.Message }
        }
    }
    if ($hostLock) { $hostLock.Dispose() }
    $summary.finishedAt = (Get-Date).ToString('o')
    Write-Utf8 (Join-Path $output 'summary.json') ($summary | ConvertTo-Json -Depth 8)
    Write-Host "Evidence: $output"
}
if ($failure) { exit 1 }
exit 0
