@echo off
rem Starts our central and our elevators, each as its own program in its own window (the course's minimum
rem requirements), for a one-sector building. Usage:
rem   start-system.bat                  10 floors, 3 elevators
rem   start-system.bat 20 4             20 floors, 4 elevators
rem   start-system.bat 20 4 keypad      ... and a keypad on the ground floor
rem Build first with: mvn package
rem Each program prints its options when given a wrong one, e.g.: java -cp <jar> dispatcher.app.CentralMain --help

setlocal enabledelayedexpansion
set FLOORS=%1
set ELEVATORS=%2
if "%FLOORS%"=="" set FLOORS=10
if "%ELEVATORS%"=="" set ELEVATORS=3
set JAR=target\alpha-destination-dispatcher-1.0-SNAPSHOT.jar
set CENTRAL=http://localhost:8080

if not exist "%JAR%" (
  echo %JAR% not found: build it first with "mvn package"
  exit /b 2
)

start "Central" java -cp %JAR% dispatcher.app.CentralMain --floors %FLOORS% --elevators %ELEVATORS%

rem give the central a moment; the elevators retry anyway if it isn't up yet
timeout /t 2 /nobreak > nul

set LETTERS=ABCDEFGHIJKLMNOPQRST
set /a LAST=%ELEVATORS%-1
for /l %%i in (0,1,%LAST%) do (
  set L=!LETTERS:~%%i,1!
  start "Elevator !L!" java -cp %JAR% dispatcher.app.ElevatorMain --elevator !L! --floors %FLOORS% --central %CENTRAL%
)

if /i "%3"=="keypad" (
  start "Keypad floor 0" java -cp %JAR% dispatcher.app.KeypadMain --floor 0 --floors %FLOORS%
)
echo Started: central on 8080, %ELEVATORS% elevators. Close their windows to stop them.
