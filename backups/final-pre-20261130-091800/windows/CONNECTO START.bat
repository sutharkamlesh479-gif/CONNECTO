@echo off
setlocal enabledelayedexpansion
title CONNECTO START
cd /d "%~dp0"

echo ============================================================
echo   CONNECTO V3 - Windows PC Management Server Launcher
echo ============================================================
echo.

:: 1. Check Python installation and version >= 3.11
where python >nul 2>&1
if errorlevel 1 (
    echo [ERROR] Python 3.11+ is not installed or not in PATH.
    echo Download Python 3.11+ from https://www.python.org/downloads/
    echo Make sure to check "Add Python to PATH" during installation.
    pause
    exit /b 1
)

python -c "import sys; sys.exit(0 if sys.version_info >= (3, 11) else 1)" >nul 2>&1
if errorlevel 1 (
    for /f "delims=" %%V in ('python --version 2^>^&1') do set PYVER=%%V
    echo [ERROR] Found !PYVER!, but CONNECTO requires Python 3.11 or newer.
    pause
    exit /b 1
)

:: 2. Verify required files and directories
if not exist "connecto.py" (
    echo [ERROR] connecto.py is missing in "%~dp0".
    pause
    exit /b 1
)
if not exist "connecto_gui.py" (
    echo [ERROR] connecto_gui.py is missing in "%~dp0".
    pause
    exit /b 1
)
if not exist "requirements.txt" (
    echo [ERROR] requirements.txt is missing in "%~dp0".
    pause
    exit /b 1
)
if not exist "config" mkdir "config"
if not exist "logs" mkdir "logs"
if not exist "workspace" mkdir "workspace"

:: 3. Virtual environment & smart dependency check (check imports FIRST; never upgrade pip unnecessarily)
if not exist ".venv\Scripts\python.exe" (
    echo [FIRST LAUNCH] Creating virtual environment in .venv ...
    python -m venv .venv
    if errorlevel 1 (
        echo [ERROR] Failed to create virtual environment.
        pause
        exit /b 1
    )
)

call ".venv\Scripts\activate.bat"

set "DEPS_OK=0"
python -c "import fastapi, uvicorn, websockets, psutil, cryptography, qrcode, PIL, httpx" >nul 2>&1
if not errorlevel 1 (
    set "DEPS_OK=1"
)

if "!DEPS_OK!"=="0" (
    echo [SETUP] Checking and installing only missing Python packages...
    python -m pip install -r requirements.txt
    if errorlevel 1 (
        echo [ERROR] Dependency installation failed. Verify internet connection on first setup.
        pause
        exit /b 1
    )
    echo installed>".venv\.deps_installed"
) else (
    echo [OK] All dependencies already installed - starting offline-ready without pip.
)

:: 4. Check if server already running
if exist "config\connecto.pid" (
    set /p OLD_PID=<"config\connecto.pid"
    tasklist /FI "PID eq !OLD_PID!" 2>nul | find /I "python" >nul
    if not errorlevel 1 (
        echo [WARN] CONNECTO server is already running (PID !OLD_PID!).
        echo Run "CONNECTO STATUS.bat" to inspect or "CONNECTO STOP.bat" to stop it.
        pause
        exit /b 1
    )
)

:: 5. Optional Desktop Launcher creation (with explicit user permission)
set "DESKTOP_DIR=%USERPROFILE%\Desktop"
if exist "%DESKTOP_DIR%" (
    if not exist "%DESKTOP_DIR%\CONNECTO START.bat" (
        echo.
        set /p CREATE_SHORTCUT="Add CONNECTO START / STOP / STATUS launchers to your Desktop? [y/N]: "
        if /I "!CREATE_SHORTCUT!"=="y" (
            call :write_desktop_wrapper "CONNECTO START.bat"
            call :write_desktop_wrapper "CONNECTO STOP.bat"
            call :write_desktop_wrapper "CONNECTO STATUS.bat"
            echo [OK] Desktop launchers created in "%DESKTOP_DIR%".
        )
    )
)

echo.
echo [INFO] Starting CONNECTO V3 Desktop GUI Server...
echo        (Pass --no-gui to run headless console mode)
echo.
python connecto_gui.py %*
if errorlevel 1 (
    echo.
    echo [ERROR] CONNECTO exited with an error. Check logs\connecto.log for details.
    pause
)
exit /b 0

:write_desktop_wrapper
set "NAME=%~1"
(
    echo @echo off
    echo call "%~dp0!NAME!" %%*
) > "%DESKTOP_DIR%\!NAME!"
exit /b 0
