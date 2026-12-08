@echo off
setlocal EnableExtensions
cd /d "%~dp0"

echo ==========================================
echo MyDownloader - Upload changes to GitHub
echo ==========================================
echo.

where git >nul 2>nul
if errorlevel 1 (
  echo ERROR: Git is not installed or not available in PATH.
  goto :error
)

if not exist ".git" (
  echo ERROR: This folder is not a Git repository.
  echo.
  echo Clone your GitHub repository first, then copy the project files
  echo into that cloned folder. Keep its .git folder, then run this BAT.
  goto :error
)

echo Current branch:
git branch --show-current
echo.
echo Pending changes:
git status --short
echo.
set /p CONFIRM=Upload project changes to origin/main? (Y/N):
if /I not "%CONFIRM%"=="Y" exit /b 0

git add -A
if errorlevel 1 goto :error

git diff --cached --quiet
if not errorlevel 1 (
  echo No new changes to commit. Pushing existing commits...
  git push origin HEAD:main
  if errorlevel 1 goto :error
  goto :success
)

set /p MSG=Commit message (Enter for default):
if "%MSG%"=="" set "MSG=Update MyDownloader project"
git commit -m "%MSG%"
if errorlevel 1 goto :error

git push origin HEAD:main
if errorlevel 1 goto :error

:success
echo.
echo Upload completed. Check GitHub Actions for the APK build result.
pause
exit /b 0

:error
echo.
echo Upload failed. Read the error above and correct the Git setup.
pause
exit /b 1
