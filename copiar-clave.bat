@echo off
rem Copia al portapapeles la clave con la que este PC firma la app (para GitHub).
set "K=%USERPROFILE%\.android\debug.keystore"
if not exist "%K%" (
  echo No encuentro %K%
  echo Usa el PC con el que compilaste la app que tienes en el movil.
  pause
  exit /b 1
)
powershell -NoProfile -Command "[Convert]::ToBase64String([IO.File]::ReadAllBytes($env:K)) | Set-Clipboard"
echo Clave copiada. Pegala en GitHub como secreto CLAVE_FIRMA.
echo No la compartas con nadie.
pause
