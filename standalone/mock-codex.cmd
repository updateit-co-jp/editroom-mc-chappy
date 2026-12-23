@echo off
set SCRIPT_DIR=%~dp0
where py >nul 2>nul
if %errorlevel%==0 (
  py -3 "%SCRIPT_DIR%mock-app-server.py"
) else (
  python "%SCRIPT_DIR%mock-app-server.py"
)
