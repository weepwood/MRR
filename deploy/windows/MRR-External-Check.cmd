@echo off
setlocal EnableExtensions DisableDelayedExpansion
chcp 65001 >nul
if not defined JAVA_HOME goto missing
if not exist "%JAVA_HOME%\bin\java.exe" goto missing
if not defined MRR_CHECK_ROOT set "MRR_CHECK_ROOT=C:\MRR"
pushd "%~dp0" || exit /b 2
if not "%~2"=="" goto invalid
if not "%~1"=="" goto analyze
echo 正在只读检查本机 MRR，默认不连接数据库。
"%JAVA_HOME%\bin\java.exe" --source 21 ".\ExternalAccessCheck.java" --run "%MRR_CHECK_ROOT%" "."
if errorlevel 1 goto failed
goto result

:analyze
if /I not "%~x1"==".json" goto invalid
echo 正在离线分析脱敏报告，不采集本机信息。
"%JAVA_HOME%\bin\java.exe" --source 21 ".\ExternalAccessCheck.java" --analyze "%~f1" "."
if errorlevel 1 goto failed

:result
echo 完成。请在工具目录中打开上方新建文件夹内的 review.md。
popd
pause
exit /b 0

:invalid
echo 请双击运行，或拖入一个脱敏 JSON 文件。
:failed
echo 未完成。请核对安装目录、报告格式、工具文件和读写权限。
popd
pause
exit /b 2

:missing
echo 需要 JDK 21，请核对 JAVA_HOME。
pause
exit /b 2
