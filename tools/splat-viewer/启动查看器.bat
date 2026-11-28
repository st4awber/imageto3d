@echo off
chcp 65001 >nul
cd /d "%~dp0"
echo.
echo   ============================================
echo    3DGS Viewer  -  SHARP 输出预览
echo   ============================================
echo.
echo   启动本地服务器 http://localhost:8791
echo   浏览器会自动打开
echo.
echo   模型文件在 models\ 目录：
echo     sharp_clean_36k.ply    1.97 MB   36864 高斯   ^<-- 先用这个
echo     sharp_clean_149k.ply   7.88 MB  147456 高斯
echo     sharp_clean.ply       31.50 MB  589824 高斯
echo.
echo   关闭这个窗口即停止服务
echo.

start "" http://localhost:8791

where python >nul 2>nul
if %errorlevel%==0 (
  python -m http.server 8791
) else (
  where node >nul 2>nul
  if %errorlevel%==0 (
    node -e "const h=require('http'),f=require('fs'),p=require('path');h.createServer((q,s)=>{let u=q.url==='/'?'/index.html':q.url;u=decodeURIComponent(u.split('?')[0]);const fp=p.join(process.cwd(),u);f.readFile(fp,(e,d)=>{if(e){s.writeHead(404);s.end('404');return}const ext=p.extname(fp);const m={'.html':'text/html; charset=utf-8','.js':'application/javascript; charset=utf-8','.ply':'application/octet-stream'}[ext]||'application/octet-stream';s.writeHead(200,{'Content-Type':m});s.end(d)})}).listen(8791,()=>console.log('http://localhost:8791'))"
  ) else (
    echo.
    echo   [错误] 没找到 python 或 node。
    echo   请装其中一个，或直接用 Chrome 打开 index.html
    echo   注意：直接用 file:// 打开时，拖拽文件仍然可用。
    echo.
    pause
  )
)
pause
