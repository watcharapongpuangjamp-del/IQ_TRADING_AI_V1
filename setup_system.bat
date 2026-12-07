@echo off
setlocal EnableDelayedExpansion

rem ==============================================================================
rem IQ Trading AI - Windows System Setup and Requirement Checker Script
rem ==============================================================================
rem Inspects Windows for required tools (Python 3, pip, Java JDK, Git, Curl,
rem SQLite3), attempts automatic download/install via winget when missing,
rem sets up the Python virtual environment, installs backend requirements,
rem and runs backend verification tests.
rem Pass --no-pause when invoked from another script (e.g. run_backend.bat).
rem ==============================================================================

set "NO_PAUSE=0"
if /i "%~1"=="--no-pause" set "NO_PAUSE=1"
cd /d "%~dp0"

echo ======================================================================
echo  IQ Trading AI - Windows System Setup and Dependency Inspector
echo ======================================================================
echo.

set "PYTHON_CMD="
set "MISSING_PYTHON=0"
set "MISSING_PIP=0"
set "MISSING_JAVA=0"
set "MISSING_GIT=0"
set "MISSING_CURL=0"
set "MISSING_SQLITE=0"
set "MISSING_COUNT=0"

echo Step 1: Inspecting System Prerequisites on Windows...

rem Check Python and avoid Windows Store stub returning 9009
python --version >nul 2>&1
if !errorlevel! equ 0 (
    set "PYTHON_CMD=python"
    echo [ OK ] Found Python via python
    goto :check_pip
)

py -3 --version >nul 2>&1
if !errorlevel! equ 0 (
    set "PYTHON_CMD=py -3"
    echo [ OK ] Found Python via py -3
    goto :check_pip
)

echo [ MISSING ] Python 3.10+ is not installed or not in PATH.
set "MISSING_PYTHON=1"
set /a MISSING_COUNT+=1

:check_pip
if defined PYTHON_CMD (
    !PYTHON_CMD! -m pip --version >nul 2>&1
    if !errorlevel! equ 0 (
        echo [ OK ] Found Python Pip
    ) else (
        echo [ MISSING ] Python Pip is not installed.
        set "MISSING_PIP=1"
        set /a MISSING_COUNT+=1
    )
) else (
    echo [ MISSING ] Python Pip cannot be checked until Python is installed.
    set "MISSING_PIP=1"
)

:check_java
java -version >nul 2>&1
if !errorlevel! equ 0 (
    echo [ OK ] Found Java JDK
) else (
    echo [ MISSING ] Java JDK 17+ is not found in PATH [required for Android builds].
    set "MISSING_JAVA=1"
    set /a MISSING_COUNT+=1
)

:check_git
git --version >nul 2>&1
if !errorlevel! equ 0 (
    echo [ OK ] Found Git VCS
) else (
    echo [ MISSING ] Git VCS is not installed.
    set "MISSING_GIT=1"
    set /a MISSING_COUNT+=1
)

:check_curl
curl --version >nul 2>&1
if !errorlevel! equ 0 (
    echo [ OK ] Found Curl Utility
) else (
    echo [ MISSING ] Curl Utility is not installed.
    set "MISSING_CURL=1"
    set /a MISSING_COUNT+=1
)

:check_sqlite
sqlite3 --version >nul 2>&1
if !errorlevel! equ 0 (
    echo [ OK ] Found SQLite3 CLI
) else (
    if defined PYTHON_CMD (
        !PYTHON_CMD! -c "import sqlite3" >nul 2>&1
        if !errorlevel! equ 0 (
            echo [ OK ] Found SQLite3 via Python stdlib
        ) else (
            echo [ MISSING ] SQLite3 is not available.
            set "MISSING_SQLITE=1"
            set /a MISSING_COUNT+=1
        )
    ) else (
        echo [ MISSING ] SQLite3 CLI is not found in PATH.
        set "MISSING_SQLITE=1"
        set /a MISSING_COUNT+=1
    )
)

echo.
if !MISSING_COUNT! equ 0 (
    echo [ OK ] All core system prerequisites are satisfied!
    goto :setup_venv
)

echo [NOTICE] Detected !MISSING_COUNT! missing prerequisite[s].
winget --version >nul 2>&1
if !errorlevel! neq 0 (
    echo [WARNING] winget package manager is not available on this system.
    echo Please install the missing components manually:
    if "!MISSING_PYTHON!"=="1" echo   - Python 3.12: https://www.python.org/downloads/windows/
    if "!MISSING_JAVA!"=="1" echo   - Java JDK 17: https://adoptium.net/temurin/releases/
    if "!MISSING_GIT!"=="1" echo   - Git for Windows: https://git-scm.com/download/win
    if "!MISSING_SQLITE!"=="1" echo   - SQLite Tools: https://www.sqlite.org/download.html
    if "!MISSING_PYTHON!"=="1" goto :abort_missing_python
    goto :try_ensurepip
)

echo Attempting automatic download and installation via winget...
if "!MISSING_PYTHON!"=="1" (
    echo Installing Python 3.12 via winget...
    winget install --id Python.Python.3.12 -e --source winget --accept-package-agreements --accept-source-agreements
)
if "!MISSING_JAVA!"=="1" (
    echo Installing Eclipse Temurin JDK 17 via winget...
    winget install --id EclipseAdoptium.Temurin.17.JDK -e --source winget --accept-package-agreements --accept-source-agreements
)
if "!MISSING_GIT!"=="1" (
    echo Installing Git via winget...
    winget install --id Git.Git -e --source winget --accept-package-agreements --accept-source-agreements
)
if "!MISSING_CURL!"=="1" (
    echo Installing Curl via winget...
    winget install --id cURL.cURL -e --source winget --accept-package-agreements --accept-source-agreements
)
if "!MISSING_SQLITE!"=="1" (
    echo Installing SQLite via winget...
    winget install --id SQLite.SQLite -e --source winget --accept-package-agreements --accept-source-agreements
)

if "!MISSING_PYTHON!"=="1" call :refresh_python_path

:try_ensurepip
if not defined PYTHON_CMD goto :abort_missing_python
if "!MISSING_PIP!"=="1" (
    echo Attempting to bootstrap pip with ensurepip...
    !PYTHON_CMD! -m ensurepip --upgrade
)

:setup_venv
echo.
echo Step 2: Setting up Python Virtual Environment and FastAPI Backend...
if not exist "venv\Scripts\python.exe" (
    echo Creating Windows Python virtual environment in 'venv'...
    !PYTHON_CMD! -m venv venv
    if !errorlevel! neq 0 (
        echo [ERROR] Failed to create Python virtual environment.
        goto :end_error
    )
) else (
    echo Virtual environment 'venv' already exists.
)

set "VENV_PY=venv\Scripts\python.exe"
echo Upgrading pip and installing backend dependencies...
"!VENV_PY!" -m pip install --upgrade pip
if !errorlevel! neq 0 (
    echo [WARNING] Could not upgrade pip, continuing with existing pip...
)

if exist "backend\requirements.txt" (
    "!VENV_PY!" -m pip install -r backend\requirements.txt
    if !errorlevel! neq 0 (
        echo [ERROR] Failed to install packages from backend\requirements.txt.
        goto :end_error
    )
    echo [ OK ] Backend requirements installed successfully.
) else (
    echo [WARNING] backend\requirements.txt not found.
)

echo.
echo Step 3: Checking Configuration Files...
if not exist ".env" (
    if exist ".env.example" (
        copy /y ".env.example" ".env" >nul
        echo [ OK ] Created .env from .env.example
    )
) else (
    echo [ OK ] Found .env configuration file
)

echo.
echo Step 4: Running Python Quantitative and Engine Unit Tests...
if exist "backend\tests\test_engines_unittest.py" (
    set "PYTHONPATH=backend"
    "!VENV_PY!" -m unittest backend\tests\test_engines_unittest.py -v
    if !errorlevel! neq 0 (
        echo [ERROR] Python unit tests failed.
        goto :end_error
    )
    echo [ OK ] Python unit tests passed successfully!
) else (
    echo No Python unit test file found, skipping.
)

echo.
echo Step 5: Checking Android Gradle Setup...
if exist "gradlew.bat" (
    echo [ OK ] Found gradlew.bat. Run 'gradlew.bat testDebugUnitTest' or 'gradlew.bat assembleDebug' to build Android.
) else (
    where gradle >nul 2>&1
    if !errorlevel! equ 0 (
        echo [ OK ] Found system Gradle. Run 'gradle testDebugUnitTest' or 'gradle assembleDebug' to build Android.
    ) else (
        echo [INFO] gradlew.bat is not present; open this project in Android Studio or install Gradle 8.x to build the APK.
    )
)

echo.
echo ======================================================================
echo  SUCCESS: IQ Trading AI Windows Setup and Verification Complete!
echo ======================================================================
echo To start the FastAPI backend server, run:
echo   run_backend.bat
echo.
if "!NO_PAUSE!"=="0" pause
exit /b 0

:refresh_python_path
set "USER_PATH="
set "SYS_PATH="
for /f "tokens=2*" %%A in ('reg query "HKCU\Environment" /v Path 2^>nul') do set "USER_PATH=%%B"
for /f "tokens=2*" %%A in ('reg query "HKLM\SYSTEM\CurrentControlSet\Control\Session Manager\Environment" /v Path 2^>nul') do set "SYS_PATH=%%B"
if defined USER_PATH set "PATH=!USER_PATH!;!PATH!"
if defined SYS_PATH set "PATH=!SYS_PATH!;!PATH!"
python --version >nul 2>&1
if !errorlevel! equ 0 (
    set "PYTHON_CMD=python"
    exit /b 0
)
py -3 --version >nul 2>&1
if !errorlevel! equ 0 (
    set "PYTHON_CMD=py -3"
)
exit /b 0

:abort_missing_python
echo.
echo [ERROR] Python 3 is required to continue setup.
echo If Python was just installed via winget, please close this terminal,
echo open a new Command Prompt, and run setup_system.bat again.
echo.
if "!NO_PAUSE!"=="0" pause
exit /b 1

:end_error
echo.
echo [FAILED] Setup encountered an error. Please review the messages above.
echo.
if "!NO_PAUSE!"=="0" pause
exit /b 1
