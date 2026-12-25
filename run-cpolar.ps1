# Expose local port 8080 to the internet via cpolar (China nodes, HTTPS)
# cpolar is installed as a Windows service and auto-starts the "website" tunnel (8080)
# from C:\Users\<you>\.cpolar\cpolar.yml. The public URL is shown in the Web UI (9200).
param([string]$Authtoken)

$ErrorActionPreference = "Stop"

# 1. Configure authtoken if provided
if ($Authtoken) {
    & 'C:\Program Files\cpolar\cpolar.exe' authtoken $Authtoken
    Write-Host "Authtoken saved." -ForegroundColor Green
}

# 2. Check if cpolar service is running (normal Windows install)
$svc = Get-Service -Name 'cpolar' -ErrorAction SilentlyContinue
$proc = Get-CimInstance Win32_Process | Where-Object { $_.Name -eq 'cpolar.exe' }
if ($svc -and $svc.Status -eq 'Running' -or $proc) {
    Write-Host "`ncpolar is running (service mode)." -ForegroundColor Green
    Write-Host "Open the Web UI to see the online tunnel URL:" -ForegroundColor Cyan
    Write-Host "  http://127.0.0.1:9200  (log in with your cpolar account)" -ForegroundColor Cyan
    Write-Host "  Or: https://dashboard.cpolar.com -> Online Tunnels" -ForegroundColor Cyan
    Write-Host "`nAfter you get the https://xxxx.cpolar.top URL:" -ForegroundColor Cyan
    Write-Host "  1) Add that hostname to your Turnstile widget's Allowed Hostnames" -ForegroundColor Cyan
    Write-Host "  2) Share the URL (keep the app / Docker / Ollama running)`n" -ForegroundColor Cyan
    Start-Process 'http://127.0.0.1:9200'
    exit 0
}

# 3. Fallback: run cpolar in foreground (portable/manual mode)
Write-Host "`nStarting cpolar tunnel -> http://localhost:8080 ..." -ForegroundColor Green
$ErrorActionPreference = "Continue"
$printed = $false
& 'C:\Program Files\cpolar\cpolar.exe' http 8080 2>&1 | ForEach-Object {
    $line = $_.ToString()
    if ($line -match 'https://[a-z0-9-]+\.cpolar\.[a-z]+' -and -not $printed) {
        Write-Host "============================================================" -ForegroundColor Magenta
        Write-Host "  PUBLIC URL: $($Matches[0])" -ForegroundColor Magenta
        Write-Host "  (Free plan random URL changes on restart -> update Turnstile hostnames)" -ForegroundColor Magenta
        Write-Host "============================================================" -ForegroundColor Magenta
        $printed = $true
    }
}
