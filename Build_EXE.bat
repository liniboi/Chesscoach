@echo off
setlocal
cd /d "%~dp0"
echo === Chess Coach: build native EXE ===

where mvn >nul 2>nul
if errorlevel 1 ( echo Maven not found on PATH. & pause & exit /b 1 )
where jpackage >nul 2>nul
if errorlevel 1 ( echo jpackage not found. Install a JDK 17+ and add it to PATH. & pause & exit /b 1 )

call mvn -q package
if errorlevel 1 ( echo Maven build failed. & pause & exit /b 1 )

if exist build_input rmdir /s /q build_input
if exist dist rmdir /s /q dist
mkdir build_input
copy /y target\ChessCoach.jar build_input\ChessCoach.jar >nul

jpackage --type app-image --name ChessCoach --input build_input --main-jar ChessCoach.jar --main-class chesscoach.Main --dest dist --add-modules java.base,java.desktop,java.logging,java.net.http,java.management,jdk.unsupported,jdk.crypto.ec --java-options "-Xmx384m" --java-options "-XX:+UseSerialGC" --java-options "-XX:MaxHeapFreeRatio=30" --java-options "-XX:MinHeapFreeRatio=10"
if errorlevel 1 ( echo jpackage failed. & pause & exit /b 1 )

rmdir /s /q build_input
echo.
echo Done. Double-click dist\ChessCoach\ChessCoach.exe
pause