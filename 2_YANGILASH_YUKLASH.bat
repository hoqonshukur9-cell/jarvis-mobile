@echo off
chcp 65001 >nul
echo ==========================================
echo   J.A.R.V.I.S. MOBILE - GITHUBGA YUKLASH
echo ==========================================
git add .
set /p msg=Yangilanish izohi (Enter = update): 
if "%msg%"=="" set msg=JARVIS Mobile update
git commit -m "%msg%"
git push
echo.
echo [OK] GitHubga yuklandi! 2-3 daqiqadan keyin Actions dan APK ni oling.
pause
