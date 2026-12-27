# deploy_to_device.ps1
$ErrorActionPreference = "Stop"
[Console]::OutputEncoding = [System.Text.Encoding]::UTF8

$adb = "C:\Users\rahul\AppData\Local\Android\Sdk\platform-tools\adb.exe"
if (-not (Test-Path $adb)) {
    $adb = "adb"
}

Write-Host "=================================================" -ForegroundColor Cyan
Write-Host "  MEETMIND AI: ANDROID APP DEPLOYMENT HELPER    " -ForegroundColor Cyan
Write-Host "=================================================" -ForegroundColor Cyan

# 1. Check IP
$wifiIp = (Get-NetIPAddress -AddressFamily IPv4 | Where-Object { $_.InterfaceAlias -like "*Wi-Fi*" -or $_.InterfaceAlias -like "*Wireless*" }).IPAddress
Write-Host "`n[1] Current Machine Wi-Fi IP : $wifiIp" -ForegroundColor Green
Write-Host "    Backend Target Endpoint  : http://$($wifiIp):8080/" -ForegroundColor Green

# 2. Check Device
Write-Host "`n[2] Checking connected Android devices via ADB..." -ForegroundColor Yellow
$devices = & $adb devices -l
Write-Host ($devices -join "`n")

$unauthorized = $devices | Where-Object { $_ -match "unauthorized" }
if ($unauthorized) {
    Write-Host "`n⚠️  DEVICE UNAUTHORIZED:" -ForegroundColor Red
    Write-Host "Please unlock your phone screen and tap 'ALLOW' or 'ALWAYS ALLOW' on the 'Allow USB Debugging?' popup." -ForegroundColor Yellow
    Write-Host "Waiting 15 seconds for authorization..." -ForegroundColor Yellow
    for ($i = 1; $i -le 15; $i++) {
        Start-Sleep -Seconds 1
        $devices = & $adb devices -l
        if (-not ($devices | Where-Object { $_ -match "unauthorized" }) -and ($devices | Where-Object { $_ -match "device\s+product:" })) {
            Write-Host "`n Device Authorized successfully!" -ForegroundColor Green
            break
        }
    }
}

$activeDevices = & $adb devices | Where-Object { $_ -match "\tdevice$" } | ForEach-Object { ($_ -split "\t")[0].Trim() }

if (-not $activeDevices -or $activeDevices.Count -eq 0) {
    Write-Host "`n❌ No authorized device detected yet." -ForegroundColor Red
    Write-Host "To complete installation:" -ForegroundColor Yellow
    Write-Host "1. Unlock your phone." -ForegroundColor Gray
    Write-Host "2. Tap 'Allow' on the USB debugging authorization dialog." -ForegroundColor Gray
    Write-Host "3. Re-run this script: powershell -File scripts\deploy_to_device.ps1" -ForegroundColor Gray
    exit 1
}

$apkPath = "d:\MeetMind_AI\android\app\build\outputs\apk\debug\app-debug.apk"
if (-not (Test-Path $apkPath)) {
    Write-Host "`n❌ APK not found at $apkPath" -ForegroundColor Red
    exit 1
}

foreach ($dev in $activeDevices) {
    Write-Host "`n[3] Installing on device [$dev]..." -ForegroundColor Cyan
    
    # Setup reverse port so localhost:8080 on phone connects to host PC seamlessly
    Write-Host " -> Setting up ADB reverse tunnel (tcp:8080 -> tcp:8080)..."
    & $adb -s $dev reverse tcp:8080 tcp:8080
    
    Write-Host " -> Installing APK..."
    & $adb -s $dev install -r -d $apkPath
    
    Write-Host " -> Granting runtime permissions..."
    & $adb -s $dev shell pm grant com.developer_rahul.meetmind_ai android.permission.CAMERA 2>$null
    & $adb -s $dev shell pm grant com.developer_rahul.meetmind_ai android.permission.RECORD_AUDIO 2>$null
    & $adb -s $dev shell pm grant com.developer_rahul.meetmind_ai android.permission.POST_NOTIFICATIONS 2>$null

    Write-Host " -> Launching MeetMind AI on device..."
    & $adb -s $dev shell monkey -p com.developer_rahul.meetmind_ai -c android.intent.category.LAUNCHER 1
    
    Write-Host "`n✅ Successfully deployed and launched MeetMind AI on device [$dev]!" -ForegroundColor Green
}
