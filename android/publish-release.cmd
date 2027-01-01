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

set "KS="
if exist "%~dp0keystore.properties" set "KS=%~dp0keystore.properties"
if not defined KS if exist "%~dp0..\..\keystore.properties" set "KS=%~dp0..\..\keystore.properties"
if not defined KS (
    echo ERROR: Missing keystore.properties!
    echo Place it at "%~dp0keystore.properties" or shared at "%~dp0..\..\keystore.properties"
    echo Refusing to publish a dev-sideload-signed bundle to Google Play.
    exit /b 1
)

set "CREDS="
if exist "%~dp0play-service-account.json" set "CREDS=%~dp0play-service-account.json"
if not defined CREDS if exist "%~dp0..\..\play-service-account.json" set "CREDS=%~dp0..\..\play-service-account.json"
if not defined CREDS if defined PLAY_SERVICE_ACCOUNT_JSON if exist "%PLAY_SERVICE_ACCOUNT_JSON%" set "CREDS=%PLAY_SERVICE_ACCOUNT_JSON%"
if not defined CREDS (
    echo ERROR: Missing play-service-account.json!
    echo Place it at "%~dp0play-service-account.json" or shared at "%~dp0..\..\play-service-account.json"
    exit /b 1
)

set "TARGET=publishMobileReleaseBundle"
if /I "%~1"=="automotive" set "TARGET=publishAutomotiveReleaseBundle"

pushd "%~dp0"
echo Building and publishing Rev Lab AAB via %TARGET%...
call gradlew.bat %TARGET%
set "ERR=!ERRORLEVEL!"
popd
exit /b !ERR!
