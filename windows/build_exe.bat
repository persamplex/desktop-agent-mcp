@echo off
setlocal
cd /d "%~dp0"
py -m pip install -r requirements.txt "pyinstaller>=6.11,<7"
if errorlevel 1 goto failed
py build_exe.py
if errorlevel 1 goto failed
echo.
echo Build complete. See READY path above.
pause
exit /b 0
:failed
echo Build failed. See the error above.
pause
exit /b 1
