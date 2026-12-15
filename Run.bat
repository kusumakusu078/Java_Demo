@echo off
title Electricity Bill Calculator
cd /d "%~dp0"
echo ========================================================
echo        Starting Electricity Bill Calculator
echo       Database: SQLite (electricity.db)
echo       Web UI  : http://localhost:8080/
echo ========================================================
echo.
java -cp "lib/*;out" electricity.WebApp
pause

