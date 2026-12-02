@echo off
rem Khoi dong ung dung Desktop. Doi Backend bang bien moi truong BACKEND_URL (mac dinh http://localhost:8080).
title VietBus Card - Desktop
cd /d "%~dp0"
set "JAR=desktop\target\vietbus-desktop.jar"
set "OPENS=--add-opens java.base/java.security=ALL-UNNAMED --add-opens java.base/java.math=ALL-UNNAMED --add-opens java.base/java.util=ALL-UNNAMED --add-opens java.base/java.util.concurrent.atomic=ALL-UNNAMED --add-opens java.base/java.lang=ALL-UNNAMED --add-opens java.base/java.nio=ALL-UNNAMED"
if not exist "%JAR%" (
    echo [INFO] Chua co %JAR%, dang build bang Maven...
    call mvn -q -B package -DskipTests -pl desktop -am
    if errorlevel 1 goto :fail
)
java %OPENS% -jar "%JAR%" %*
goto :end
:fail
echo [LOI] Build that bai. Da chay scripts\setup-jcardsim.sh (Git Bash) chua?
:end
pause
