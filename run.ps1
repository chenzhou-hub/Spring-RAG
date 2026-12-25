# Load .env into process env and start the app (JDK 21 + Spring Boot 4.2)
# Default: run packaged jar (fast). Use -Dev to run via `mvn spring-boot:run`.
param([switch]$Dev)
$ErrorActionPreference = "Stop"
$root = Split-Path -Parent $MyInvocation.MyCommand.Path

$envFile = Join-Path $root ".env"
if (-not (Test-Path $envFile)) {
    Write-Host ".env not found. Copy .env.example to .env and fill in real keys:" -ForegroundColor Yellow
    Write-Host "  Copy-Item .env.example .env" -ForegroundColor Cyan
    exit 1
}

Get-Content $envFile | ForEach-Object {
    $line = $_.Trim()
    if (-not $line -or $line.StartsWith("#")) { return }
    $idx = $line.IndexOf("=")
    if ($idx -le 0) { return }
    $key = $line.Substring(0, $idx).Trim()
    $val = $line.Substring($idx + 1).Trim()
    if ($key -and $val -and -not [Environment]::GetEnvironmentVariable($key, "Process")) {
        [Environment]::SetEnvironmentVariable($key, $val, "Process")
    }
}

foreach ($k in @("DEEPSEEK_API_KEY")) {
    $v = [Environment]::GetEnvironmentVariable($k, "Process")
    if (-not $v -or $v -like "*your-*" -or $v -eq "dummy") {
        Write-Host "$k is not set to a real value, please edit .env" -ForegroundColor Yellow
    }
}

$env:JAVA_HOME = "D:\software\jdk21"
$env:PATH = "$env:JAVA_HOME\bin;$env:PATH"
Set-Location $root

$jar = Get-ChildItem (Join-Path $root "target\zc-rag-*.jar") |
       Where-Object { $_.Name -notlike "*.original" } |
       Select-Object -First 1
Set-Location $root

if (-not $Dev -and $jar) {
    Write-Host "Starting zc-rag (jar) with JDK 21 ..." -ForegroundColor Green
    & "$env:JAVA_HOME\bin\java.exe" -jar $jar.FullName
} else {
    Write-Host "Starting zc-rag (mvn spring-boot:run) with JDK 21 ..." -ForegroundColor Green
    mvn spring-boot:run
}
