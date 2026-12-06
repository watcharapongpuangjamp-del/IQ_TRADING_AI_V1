@echo off
setlocal EnableDelayedExpansion
title IQ Trading AI - FastAPI Backend Server

rem ==============================================================================
rem IQ Trading AI - Windows FastAPI Backend Launcher
rem ==============================================================================
rem Anchors to project root, verifies venv/uvicorn/.env readiness, automatically
rem runs setup_system.bat --no-pause if prerequisites are missing, checks port
rem 8000 availability, prints connection URLs, and starts Uvicorn with --reload.
rem ==============================================================================

set "ROOT_DIR=%~dp0"
if "%ROOT_DIR:~-1%"=="\" set "ROOT_DIR=%ROOT_DIR:~0,-1%"
cd /d "%ROOT_DIR%"

echo ======================================================================
echo  IQ Trading AI - FastAPI Backend Launcher [Development Mode]
echo ======================================================================
echo.

set "VENV_PY=%ROOT_DIR%\venv\Scripts\python.exe"
set "NEEDS_SETUP=0"

if not exist "%VENV_PY%" (
    echo [NOTICE] Windows virtual environment not found at venv\Scripts\python.exe.
    set "NEEDS_SETUP=1"
    goto :maybe_run_setup
)

"%VENV_PY%" -m uvicorn --version >nul 2>&1
if !errorlevel! neq 0 (
    echo [NOTICE] Uvicorn is not installed in venv.
    set "NEEDS_SETUP=1"
)

:maybe_run_setup
if "!NEEDS_SETUP!"=="1" (
    echo [INFO] Running setup_system.bat --no-pause automatically...
    echo.
    if not exist "%ROOT_DIR%\setup_system.bat" (
        echo [ERROR] setup_system.bat not found in %ROOT_DIR%.
        goto :error_hold
    )
    call "%ROOT_DIR%\setup_system.bat" --no-pause
    if !errorlevel! neq 0 (
        echo [ERROR] Automatic setup failed. Please inspect the messages above.
        goto :error_hold
    )
    cd /d "%ROOT_DIR%"
)

if not exist "%VENV_PY%" (
    echo [ERROR] Virtual environment Python still missing after setup.
    goto :error_hold
)

"%VENV_PY%" -m uvicorn --version >nul 2>&1
if !errorlevel! neq 0 (
    echo [ERROR] Uvicorn still unavailable after setup.
    goto :error_hold
)

if not exist "%ROOT_DIR%\.env" (
    if exist "%ROOT_DIR%\.env.example" (
        copy /y "%ROOT_DIR%\.env.example" "%ROOT_DIR%\.env" >nul
        echo [ OK ] Created .env from .env.example
    ) else (
        echo [INFO] No .env file found; using backend defaults.
    )
) else (
    echo [ OK ] Found .env configuration
)

if not exist "%ROOT_DIR%\backend\app\main.py" (
    echo [ERROR] Backend entrypoint backend\app\main.py not found.
    goto :error_hold
)

rem Check if port 8000 is already listening
netstat -ano 2>nul | findstr /r /c:":8000 .*LISTENING" >nul 2>&1
if !errorlevel! equ 0 (
    echo.
    echo [WARNING] Port 8000 is already in use by another process!
    echo           Close the existing backend window or process before starting a new one.
    echo           Check active PID with: netstat -ano ^| findstr :8000
    goto :error_hold
)

echo.
echo ======================================================================
echo  Starting FastAPI Quantitative Backend [0.0.0.0:8000 --reload]
echo ======================================================================
echo  Local API        : http://localhost:8000
echo  Swagger UI Docs  : http://localhost:8000/docs
echo  Health Check     : http://localhost:8000/health
echo  Android Emulator : http://10.0.2.2:8000
echo  LAN / Wi-Fi      : http://YOUR_PC_IP:8000
echo ======================================================================
echo  Press CTRL+C to stop the server.
echo.

cd /d "%ROOT_DIR%\backend"
if exist "%ROOT_DIR%\.env" (
    "%VENV_PY%" -m uvicorn app.main:app --host 0.0.0.0 --port 8000 --reload --env-file "%ROOT_DIR%\.env"
) else (
    "%VENV_PY%" -m uvicorn app.main:app --host 0.0.0.0 --port 8000 --reload
)

set "EXIT_CODE=!errorlevel!"
if !EXIT_CODE! neq 0 (
    echo.
    echo [ERROR] FastAPI backend exited with error code !EXIT_CODE!.
    goto :error_hold
)

echo.
echo [INFO] FastAPI backend stopped cleanly.
pause
exit /b 0

:error_hold
echo.
echo [FAILED] Unable to keep FastAPI backend running.
pause
exit /b 1
