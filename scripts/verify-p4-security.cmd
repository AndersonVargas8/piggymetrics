@echo off
setlocal
set MODE=%1
if "%MODE%"=="" set MODE=hardened
powershell -ExecutionPolicy Bypass -File "%~dp0verify-p4-security.ps1" -Mode %MODE%
exit /b %ERRORLEVEL%
