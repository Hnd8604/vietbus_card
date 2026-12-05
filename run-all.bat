@echo off
rem Chay toan bo VietBus Card (PostgreSQL + Backend + Desktop) - ban Windows cua run-all.sh.
rem Can JDK 21, Maven, Docker Desktop. Dong Desktop hoac Ctrl+C thi Backend va PostgreSQL cung tat.
rem Dung: run-all.bat [-SkipBuild] [-Seed] [-KeepDb] [-BackendOnly] [-DesktopOnly] [-Stop]
title VietBus Card
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0run-all.ps1" %*
set "RC=%ERRORLEVEL%"
if not "%RC%"=="0" pause
exit /b %RC%
