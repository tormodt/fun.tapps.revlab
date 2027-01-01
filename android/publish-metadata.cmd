@echo off
setlocal enabledelayedexpansion

if not defined JAVA_HOME (
    for /d %%D in ("C:\Program Files\Microsoft\jdk-21*") do (
        if exist "%%D\bin\jlink.exe" set "JAVA_HOME=%%D"
    )
)
if not defined ANDROID_HOME (
    if exist "C:\Tormod\Dev\AndroidSDK" set "ANDROID_HOME=C:\Tormod\Dev\AndroidSDK"
)
if not defined GRADLE_USER_HOME (
    if exist "C:\Tormod\Dev\gradle-home" set "GRADLE_USER_HOME=C:\Tormod\Dev\gradle-home"
)

set "PATH=%JAVA_HOME%\bin;%ANDROID_HOME%\platform-tools;%PATH%"

set "CREDS="
if exist "%~dp0play-service-account.json" set "CREDS=%~dp0play-service-account.json"
if not defined CREDS if exist "%~dp0..\..\play-service-account.json" set "CREDS=%~dp0..\..\play-service-account.json"
if not defined CREDS if defined PLAY_SERVICE_ACCOUNT_JSON if exist "%PLAY_SERVICE_ACCOUNT_JSON%" set "CREDS=%PLAY_SERVICE_ACCOUNT_JSON%"

if not defined CREDS (
    echo ERROR: Missing play-service-account.json!
    echo Place it at "%~dp0play-service-account.json" or shared at "%~dp0..\..\play-service-account.json"
    exit /b 1
)

pushd "%~dp0"
echo Uploading Google Play Store listing, details, and graphics for Rev Lab...
call gradlew.bat publishMobileReleaseListing --rerun
set "ERR=!ERRORLEVEL!"
popd
exit /b !ERR!
