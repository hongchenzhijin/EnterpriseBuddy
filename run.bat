@echo off
cd /d "%~dp0"
if not exist .env copy .env.example .env >nul && echo Put your ILMU API key in .env, then run this again to switch the AI on.
call mvn -q -B -DskipTests package || exit /b 1
start "" http://127.0.0.1:8090
java -jar target\enterprise-buddy.jar
