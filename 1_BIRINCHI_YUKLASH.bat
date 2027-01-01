@echo off
chcp 65001 >nul
echo ======================================================
echo   J.A.R.V.I.S. MOBILE - BIRINCHI MARTA GITHUBGA YUKLASH
echo ======================================================
echo.
echo GitHubda yaratgan yangi repozitoriy ssilkasini tashlang.
echo Misol: https://github.com/login/jarvis-mobile.git
echo.
set /p repo_url=GitHub ssilka: 
if "%repo_url%"=="" (
    echo [XATO] Ssilka kiritilmadi!
    pause
    exit /b 1
)
git init
git add .
git commit -m "JARVIS Mobile v1.0 - 1-kun"
git branch -M main
git remote remove origin 2>nul
git remote add origin %repo_url%
git push -u origin main
echo.
echo ======================================================
echo [TAYYOR] GitHub -> Actions bo'limida 2-3 daqiqadan
echo keyin JARVIS_Mobile_v1_Day1 APK tayyor bo'ladi!
echo ======================================================
pause
