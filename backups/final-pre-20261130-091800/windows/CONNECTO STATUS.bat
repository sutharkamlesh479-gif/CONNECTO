@echo off
setlocal enabledelayedexpansion
title CONNECTO STATUS
cd /d "%~dp0"

echo ============================================================
echo   CONNECTO V2 - Server Status
echo ============================================================
echo.

if exist ".venv\Scripts\python.exe" (
    ".venv\Scripts\python.exe" connecto.py --status
) else (
    python connecto.py --status
)
echo.
pause
