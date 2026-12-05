@echo off
rem Khoi dong Backend (cong 8080). Tham so them duoc chuyen cho Spring, vi du: --server.port=9090
rem CSDL: bat PostgreSQL bang docker compose, tru khi da dat BUSCARD_DB_URL tro toi mot PostgreSQL co san.
title VietBus Backend (cong 8080)
cd /d "%~dp0"
if defined BUSCARD_DB_URL goto :db_ready
echo [INFO] Khoi dong PostgreSQL (docker compose)...
docker compose up -d postgres
if errorlevel 1 (
    echo [LOI] Khong bat duoc PostgreSQL. Da cai va mo Docker Desktop chua?
    goto :end
)
set /a TRIES=0
:db_wait
docker compose exec -T postgres pg_isready -q -h 127.0.0.1 -U buscard -d postgres >nul 2>&1
if not errorlevel 1 goto :db_ready
set /a TRIES+=1
if %TRIES% geq 60 (
    echo [LOI] PostgreSQL khong san sang sau 60 giay ^(docker compose logs postgres^)
    goto :end
)
timeout /t 1 /nobreak >nul
goto :db_wait
:db_ready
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
