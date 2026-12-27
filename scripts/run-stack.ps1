# Brings the whole MeetMind stack up in one step.
#
#   .\scripts\run-stack.ps1                 # detect LAN IP, build, start everything
#   .\scripts\run-stack.ps1 -PublicHost 192.168.1.20
#   .\scripts\run-stack.ps1 -NoBuild        # start existing images
#   .\scripts\run-stack.ps1 -Stop           # stop the stack
#
# The LAN address matters: the backend hands clients the LiveKit and TURN URLs, and a phone can
# only reach this machine through an address it can route to (not 127.0.0.1, not "livekit").
[CmdletBinding()]
param(
    [string]$PublicHost,
    [switch]$NoBuild,
    [switch]$Stop
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$envFile = Join-Path $root '.env'

function Write-Step($msg) { Write-Host "==> $msg" -ForegroundColor Cyan }
function Write-Ok($msg) { Write-Host "    $msg" -ForegroundColor Green }
function Write-Warn2($msg) { Write-Host "    $msg" -ForegroundColor Yellow }

function Get-LanAddress {
    $ip = Get-NetIPAddress -AddressFamily IPv4 -ErrorAction SilentlyContinue |
        Where-Object {
            $_.IPAddress -notlike '127.*' -and
            $_.IPAddress -notlike '169.254.*' -and
            $_.IPAddress -notlike '172.1[7-9].*' -and
            $_.IPAddress -notlike '172.2*' -and
            $_.IPAddress -notlike '172.3*' -and
            $_.PrefixOrigin -ne 'WellKnown'
        } |
        Sort-Object -Property @{ Expression = { if ($_.InterfaceAlias -match 'Wi-?Fi|Ethernet') { 0 } else { 1 } } } |
        Select-Object -First 1
    if ($ip) { return $ip.IPAddress }
    return $null
}

function Set-EnvValue([string]$key, [string]$value) {
    $lines = if (Test-Path $envFile) { Get-Content $envFile } else { @() }
    $pattern = "^\s*$([regex]::Escape($key))\s*="
    if ($lines -match $pattern) {
        $lines = $lines | ForEach-Object { if ($_ -match $pattern) { "$key=$value" } else { $_ } }
    } else {
        $lines = @($lines) + @("$key=$value")
    }
    Set-Content -Path $envFile -Value $lines -Encoding utf8
}

function Get-EnvValue([string]$key) {
    if (-not (Test-Path $envFile)) { return $null }
    $line = Get-Content $envFile | Where-Object { $_ -match "^\s*$([regex]::Escape($key))\s*=" } | Select-Object -First 1
    if (-not $line) { return $null }
    return ($line -split '=', 2)[1].Trim()
}

function Wait-ForDockerEngine([int]$timeoutSeconds = 240) {
    $deadline = (Get-Date).AddSeconds($timeoutSeconds)
    while ((Get-Date) -lt $deadline) {
        & docker info --format '{{.ServerVersion}}' 2>$null | Out-Null
        if ($LASTEXITCODE -eq 0) { return $true }
        Start-Sleep -Seconds 5
    }
    return $false
}

Set-Location $root

if ($Stop) {
    Write-Step 'Stopping the stack'
    & docker compose down
    exit $LASTEXITCODE
}

# --- 1. Docker engine -------------------------------------------------------------------------
Write-Step 'Checking the Docker engine'
& docker info --format '{{.ServerVersion}}' 2>$null | Out-Null
if ($LASTEXITCODE -ne 0) {
    $desktop = 'C:\Program Files\Docker\Docker\Docker Desktop.exe'
    if (-not (Test-Path $desktop)) {
        throw 'Docker is not installed. Install Docker Desktop, or run the backend directly: scripts\start_backend.ps1'
    }
    Write-Warn2 'Engine is down, starting Docker Desktop (this takes ~1 minute)'
    Start-Process $desktop | Out-Null
    if (-not (Wait-ForDockerEngine)) {
        throw 'Docker engine did not start within 4 minutes. Start Docker Desktop manually and re-run.'
    }
}
Write-Ok 'engine is running'

# --- 2. Public host ---------------------------------------------------------------------------
Write-Step 'Resolving the address clients will use'
# Only a value passed on the command line is taken as final. Anything read from .env is re-checked
# against the addresses this machine actually holds: DHCP moves the machine between networks, and a
# stale address otherwise survives in .env and is handed to every client, so calls fail silently on
# a phone that can no longer route to it.
if (-not $PublicHost) {
    $PublicHost = Get-EnvValue 'MEETMIND_PUBLIC_HOST'
    $detected = Get-LanAddress
    $holdsConfigured = [bool]($PublicHost -and $PublicHost -notin @('127.0.0.1', 'localhost') -and
        (Get-NetIPAddress -AddressFamily IPv4 -ErrorAction SilentlyContinue |
            Where-Object { $_.IPAddress -eq $PublicHost }))
    if (-not $holdsConfigured) {
        if ($detected) {
            Write-Warn2 "MEETMIND_PUBLIC_HOST was '$PublicHost' but this machine no longer holds it; switching to $detected"
            $PublicHost = $detected
        } else {
            Write-Warn2 'No LAN address detected; phones will not be able to reach the media services'
        }
    }
}
if ($PublicHost) { Set-EnvValue 'MEETMIND_PUBLIC_HOST' $PublicHost }
Write-Ok "clients will use $PublicHost"

# The app reads its backend address from here at build time, so keep it in step with the stack.
$localProps = Join-Path $root 'android\local.properties'
if ($PublicHost -and (Test-Path $localProps) -and
    (Select-String -Path $localProps -Pattern '^\s*MEETMIND_BASE_URL_DEBUG\s*=' -Quiet)) {
    $baseUrl = "http://${PublicHost}:8080/"
    $props = Get-Content $localProps | ForEach-Object {
        if ($_ -match '^\s*MEETMIND_BASE_URL_DEBUG\s*=') { "MEETMIND_BASE_URL_DEBUG=$baseUrl" } else { $_ }
    }
    Set-Content -Path $localProps -Value $props -Encoding utf8
    Write-Ok "android/local.properties points at $baseUrl"
}

# --- 3. Port 8080 ------------------------------------------------------------------------------
Write-Step 'Checking port 8080'
$listener = Get-NetTCPConnection -LocalPort 8080 -State Listen -ErrorAction SilentlyContinue | Select-Object -First 1
if ($listener) {
    $proc = Get-Process -Id $listener.OwningProcess -ErrorAction SilentlyContinue
    $procName = if ($proc) { $proc.ProcessName } else { '' }
    if ($procName -eq 'java') {
        Write-Warn2 "Stopping the local backend (java pid $($proc.Id)) so the container can bind 8080"
        Stop-Process -Id $proc.Id -Force
        Start-Sleep -Seconds 3
    } elseif ($procName -match 'docker|vpnkit|wslrelay') {
        # Re-running against a stack that is already up: this is our own published port.
        Write-Ok 'port is held by this stack already'
    } else {
        throw "Port 8080 is held by '$procName' (pid $($proc.Id)). Stop it and re-run."
    }
} else {
    Write-Ok 'port is free'
}

# --- 4. Build and start ------------------------------------------------------------------------
if ($NoBuild) {
    Write-Step 'Starting containers (existing image, no rebuild)'
    & docker compose up -d
} else {
    # The image only packages a jar, so the compile happens here where the Maven cache lives.
    Write-Step 'Building the backend jar'
    Push-Location (Join-Path $root 'meetmind-backend')
    $env:TEMP = Join-Path $root '.tmp'
    $env:TMP = $env:TEMP
    New-Item -ItemType Directory -Force -Path $env:TEMP | Out-Null
    & .\mvnw.cmd -B -q -DskipTests package
    $mavenExit = $LASTEXITCODE
    Pop-Location
    if ($mavenExit -ne 0) { throw 'Maven build failed; see the output above' }
    Write-Ok 'jar built'

    Write-Step 'Building and starting containers'
    & docker compose up -d --build
}
if ($LASTEXITCODE -ne 0) { throw 'docker compose failed; see the output above' }

# --- 5. Wait for health ------------------------------------------------------------------------
Write-Step 'Waiting for the backend to report healthy'
$deadline = (Get-Date).AddMinutes(6)
$healthy = $false
while ((Get-Date) -lt $deadline) {
    $status = (& docker inspect --format '{{.State.Health.Status}}' (docker compose ps -q backend) 2>$null | Out-String).Trim()
    if ($status -eq 'healthy') { $healthy = $true; break }
    Start-Sleep -Seconds 5
}
if ($healthy) { Write-Ok 'backend is healthy' } else { Write-Warn2 'backend has not reported healthy yet; check: docker compose logs -f backend' }

Write-Host ''
Write-Host 'Stack endpoints' -ForegroundColor Cyan
Write-Host "  API            http://$($PublicHost):8080"
Write-Host "  LiveKit SFU    ws://$($PublicHost):7880"
Write-Host "  TURN relay     turn:$($PublicHost):3478?transport=udp"
Write-Host "  Postgres       localhost:5433 (meetmind/postgres)"
Write-Host ''
Write-Host 'Android app:' -ForegroundColor Cyan
Write-Host "  MEETMIND_BASE_URL_DEBUG=http://$($PublicHost):8080/   (set in android/local.properties)"
Write-Host '  Build:  cd android; .\gradlew.bat assembleDebug'
Write-Host ''
Write-Host 'Verify the media wiring:' -ForegroundColor Cyan
Write-Host '  curl http://localhost:8080/actuator/health'
Write-Host '  docker compose logs --tail 40 backend | Select-String "Endpoints advertised"'
