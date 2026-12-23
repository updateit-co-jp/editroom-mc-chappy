@echo off
setlocal EnableExtensions DisableDelayedExpansion

rem Windows launcher for the project-local Maven 3.9.11 distribution.
rem Keep this file CRLF-terminated. Do not embed multiline PowerShell
rem commands here: CMD's caret continuation is sensitive to line endings.
set "PROJECT_ROOT=%~dp0"
set "BOOTSTRAP=%PROJECT_ROOT%tools\bootstrap-maven.ps1"
set "POWERSHELL_EXE=%SystemRoot%\System32\WindowsPowerShell\v1.0\powershell.exe"
set "MAVEN_CMD=%PROJECT_ROOT%.mvn\wrapper\apache-maven-3.9.11\bin\mvn.cmd"

if not exist "%POWERSHELL_EXE%" goto missing_powershell
if not exist "%BOOTSTRAP%" goto missing_bootstrap

"%POWERSHELL_EXE%" -NoProfile -NonInteractive -ExecutionPolicy Bypass -File "%BOOTSTRAP%"
if errorlevel 1 goto bootstrap_failed
if not exist "%MAVEN_CMD%" goto missing_maven

pushd "%PROJECT_ROOT%"
if errorlevel 1 goto chdir_failed
call "%MAVEN_CMD%" %*
set "MAVEN_EXIT_CODE=%ERRORLEVEL%"
popd
exit /b %MAVEN_EXIT_CODE%

:missing_powershell
echo ERROR: Windows PowerShell 5.1 was not found. 1>&2
exit /b 1

:missing_bootstrap
echo ERROR: Maven bootstrap script not found: "%BOOTSTRAP%" 1>&2
exit /b 1

:bootstrap_failed
echo ERROR: Maven bootstrap failed. See the error above. 1>&2
exit /b 1

:missing_maven
echo ERROR: Maven 3.9.11 was not installed successfully. 1>&2
exit /b 1

:chdir_failed
echo ERROR: Cannot access the project root: "%PROJECT_ROOT%" 1>&2
exit /b 1
