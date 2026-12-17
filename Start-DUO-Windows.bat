@echo off
title DUO — Windows <-> Android
set ELECTRON_RUN_AS_NODE=
cd /d "%~dp0windows-app"

rem Always prefer launching the standalone packaged .exe if built!
for /f "delims=" %%F in ('dir /b /o-d "release\DUO-Portable-*.exe" 2^>nul') do (
  start "" "%~dp0windows-app\release\%%F"
  exit /b 0
)

if not exist "dist-electron\main.js" (
  call npm run build
)
call .\node_modules\.bin\electron.cmd .
