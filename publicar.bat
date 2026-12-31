@echo off
setlocal
rem ================================================================
rem  Compila la app y la deja en el NAS para que el movil se actualice.
rem  CAMBIA ESTA LINEA por la carpeta compartida de tu NAS:
set "NAS=\\192.168.1.50\CuentasCasa"
rem ================================================================

cd /d "%~dp0"
set "JAVA_HOME=C:\Program Files\Android\Android Studio\jbr"
set "PATH=%JAVA_HOME%\bin;%PATH%"

if not exist "%NAS%\" (
  echo No encuentro la carpeta del NAS: %NAS%
  echo Abrela una vez en el Explorador de archivos e inicia sesion, o corrige la linea NAS= de este archivo.
  pause
  exit /b 1
)

echo Compilando...
call gradlew.bat assembleDebug
if errorlevel 1 (
  echo ERROR al compilar.
  pause
  exit /b 1
)

set /p VC=<app\version.txt
echo Copiando el APK al NAS...
copy /y "app\build\outputs\apk\debug\app-debug.apk" "%NAS%\CuentasDeCasa.apk" >nul
if errorlevel 1 (
  echo ERROR al copiar al NAS.
  pause
  exit /b 1
)
> "%NAS%\version.json" echo {"versionCode":%VC%,"apk":"CuentasDeCasa.apk"}

echo.
echo Listo: version %VC% publicada en %NAS%
echo Abre la app en el movil y pulsa "Actualizar".
pause
