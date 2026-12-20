@echo off
rem Builds the signed release of Glyph Lab and installs it on the phone over USB.
rem Needs keystore.properties + keystore\ next to this file (back them up!).
cd /d "%~dp0"
set "JAVA_HOME=C:\Program Files\Android\Android Studio\jbr"
call gradlew.bat assembleRelease || goto :fail
"%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe" install -r app\build\outputs\apk\release\app-release.apk || goto :fail
echo.
echo Glyph Lab updated.
pause
exit /b 0
:fail
echo.
echo Something went wrong. Is the phone plugged in with USB debugging on?
pause
exit /b 1
