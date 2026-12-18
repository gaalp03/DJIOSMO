@echo off
rem Lumaia Remote - egykattintasos build (Windows). Reszletek: build.ps1 es docs\TELEPITES.md
powershell -NoProfile -ExecutionPolicy Bypass -File "%~dp0build.ps1" %*
set ERR=%ERRORLEVEL%
echo.
if "%ERR%"=="0" (echo Build kesz: dist\ mappa) else (echo A build hibaval allt le: %ERR%)
pause
exit /b %ERR%
