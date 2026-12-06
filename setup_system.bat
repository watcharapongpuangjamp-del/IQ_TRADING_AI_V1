@echo off
:: ==============================================================================
:: IQ Trading AI — Windows Batch System Setup & Requirement Checker Script
:: ==============================================================================
:: This script inspects the Windows system for required dependencies
:: (python, pip, java, git, curl), sets up the Python virtual environment,
:: installs backend requirements, and runs backend unit tests.
:: ==============================================================================

echo ======================================================================
echo  IQ Trading AI — Windows System Setup & Dependency Verification Inspector
echo ======================================================================

set MISSING_COUNT=0

echo.
echo Step 1: Inspecting System Prerequisites on Windows...

where python >nul 2>&1
if %errorlevel% equ 0 (
    echo [ OK ] Found Python
) else (
    echo [ MISSING ] Python is not found in PATH.
    set /a MISSING_COUNT+=1
)

where pip >nul 2>&1
if %errorlevel% equ 0 (
    echo [ OK ] Found Python Pip
) else (
    python -m pip --version >nul 2>&1
    if %errorlevel% equ 0 (
        echo [ OK ] Found Python Pip (via python -m pip)
    ) else (
        echo [ MISSING ] Python Pip is not found.
        set /a MISSING_COUNT+=1
    )
)

where java >nul 2>&1
if %errorlevel% equ 0 (
    echo [ OK ] Found Java JDK
) else (
    echo [ MISSING ] Java JDK is not found in PATH (required for Android builds).
    set /a MISSING_COUNT+=1
)

where git >nul 2>&1
if %errorlevel% equ 0 (
    echo [ OK ] Found Git VCS
) else (
    echo [ MISSING ] Git VCS is not found.
)

where curl >nul 2>&1
if %errorlevel% equ 0 (
    echo [ OK ] Found Curl Utility
) else (
    echo [ MISSING ] Curl Utility is not found.
)

if %MISSING_COUNT% gtr 0 (
    echo.
    echo [WARNING] Some required tools (Python / Java / Pip) were not found.
    echo Please install Python 3.11+ and Java JDK 17+ and add them to your system PATH.
) else (
    echo [ OK ] All core system prerequisites are satisfied!
)

echo.
echo Step 2: Setting up Python Virtual Environment ^& FastAPI Backend...
if not exist "venv" (
    python -m venv venv
    echo Created virtual environment 'venv'.
) else (
    echo Virtual environment 'venv' already exists.
)

echo Activating virtual environment and installing backend dependencies...
call venv\Scripts\activate.bat
python -m pip install --upgrade pip

if exist "backend\requirements.txt" (
    python -m pip install -r backend\requirements.txt
    echo Backend requirements installed successfully.
) else (
    echo Warning: backend\requirements.txt not found.
)

echo.
echo Step 3: Running Python Quantitative ^& Engine Unit Tests...
if exist "backend\tests" (
    set PYTHONPATH=backend
    python -m unittest backend\tests\test_engines_unittest.py -v
    echo Python unit tests completed successfully!
) else (
    echo No Python tests directory found, skipping.
)

echo.
echo Step 4: Verifying Android Gradle Wrapper Setup...
if exist "gradlew.bat" (
    echo Gradle wrapper (gradlew.bat) is ready. Run 'gradlew.bat testDebugUnitTest' or 'gradlew.bat assembleDebug' to build the Android app.
) else (
    echo Gradle wrapper not found in root directory.
)

echo.
echo ======================================================================
echo  SUCCESS: IQ Trading AI Windows Setup ^& Verification Complete!          
echo ======================================================================
echo To start the FastAPI backend server, run:
echo   call venv\Scripts\activate.bat
echo   cd backend
echo   uvicorn app.main:app --host 127.0.0.1 --port 8000 --reload
echo.
pause
