@echo off
chcp 65001 >nul
setlocal
cd /d "%~dp0"

echo ============================================================
echo   zc-rag one-click startup
echo ============================================================

REM ---- 1. Docker Desktop ----
echo [1/4] Checking Docker...
docker info >nul 2>&1
if errorlevel 1 (
    echo   Starting Docker Desktop...
    if exist "C:\Program Files\Docker\Docker\Docker Desktop.exe" (
        start "" "C:\Program Files\Docker\Docker\Docker Desktop.exe"
    ) else (
        echo   [ERROR] Docker Desktop not found. Please install it first.
        pause
        exit /b 1
    )
    :wait_docker
    ping -n 4 127.0.0.1 >nul 2>&1
    docker info >nul 2>&1
    if errorlevel 1 goto wait_docker
)
echo   Docker is ready.

REM ---- 2. PostgreSQL + Redis ----
echo [2/4] Starting PostgreSQL + Redis...
docker compose up -d
:wait_db
for /f "delims=" %%s in ('docker inspect -f "{{.State.Health.Status}}" zcrag-postgres 2^>nul') do set "DBSTATUS=%%s"
if /i not "%DBSTATUS%"=="healthy" (
    ping -n 3 127.0.0.1 >nul 2>&1
    goto wait_db
)
echo   PostgreSQL + Redis are healthy.

REM ---- 3. Ollama (bge-m3 embedding) ----
echo [3/4] Checking Ollama...
curl -s -m 2 http://localhost:11434/api/tags >nul 2>&1
if errorlevel 1 (
    if exist "%LOCALAPPDATA%\Programs\Ollama\ollama.exe" (
        echo   Starting Ollama...
        start "" "%LOCALAPPDATA%\Programs\Ollama\ollama.exe"
        :wait_ollama
        ping -n 3 127.0.0.1 >nul 2>&1
        curl -s -m 2 http://localhost:11434/api/tags >nul 2>&1
        if errorlevel 1 goto wait_ollama
    ) else (
        echo   [WARN] Ollama not found. Embedding will fail until it is installed.
    )
)
echo   Ollama is ready.

REM ---- 4. Spring Boot app (cpolar tunnel auto-starts as Windows service) ----
echo [4/4] Starting zc-rag application...
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0run.ps1"

echo.
echo Application stopped.
pause
