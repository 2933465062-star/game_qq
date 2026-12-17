@echo off
chcp 65001 >nul
cd /d "%~dp0"
echo ============================================
echo   球球大作战 - 本地联机服务器
echo ============================================
echo.
where node >nul 2>nul
if errorlevel 1 (
  echo [错误] 未检测到 Node.js，请先安装 Node.js 后重试。
  echo 下载地址: https://nodejs.org/
  pause
  exit /b 1
)
echo 服务器启动后:
echo   电脑浏览器打开 http://localhost:8787/
echo   手机在同一 Wi-Fi 下打开 http://电脑IP:8787/
echo   安卓 APK 联机地址填 ws://电脑IP:8787
echo   按 Ctrl+C 停止服务器
echo.
node server/server.js
pause
