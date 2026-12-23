@echo off
title Stick Rissa - server
if not exist "%~dp0server.ps1" (
  echo Estrai prima tutto lo zip in una cartella, poi riapri questo file.
  pause
  exit /b 1
)
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0server.ps1"
pause
