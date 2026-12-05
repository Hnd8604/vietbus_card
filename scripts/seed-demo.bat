@echo off
rem Tao du lieu demo (1 tuan di lai cua 13 the) - ban Windows cua scripts/seed-demo.sh.
rem Can Docker (PostgreSQL). Backend va Desktop phai dang TAT. Database buscard duoc sao luu, data\ va cards\ cu
rem duoc chuyen sang backups\<thoi diem>\.
rem Dung: scripts\seed-demo.bat [-SkipBuild]
title VietBus Card - Seed du lieu demo
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0seed-demo.ps1" %*
set "RC=%ERRORLEVEL%"
pause
exit /b %RC%
