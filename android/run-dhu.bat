@echo off
rem Android Auto DHU(차량 화면 에뮬레이터) 실행
rem  1) 휴대폰: Android Auto 개발자 모드 + "헤드 유닛 서버 시작"
rem  2) USB 연결 후 이 파일을 더블클릭
chcp 65001 >nul
setlocal

rem SDK 위치: ANDROID_HOME > Android Studio 기본 위치 > 이 저장소 빌드용 휴대용 SDK
set "SDK=%ANDROID_HOME%"
if not exist "%SDK%\platform-tools\adb.exe" set "SDK=%LOCALAPPDATA%\Android\Sdk"
if not exist "%SDK%\platform-tools\adb.exe" set "SDK=%LOCALAPPDATA%\nav-app-android-tools\sdk"
if not exist "%SDK%\platform-tools\adb.exe" (
  echo [오류] Android SDK 를 찾지 못했습니다. ANDROID_HOME 을 설정하세요.
  pause & exit /b 1
)
if not exist "%SDK%\extras\google\auto\desktop-head-unit.exe" (
  echo [오류] DHU 가 없습니다. SDK Manager ^> SDK Tools ^> Android Auto Desktop Head Unit Emulator 를 설치하세요.
  pause & exit /b 1
)

"%SDK%\platform-tools\adb.exe" forward tcp:5277 tcp:5277
if errorlevel 1 (
  echo [오류] 휴대폰이 연결되지 않았습니다. USB 디버깅 허용을 확인하세요.
  pause & exit /b 1
)

cd /d "%SDK%\extras\google\auto"
desktop-head-unit.exe
pause
