@echo off
cd /d "%~dp0"
if not exist .env copy .env.example .env >nul && echo Put your ILMU API key in .env, then run this again to switch the AI on.
call mvn -q -B -DskipTests package || exit /b 1
start "" http://localhost:8090
java -jar target\enterprise-buddy.jar
