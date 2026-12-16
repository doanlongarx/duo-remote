@echo off
title DUO — Windows <-> Android
set ELECTRON_RUN_AS_NODE=
cd /d "%~dp0windows-app"
if not exist "dist-electron\main.js" (
  call npm run build
)
call .\node_modules\.bin\electron.cmd .
