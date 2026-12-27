$envFile = "d:\MeetMind_AI\.env"
if (Test-Path $envFile) {
    Get-Content $envFile | ForEach-Object {
        $line = $_.Trim()
        if ($line -and -not $line.StartsWith('#') -and $line.Contains('=')) {
            $parts = $line -split '=', 2
            $k = $parts[0].Trim()
            $v = $parts[1].Trim()
            if ($k) { [Environment]::SetEnvironmentVariable($k, $v, 'Process') }
        }
    }
}

$pgPort = 5432
$dockerPg = docker ps --filter "name=meetmind_ai-postgres" --format "{{.Names}}" 2>$null
if ($dockerPg) {
    $pgPort = 5433
} else {
    try {
        $tcp = New-Object System.Net.Sockets.TcpClient
        $tcp.Connect('localhost', 5433)
        $tcp.Close()
        $pgPort = 5433
    } catch { }
}
$env:SPRING_DATASOURCE_URL = "jdbc:postgresql://localhost:$pgPort/meetmind"
$env:SPRING_DATASOURCE_USERNAME = "postgres"
$env:SPRING_DATASOURCE_PASSWORD = "password"
$env:SPRING_REDIS_HOST = "localhost"

Set-Location -Path "d:\MeetMind_AI\meetmind-backend"
.\mvnw.cmd spring-boot:run
