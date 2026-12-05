# Ejecuta con un solo comando la suite de integracion de Subestructura 4 (SE-4: API Gateway <-> Account Service)
# Crea el entorno efimero con Testcontainers, ejecuta TC-02, TC-04, TC-06, TC-07, TC-08 y TC-09, y reporta el veredicto por prueba.

$corretto8 = Join-Path $env:USERPROFILE ".jdks\corretto-1.8.0_412"
if (Test-Path (Join-Path $corretto8 "bin\java.exe")) {
    $env:JAVA_HOME = $corretto8
    $env:Path = "$corretto8\bin;$env:Path"
}

mvn test -pl gateway -Pse4-integration
$exitCode = $LASTEXITCODE

$verdictFile = "gateway\target\se4-integration-verdicts.txt"
if (Test-Path $verdictFile) {
    Write-Host ""
    Write-Host "===== VEREDICTOS SE-4 ($verdictFile) ====="
    Get-Content $verdictFile
}

exit $exitCode
