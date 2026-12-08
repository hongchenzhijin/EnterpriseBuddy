@echo off
title Enterprise Buddy
cd /d "%~dp0"
if exist runtime\bin\java.exe goto download
if not exist pom.xml goto notextracted
where mvn >nul 2>nul || goto nomaven

rem The source code: build it first.
call mvn -q -B -DskipTests package || goto failed
set "JAVA=java"
set "JAR=target\enterprise-buddy.jar"
goto run

:download
set "JAVA=runtime\bin\java.exe"
set "JAR=enterprise-buddy.jar"

:run
if not exist .env copy .env.example .env >nul
findstr /r /c:"^ILMU_API_KEY=." .env >nul || echo The AI is off. To turn it on, put your ILMU API key in the .env file and run this again.
echo Enterprise Buddy opens in your browser. Keep this window open while you use it.
start "" /min cmd /c "curl -s -o nul --retry 60 --retry-delay 1 --retry-connrefused http://127.0.0.1:8090/healthz & start http://localhost:8090"
"%JAVA%" -jar "%JAR%"
goto failed

:notextracted
echo Please extract the zip first: right-click it, choose Extract All, then double-click run.bat in the extracted folder.
goto failed

:nomaven
echo This is the source code, which needs JDK 21 and Maven.
echo To run the app without installing anything, download EnterpriseBuddy-windows.zip from:
echo https://github.com/hongchenzhijin/EnterpriseBuddy/releases/latest

:failed
pause
