param(
    [ValidateSet("baseline", "hardened")]
    [string]$Mode = "hardened"
)

$ErrorActionPreference = "Stop"

Write-Host "============================================================"
Write-Host " ENTREGABLE 4 - DESPLIEGUE Y VERIFICACION DE SEGURIDAD ($($Mode.ToUpper()))"
Write-Host "============================================================"

if ($Mode -eq "hardened") {
    $corretto8 = Join-Path $env:USERPROFILE ".jdks\corretto-1.8.0_412"
    if (Test-Path (Join-Path $corretto8 "bin\java.exe")) {
        $env:JAVA_HOME = $corretto8
        $env:Path = "$corretto8\bin;$env:Path"
    }
    Write-Host "[1/3] Compilando Gateway con tacticas arquitectonicas SEC-01 y SEC-02..."
    mvn package -pl gateway "-Dtest=OAuthRateLimitingPreFilterTest,SecurityHeadersFilterTest" "-DforkCount=0"
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }

    Write-Host "[2/3] Desplegando sistema completo endurecido (docker-compose.hardened.yml)..."
    docker compose down
    docker compose -f docker-compose.hardened.yml up -d --build
} else {
    Write-Host "[1/2] Desplegando sistema completo en linea base (docker-compose.yml)..."
    docker compose -f docker-compose.hardened.yml down 2>$null
    docker compose up -d
}

Write-Host "[ESPERA] Esperando disponibilidad del borde publico en http://127.0.0.1/accounts/demo ..."
$deadline = (Get-Date).AddSeconds(120)
$ready = $false
while ((Get-Date) -lt $deadline) {
    try {
        $r = Invoke-WebRequest -Uri "http://127.0.0.1/accounts/demo" -UseBasicParsing -TimeoutSec 5
        if ($r.StatusCode -eq 200) {
            $ready = $true
            break
        }
    } catch {}
    Start-Sleep -Seconds 3
}

if (-not $ready) {
    Write-Error "El sistema no estuvo disponible dentro de los 120 segundos."
    exit 1
}

$label = if ($Mode -eq "hardened") { "post-tactic" } else { "baseline" }
Write-Host "[3/3] Ejecutando verificadores QA no funcionales (3 repeticiones cada uno)..."
python scripts\security\verify_sec01_ratelimit.py $label
python scripts\security\verify_sec02_perimeter.py $label
