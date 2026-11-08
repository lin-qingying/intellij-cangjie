@echo off
REM ======================================================================
REM  intellij-ide/gradlew-queue.bat -- global serialized wrapper for the
REM  intellij-ide composite build (Windows).
REM
REM  Shares the SAME cross-process lock and journal as the main repo's
REM  gradlew-queue.bat (.gradle/queue at the main repo root), so main-repo
REM  and composite-build gradle invocations never run concurrently on the
REM  shared source tree (see main repo AGENTS.md section 4.1).
REM
REM  Exit code: 100 percent aligned with the real gradlew.bat, CI safe.
REM  Keep this file ASCII-only: cmd.exe parses labels under the active
REM  codepage and multibyte comments have been observed to break goto.
REM ======================================================================
setlocal EnableExtensions DisableDelayedExpansion

set "SCRIPT_DIR=%~dp0"
if "%SCRIPT_DIR:~-1%"=="\" set "SCRIPT_DIR=%SCRIPT_DIR:~0,-1%"

set "MAIN_ROOT=%SCRIPT_DIR%\.."

set "JAR=%MAIN_ROOT%\gradle-queue-cli\build\libs\gradle-queue-cli-2.jar"

if exist "%JAR%" goto runJar

echo [GradleQueue] Jar missing. Bootstrapping via main repo queue wrapper...
call "%MAIN_ROOT%\gradlew-queue.bat" :gradle-queue-cli:shadowJar
if errorlevel 1 (
    echo [GradleQueue] ERROR: bootstrap failed 1>&2
    exit /b %errorlevel%
)
if not exist "%JAR%" (
    echo [GradleQueue] ERROR: jar missing after bootstrap: %JAR% 1>&2
    exit /b 7
)

:runJar
set "PSRUN=%TEMP%\gq-ii-run-%RANDOM%-%RANDOM%.ps1"
>"%PSRUN%" (
echo $ErrorActionPreference = 'Continue'
echo $jar='%JAR:'=''%'
echo $prj='%MAIN_ROOT:'=''%'
echo $gradlew='%SCRIPT_DIR:'=''%\gradlew.bat'
echo $exec='%SCRIPT_DIR:'=''%'
echo $cmdArgs=@^('-jar', $jar, '--project-dir', $prj, '--gradlew', $gradlew, '--exec-dir', $exec^) + $args
echo ^& java @cmdArgs
echo exit $LASTEXITCODE
)
powershell -NoProfile -NonInteractive -ExecutionPolicy Bypass -File "%PSRUN%" %*
set "RUN_RC=%ERRORLEVEL%"
del "%PSRUN%" 2>nul
endlocal & exit /b %RUN_RC%
