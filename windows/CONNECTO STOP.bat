@echo off
setlocal enabledelayedexpansion
title CONNECTO STOP
cd /d "%~dp0"

echo ============================================================
echo   CONNECTO V2 - Stop Server
echo ============================================================
echo.

if not exist "config\connecto.pid" (
    echo [INFO] CONNECTO server is not running (no PID file found).
    pause
    exit /b 0
)

set /p TARGET_PID=<"config\connecto.pid"
tasklist /FI "PID eq !TARGET_PID!" 2>nul | find /I "python" >nul
if errorlevel 1 (
    echo [INFO] Stale PID file removed (process !TARGET_PID! is not active).
    del /f /q "config\connecto.pid" >nul 2>&1
    pause
    exit /b 0
)

if exist ".venv\Scripts\python.exe" (
    ".venv\Scripts\python.exe" connecto.py --stop >nul 2>&1
) else (
    python connecto.py --stop >nul 2>&1
)

timeout /t 2 /nobreak >nul
tasklist /FI "PID eq !TARGET_PID!" 2>nul | find /I "python" >nul
if not errorlevel 1 (
    echo [INFO] Sending graceful termination to PID !TARGET_PID!...
    taskkill /PID !TARGET_PID! >nul 2>&1
)

echo [OK] CONNECTO server stopped safely.
pause
