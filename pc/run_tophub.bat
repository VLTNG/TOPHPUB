@echo off
chcp 65001 >nul
cd /d "%~dp0"
where py >nul 2>nul
if %errorlevel%==0 (
  py -3 tophub_pc.py
) else (
  python tophub_pc.py
)
if errorlevel 1 pause
