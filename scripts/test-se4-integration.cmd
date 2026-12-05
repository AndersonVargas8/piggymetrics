@echo off
setlocal
REM Ejecuta con un solo comando la suite de integracion de Subestructura 4 (SE-4: API Gateway <-> Account Service)
REM Crea el entorno efimero con Testcontainers, ejecuta TC-02, TC-04, TC-06, TC-07, TC-08 y TC-09, y reporta el veredicto por prueba.

if exist "%USERPROFILE%\.jdks\corretto-1.8.0_412\bin\java.exe" (
    set "JAVA_HOME=%USERPROFILE%\.jdks\corretto-1.8.0_412"
    set "PATH=%JAVA_HOME%\bin;%PATH%"
)

mvn test -pl gateway -Pse4-integration
set EXIT_CODE=%ERRORLEVEL%

if exist "gateway\target\se4-integration-verdicts.txt" (
    echo.
    echo ===== VEREDICTOS SE-4 (gateway\target\se4-integration-verdicts.txt) =====
    type "gateway\target\se4-integration-verdicts.txt"
)

exit /b %EXIT_CODE%
