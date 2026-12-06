#!/usr/bin/env bash
# ==============================================================================
# IQ Trading AI — Comprehensive System Setup & Requirement Checker Script
# ==============================================================================
# This script inspects the host operating system for required dependencies
# (python3, pip, venv, java, gradle, git, curl, sqlite3), prompts or installs
# missing components, sets up the Python virtual environment, installs backend
# requirements, and verifies unit test suites.
# ==============================================================================

set -e

GREEN='\033[0;32m'
YELLOW='\033[1;33m'
RED='\033[0;31m'
CYAN='\033[0;36m'
NC='\033[0m' # No Color

echo -e "${CYAN}======================================================================${NC}"
echo -e "${CYAN} IQ Trading AI — System Setup & Dependency Verification Inspector     ${NC}"
echo -e "${CYAN}======================================================================${NC}"

MISSING_DEPS=()

check_command() {
    local cmd="$1"
    local name="$2"
    if command -v "$cmd" &> /dev/null; then
        echo -e "[ ${GREEN}OK${NC} ] Found $name ($cmd)"
        return 0
    else
        echo -e "[ ${RED}MISSING${NC} ] $name ($cmd) is not installed."
        MISSING_DEPS+=("$name")
        return 1
    fi
}

echo -e "\n${YELLOW}Step 1: Inspecting System Prerequisites...${NC}"
check_command "python3" "Python 3"
if command -v "pip3" &> /dev/null || python3 -m pip --version &> /dev/null; then
    echo -e "[ ${GREEN}OK${NC} ] Found Python Pip (pip3 / python3 -m pip)"
else
    echo -e "[ ${RED}MISSING${NC} ] Python Pip (pip3)"
    MISSING_DEPS+=("Python Pip")
fi
check_command "java" "Java JDK"
check_command "git" "Git VCS"
check_command "curl" "Curl Utility"
check_command "sqlite3" "SQLite3"

if [ ${#MISSING_DEPS[@]} -gt 0 ]; then
    echo -e "\n${YELLOW}Notice: Missing system components detected: ${MISSING_DEPS[*]}${NC}"
    if command -v apt-get &> /dev/null; then
        SUDO_CMD=""
        if command -v sudo &> /dev/null; then
            SUDO_CMD="sudo"
        fi
        echo -e "Attempting automatic installation via apt-get..."
        $SUDO_CMD apt-get update -y || true
        for dep in "${MISSING_DEPS[@]}"; do
            if [ "$dep" == "Python 3" ] || [ "$dep" == "Python Pip" ]; then
                $SUDO_CMD apt-get install -y python3 python3-pip python3-venv python3-dev || python3 -m ensurepip --upgrade || true
            elif [ "$dep" == "Java JDK" ]; then
                $SUDO_CMD apt-get install -y openjdk-17-jdk || true
            elif [ "$dep" == "Git VCS" ]; then
                $SUDO_CMD apt-get install -y git || true
            elif [ "$dep" == "Curl Utility" ]; then
                $SUDO_CMD apt-get install -y curl || true
            elif [ "$dep" == "SQLite3" ]; then
                $SUDO_CMD apt-get install -y sqlite3 libsqlite3-dev || true
            fi
        done
    elif [[ "$OSTYPE" == "darwin"* ]] && command -v brew &> /dev/null; then
        echo -e "Attempting automatic installation via Homebrew (brew)..."
        for dep in "${MISSING_DEPS[@]}"; do
            if [ "$dep" == "Python 3" ] || [ "$dep" == "Python Pip" ]; then
                brew install python3
            elif [ "$dep" == "Java JDK" ]; then
                brew install openjdk@17
            elif [ "$dep" == "Git VCS" ]; then
                brew install git
            elif [ "$dep" == "Curl Utility" ]; then
                brew install curl
            elif [ "$dep" == "SQLite3" ]; then
                brew install sqlite
            fi
        done
    else
        python3 -m ensurepip --upgrade || true
        echo -e "${YELLOW}Please install missing components manually if needed: ${MISSING_DEPS[*]}${NC}"
    fi
else
    echo -e "${GREEN}All core system prerequisites are satisfied!${NC}"
fi

echo -e "\n${YELLOW}Step 2: Setting up Python Virtual Environment & FastAPI Backend...${NC}"
if [ ! -d "venv" ]; then
    python3 -m venv venv
    echo -e "${GREEN}Created virtual environment 'venv'.${NC}"
else
    echo -e "${GREEN}Virtual environment 'venv' already exists.${NC}"
fi

echo -e "Activating virtual environment and installing backend dependencies..."
source venv/bin/activate
python3 -m pip install --upgrade pip
if [ -f "backend/requirements.txt" ]; then
    python3 -m pip install -r backend/requirements.txt
    echo -e "${GREEN}Backend requirements installed successfully.${NC}"
else
    echo -e "${RED}Warning: backend/requirements.txt not found.${NC}"
fi

echo -e "\n${YELLOW}Step 3: Running Python Quantitative & Engine Unit Tests...${NC}"
if [ -d "backend/tests" ]; then
    export PYTHONPATH=backend
    python3 -m unittest backend/tests/test_engines_unittest.py -v
    echo -e "${GREEN}Python unit tests passed successfully!${NC}"
else
    echo -e "${YELLOW}No Python tests directory found, skipping.${NC}"
fi

echo -e "\n${YELLOW}Step 4: Verifying Android Gradle Wrapper & Project Build Setup...${NC}"
if [ -f "./gradlew" ]; then
    chmod +x ./gradlew
    echo -e "${GREEN}Gradle wrapper is ready. Run './gradlew testDebugUnitTest' or './gradlew assembleDebug' to build the Android app.${NC}"
else
    echo -e "${YELLOW}Gradle wrapper not found in root directory.${NC}"
fi

echo -e "\n${CYAN}======================================================================${NC}"
echo -e "${GREEN} SUCCESS: IQ Trading AI System Setup & Verification Complete!         ${NC}"
echo -e "${CYAN}======================================================================${NC}"
echo -e "To start the FastAPI backend server, run:"
echo -e "  source venv/bin/activate"
echo -e "  cd backend && uvicorn app.main:app --host 0.0.0.0 --port 8000 --reload\n"
