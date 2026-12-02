@echo off
rem Khoi dong Backend (cong 8080). Tham so them duoc chuyen cho Spring, vi du: --spring.profiles.active=postgres
title VietBus Backend (cong 8080)
cd /d "%~dp0"
set "JAR=backend\target\backend-1.0.0-SNAPSHOT.jar"
if not exist "%JAR%" (
    echo [INFO] Chua co %JAR%, dang build bang Maven...
    call mvn -q -B install -DskipTests -pl backend -am
    if errorlevel 1 goto :fail
)
java -jar "%JAR%" %*
goto :end
:fail
echo [LOI] Build that bai. Da chay scripts\setup-jcardsim.sh (Git Bash) chua?
:end
pause
