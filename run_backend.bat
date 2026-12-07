@echo off
setlocal EnableDelayedExpansion
title IQ Trading AI - FastAPI Backend Server

rem ==============================================================================
rem IQ Trading AI - Windows FastAPI Backend Launcher
rem ==============================================================================
rem Uses flat goto branching and delayed expansion so folder paths containing
rem spaces or parentheses [e.g. iq-trading-ai (1)] never break cmd.exe parsing.
rem ==============================================================================

set "ROOT_DIR=%~dp0"
if "!ROOT_DIR:~-1!"=="\" set "ROOT_DIR=!ROOT_DIR:~0,-1!"
cd /d "!ROOT_DIR!"

echo ======================================================================
echo  IQ Trading AI - FastAPI Backend Launcher [Development Mode]
echo ======================================================================
echo.

set "VENV_PY=!ROOT_DIR!\venv\Scripts\python.exe"

if not exist "!VENV_PY!" goto :missing_venv
"!VENV_PY!" -m uvicorn --version >nul 2>&1
if !errorlevel! neq 0 goto :missing_uvicorn
goto :check_env

:missing_venv
echo [NOTICE] Windows virtual environment not found at venv\Scripts\python.exe.
goto :run_auto_setup

:missing_uvicorn
echo [NOTICE] Uvicorn is not installed in venv.
goto :run_auto_setup

:run_auto_setup
echo [INFO] Running setup_system.bat --no-pause automatically...
echo.
if not exist "!ROOT_DIR!\setup_system.bat" goto :missing_setup_script
call "!ROOT_DIR!\setup_system.bat" --no-pause
if !errorlevel! neq 0 goto :setup_failed
cd /d "!ROOT_DIR!"

if not exist "!VENV_PY!" goto :still_missing_venv
"!VENV_PY!" -m uvicorn --version >nul 2>&1
if !errorlevel! neq 0 goto :still_missing_uvicorn
goto :check_env

:missing_setup_script
echo [ERROR] setup_system.bat not found in !ROOT_DIR!
goto :error_hold

:setup_failed
echo [ERROR] Automatic setup failed. Please inspect the messages above.
goto :error_hold

:still_missing_venv
echo [ERROR] Virtual environment Python still missing after setup.
goto :error_hold

:still_missing_uvicorn
echo [ERROR] Uvicorn still unavailable after setup.
goto :error_hold

:check_env
if exist "!ROOT_DIR!\.env" goto :env_found
if exist "!ROOT_DIR!\.env.example" goto :create_env
echo [INFO] No .env file found; using backend defaults.
goto :check_main

:create_env
copy /y "!ROOT_DIR!\.env.example" "!ROOT_DIR!\.env" >nul
echo [ OK ] Created .env from .env.example
goto :check_main

:env_found
echo [ OK ] Found .env configuration

:check_main
if not exist "!ROOT_DIR!\backend\app\main.py" goto :missing_main

rem Check if port 8000 is already listening
netstat -ano 2>nul | findstr /r /c:":8000 .*LISTENING" >nul 2>&1
if !errorlevel! equ 0 goto :port_in_use
goto :launch_server

:missing_main
echo [ERROR] Backend entrypoint backend\app\main.py not found.
goto :error_hold

:port_in_use
echo.
echo [WARNING] Port 8000 is already in use by another process!
echo           Close the existing backend window or process before starting a new one.
echo           Check active PID with: netstat -ano ^| findstr :8000
goto :error_hold

:launch_server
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

cd /d "!ROOT_DIR!\backend"
if exist "!ROOT_DIR!\.env" goto :launch_with_env
"!VENV_PY!" -m uvicorn app.main:app --host 0.0.0.0 --port 8000 --reload
goto :after_uvicorn

:launch_with_env
"!VENV_PY!" -m uvicorn app.main:app --host 0.0.0.0 --port 8000 --reload --env-file "!ROOT_DIR!\.env"

:after_uvicorn
set "EXIT_CODE=!errorlevel!"
if !EXIT_CODE! neq 0 goto :uvicorn_failed

echo.
echo [INFO] FastAPI backend stopped cleanly.
pause
exit /b 0

:uvicorn_failed
echo.
echo [ERROR] FastAPI backend exited with error code !EXIT_CODE!.
goto :error_hold

:error_hold
echo.
echo [FAILED] Unable to keep FastAPI backend running.
pause
exit /b 1
