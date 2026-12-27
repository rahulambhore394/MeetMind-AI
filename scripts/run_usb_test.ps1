$adb = "C:\Users\rahul\AppData\Local\Android\Sdk\platform-tools\adb.exe"

Write-Host "==========================================" -ForegroundColor Cyan
Write-Host " MeetMind AI - USB Testing & Port Reverse" -ForegroundColor Cyan
Write-Host "==========================================" -ForegroundColor Cyan

# 1. Check local backend
Write-Host "`n[1/3] Checking local backend (port 8080)..." -ForegroundColor Yellow
try {
    $res = Invoke-WebRequest -Uri "http://127.0.0.1:8080/actuator/health" -TimeoutSec 3 -UseBasicParsing -ErrorAction Stop
    Write-Host "Backend is RUNNING and HEALTHY! (HTTP $($res.StatusCode))" -ForegroundColor Green
} catch {
    Write-Host "Warning: Backend on port 8080 did not respond: $($_.Exception.Message)" -ForegroundColor Red
}

# 2. Wait for USB Device
Write-Host "`n[2/3] Checking for connected USB device..." -ForegroundColor Yellow
$devices = & $adb devices
while ($devices -notmatch "device\b") {
    Write-Host "Waiting for device... Please connect your Samsung phone via USB with USB Debugging enabled." -ForegroundColor Gray
    Start-Sleep -Seconds 2
    $devices = & $adb devices
}

$deviceId = ($devices | Select-String "device\b").Line.Split("`t")[0].Trim()
Write-Host "Device Detected: $deviceId" -ForegroundColor Green

# 3. Setup ADB Reverse tunnels
Write-Host "`n[3/3] Setting up reverse tunnels..." -ForegroundColor Yellow
& $adb reverse tcp:8080 tcp:8080
& $adb reverse tcp:7880 tcp:7880
Write-Host "Port 8080 (Backend API) -> REVERSED" -ForegroundColor Green
Write-Host "Port 7880 (LiveKit SFU)  -> REVERSED" -ForegroundColor Green

# 4. Bring app to foreground
Write-Host "`nLaunching MeetMind AI on device..." -ForegroundColor Cyan
& $adb shell "am start -n com.developer_rahul.meetmind_ai/.MainActivity"

Write-Host "`n=======================================================" -ForegroundColor Cyan
Write-Host " Connected & Ready! Live Logcat Output Below (Ctrl+C to stop):" -ForegroundColor Cyan
Write-Host "=======================================================" -ForegroundColor Cyan
& $adb logcat -v time -s MeetMind LiveMeeting LiveKitMediaManager okhttp.OkHttpClient
