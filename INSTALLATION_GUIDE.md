# IQ Trading AI — คู่มือและวิธีการติดตั้งระบบแบบสมบูรณ์ (Comprehensive Installation Guide)

คู่มือนี้จัดทำขึ้นเพื่อแนะนำขั้นตอนการติดตั้ง, การตรวจสอบความพร้อมของระบบ (System Requirements Check), การเตรียมสภาพแวดล้อม (Environment Setup), และการเปิดใช้งานระบบ **AI Trading Terminal** ทั้งฝั่ง Android Native App (Kotlin / Jetpack Compose) และฝั่ง Python FastAPI Quantitative Backend

---

## 📋 1. ความต้องการของระบบ (System Requirements)

ก่อนทำการติดตั้ง ระบบจะตรวจสอบความพร้อมของซอฟต์แวร์พื้นฐานดังต่อไปนี้:
1. **Operating System**: Windows 10/11, Linux (Ubuntu 20.04+ / Debian 11+), หรือ macOS (Monterey+)
2. **Python**: Python 3.10 หรือสูงกว่า พร้อม `pip` และ `venv`
3. **Java Development Kit (JDK)**: JDK 17 หรือ JDK 21 (สำหรับคอมไพล์ Android Gradle Build)
4. **Gradle**: Gradle 8.x (หรือใช้ Gradle Wrapper `./gradlew` / `gradlew.bat` ที่มากับโปรเจกต์)
5. **Git**: สำหรับจัดการและโคลนซอร์สโค้ด
6. **SQLite3**: สำหรับฐานข้อมูลภายในเครื่อง (Local Room / SQLite)

---

## 🚀 2. สคริปต์ตรวจความต้องการและติดตั้งอัตโนมัติ

เราได้จัดเตรียมสคริปต์ตรวจสอบระบบและติดตั้งอัตโนมัติรองรับทั้งระบบปฏิบัติการ Windows และ Linux/macOS:

### สำหรับ Windows (`setup_system.bat` และ `run_backend.bat`):
1. ติดตั้งและตรวจสอบความพร้อมของระบบ (ทำครั้งแรกหรือเมื่อต้องการตรวจสอบระบบ):
```cmd
setup_system.bat
```
2. เปิดใช้งานเซิร์ฟเวอร์ FastAPI Backend (คลิกขวา/ดับเบิลคลิกไฟล์ `run_backend.bat` หรือรันผ่าน cmd):
```cmd
run_backend.bat
```
*ไฟล์ `run_backend.bat` จะตรวจสอบ `venv` และ `.env` ให้อัตโนมัติ (หากขาดจะเรียก `setup_system.bat` ให้ทันที), ตรวจสอบพอร์ต `8000`, แสดง URL เชื่อมต่อ (Localhost / Swagger `/docs` / Android Emulator `10.0.2.2:8000`), และเปิดเซิร์ฟเวอร์ในโหมดพัฒนา `0.0.0.0:8000 --reload`*

### สำหรับ Linux / macOS (`setup_system.sh`):
เปิด Terminal ที่โฟลเดอร์หลักของโปรเจกต์ แล้วรันคำสั่ง:
```bash
chmod +x setup_system.sh
./setup_system.sh
```

### การทำงานของสคริปต์:
1. **System Health Check**: ตรวจสอบว่าในเครื่องมี `python`, `pip`, `java`, `git`, `curl`, และ `sqlite3` หรือไม่
2. **Missing Dependency Check**: หากพบว่าขาดเครื่องมือใด ระบบจะช่วยดาวน์โหลดติดตั้งอัตโนมัติ (ผ่าน `winget` บน Windows หรือ `apt-get`/`brew` บน Linux/macOS) หรือแจ้งคำแนะนำในการติดตั้ง
3. **Python Virtual Environment**: สร้างโฟลเดอร์ `venv` อัตโนมัติและติดตั้งแพ็กเกจที่จำเป็นใน `backend/requirements.txt`
4. **Verification Test Suites**: รันชุดทดสอบ Python Unit Tests ยืนยันความถูกต้องของระบบ Quantitative & AI Engines 100%

---

## 🛠️ 3. ขั้นตอนการติดตั้งด้วยตนเอง (Manual Installation)

หากท่านต้องการติดตั้งทีละขั้นตอนด้วยตนเอง สามารถทำตามวิธีด้านล่างนี้:

### ขั้นตอนที่ A: ติดตั้ง Python Backend & FastAPI
**บน Windows (CMD / PowerShell):**
```cmd
python -m venv venv
call venv\Scripts\activate.bat
python -m pip install --upgrade pip
python -m pip install -r backend\requirements.txt
set PYTHONPATH=backend
python -m unittest backend\tests\test_engines_unittest.py -v
```

**บน Linux / macOS:**
```bash
python3 -m venv venv
source venv/bin/activate
pip install --upgrade pip
pip install -r backend/requirements.txt
PYTHONPATH=backend python3 -m unittest backend/tests/test_engines_unittest.py -v
```

### ขั้นตอนที่ B: รัน Python FastAPI Server
**บน Windows (แนะนำให้ใช้ `run_backend.bat` หรือรันคำสั่งตรง):**
```cmd
run_backend.bat
```
หรือรันด้วยตนเอง:
```cmd
call venv\Scripts\activate.bat
cd backend
uvicorn app.main:app --host 0.0.0.0 --port 8000 --reload
```

**บน Linux / macOS:**
```bash
source venv/bin/activate
cd backend
uvicorn app.main:app --host 0.0.0.0 --port 8000 --reload
```
*เมื่อเซิร์ฟเวอร์รันสำเร็จ สามารถเปิดเบราว์เซอร์ตรวจสอบสถานะได้ที่: `http://localhost:8000/health` และเอกสาร API ที่ `http://localhost:8000/docs`*

### ขั้นตอนที่ C: ติดตั้งและคอมไพล์ Android App (Kotlin / Compose)
**บน Windows:**
```cmd
gradlew.bat testDebugUnitTest
gradlew.bat assembleDebug
```

**บน Linux / macOS:**
```bash
./gradlew testDebugUnitTest
./gradlew assembleDebug
```
*ไฟล์ APK จะถูกสร้างขึ้นที่: `app/build/outputs/apk/debug/app-debug.apk`*

---

## ⚙️ 4. การตั้งค่าสตรีมมิ่งและคีย์ลับ (Configuration)
1. คัดลอกไฟล์ตัวอย่าง `.env.example` เป็น `.env`:
   - Windows: `copy .env.example .env`
   - Linux/macOS: `cp .env.example .env`
2. แก้ไขค่าคีย์ลับหรือ URL ของ Backend ใน `.env` หากต้องการเชื่อมต่อบริการภายนอก เช่น Telegram Bot API หรือ Firebase Firestore

---

## 🔍 5. การแก้ไขปัญหาเบื้องต้น (Troubleshooting)
- **Error: `python is not recognized`**: กรุณาติดตั้ง Python 3 และทำเครื่องหมายติ๊กถูก "Add Python to PATH" ระหว่างการติดตั้ง
- **Error: `JAVA_HOME is not set`**: กรุณาติดตั้ง OpenJDK 17 และตั้งค่าระบบตัวแปรสิ่งแวดล้อม `JAVA_HOME`
- **Error: Gradle build timeout**: ตรวจสอบพื้นที่ว่างในดิสก์ และใช้ `./gradlew --refresh-dependencies` หรือ `gradlew.bat --refresh-dependencies` เพื่อซิงค์ไลบรารีใหม่
