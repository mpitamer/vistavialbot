@echo off
rem Vista Vial - arranque en Windows. Cierra esta ventana o pulsa Ctrl+C para detener el bot.
setlocal
cd /d "%~dp0"
title Vista Vial
chcp 65001 >nul

if not exist "vistavialbot.jar" (
  echo No se encuentra vistavialbot.jar en esta carpeta.
  echo Descargalo de la seccion Releases del repositorio o compilalo con: mvn clean package
  pause
  exit /b 1
)

rem Java incluido en la carpeta (paquete portable) o, si no, el del sistema.
set "JAVA=java"
if defined JAVA_HOME set "JAVA=%JAVA_HOME%\bin\java.exe"
if exist "runtime\bin\java.exe" set "JAVA=runtime\bin\java.exe"
"%JAVA%" -version >nul 2>&1 || (
  echo No se encuentra Java. Instala Java 21 o superior: https://adoptium.net/
  pause
  exit /b 1
)

"%JAVA%" -Dstdout.encoding=UTF-8 -Dstderr.encoding=UTF-8 -jar vistavialbot.jar %*
if errorlevel 1 pause
exit /b %errorlevel%
