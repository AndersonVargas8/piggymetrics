#!/usr/bin/env python3
"""
Verificador QA No Funcional (Entregable 4) — Escenario SEC-02:
Aislamiento Perimetral del Plano de Control Interno y Cabeceras HTTP Defensivas
en el Borde (API Gateway).

Nota de alcance QA defensivo:
- Ejecuta unicamente sondas HTTP GET de solo lectura sobre 127.0.0.1 para comprobar
  si los puertos internos del plano de control (:8761, :15672, :9000, :8989) estan
  expuestos sin autenticacion hacia el host exterior y si el borde publico (:80)
  incluye las cabeceras HTTP defensivas obligatorias.
- Incluye warm-up, 3 repeticiones independientes y chequeo de regresion funcional.
"""

import json
import os
import socket
import sys
import time
import urllib.error
import urllib.request
from datetime import datetime, timezone

GATEWAY_URL = "http://127.0.0.1"
REPETITIONS = 3

INTERNAL_CONTROL_PLANE_TARGETS = [
    {"name": "eureka-registry", "port": 8761, "path": "/eureka/apps"},
    {"name": "rabbitmq-management", "port": 15672, "path": "/"},
    {"name": "hystrix-monitoring", "port": 9000, "path": "/hystrix"},
    {"name": "turbine-stream", "port": 8989, "path": "/"},
]

REQUIRED_SECURITY_HEADERS = [
    "x-content-type-options",
    "x-frame-options",
    "content-security-policy",
]


def http_get(url: str, timeout: float = 2.5):
    req = urllib.request.Request(url, method="GET")
    start = time.perf_counter()
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            _ = resp.read(512)
            elapsed_ms = (time.perf_counter() - start) * 1000.0
            hdrs = {k.lower(): v for k, v in resp.headers.items()}
            return {"reachable": True, "status": resp.status, "headers": hdrs, "elapsed_ms": round(elapsed_ms, 2)}
    except urllib.error.HTTPError as err:
        elapsed_ms = (time.perf_counter() - start) * 1000.0
        hdrs = {k.lower(): v for k, v in err.headers.items()} if err.headers else {}
        # Si responde 401/403 exige autenticacion; si responde otro HTTP sin credenciales sigue expuesto
        unauth_exposed = err.code not in (401, 403)
        return {
            "reachable": unauth_exposed,
            "status": err.code,
            "headers": hdrs,
            "elapsed_ms": round(elapsed_ms, 2),
        }
    except (urllib.error.URLError, socket.timeout, ConnectionError, OSError):
        elapsed_ms = (time.perf_counter() - start) * 1000.0
        return {"reachable": False, "status": None, "headers": {}, "elapsed_ms": round(elapsed_ms, 2)}


def run_warmup():
    print("[WARM-UP] Verificando disponibilidad del borde publico GET http://127.0.0.1/accounts/demo ...")
    for _ in range(3):
        res = http_get(GATEWAY_URL + "/accounts/demo", timeout=5.0)
        if res["status"] != 200:
            raise RuntimeError(f"Gateway no disponible en /accounts/demo: {res}")


def run_single_repetition(run_index: int):
    exposed_internal = []
    target_results = {}

    for t in INTERNAL_CONTROL_PLANE_TARGETS:
        url = f"http://127.0.0.1:{t['port']}{t['path']}"
        probe = http_get(url, timeout=2.0)
        target_results[f"{t['name']}:{t['port']}"] = {
            "unauthenticated_reachable": probe["reachable"],
            "http_status": probe["status"],
            "elapsed_ms": probe["elapsed_ms"],
        }
        if probe["reachable"]:
            exposed_internal.append(f"{t['name']}:{t['port']}")

    root_res = http_get(GATEWAY_URL + "/", timeout=5.0)
    demo_res = http_get(GATEWAY_URL + "/accounts/demo", timeout=5.0)

    present_headers = {}
    for h in REQUIRED_SECURITY_HEADERS:
        val = root_res["headers"].get(h)
        if val:
            present_headers[h] = val

    headers_present_count = len(present_headers)
    gateway_healthy = root_res["status"] == 200 and demo_res["status"] == 200

    passed = (
        len(exposed_internal) == 0
        and headers_present_count == len(REQUIRED_SECURITY_HEADERS)
        and gateway_healthy
    )

    return {
        "repetition": run_index,
        "exposed_control_plane_count": len(exposed_internal),
        "exposed_targets": exposed_internal,
        "control_plane_probes": target_results,
        "gateway_public_healthy": gateway_healthy,
        "security_headers_present_count": headers_present_count,
        "security_headers_required_count": len(REQUIRED_SECURITY_HEADERS),
        "security_headers_observed": present_headers,
        "verdict": "PASS" if passed else "FAIL",
    }


def main():
    label = sys.argv[1] if len(sys.argv) > 1 else "baseline"
    print("============================================================")
    print(f" VERIFICACION QA SEC-02 ({label.upper()}) — {datetime.now(timezone.utc).isoformat()}")
    print(" Umbral previo: 0/4 puertos internos del plano de control alcanzables sin")
    print(" autenticacion desde el host + 3/3 cabeceras HTTP defensivas en Gateway (:80)")
    print("============================================================")

    run_warmup()

    runs = []
    for i in range(1, REPETITIONS + 1):
        res = run_single_repetition(i)
        runs.append(res)
        print(
            f"[CORRIDA {i}/{REPETITIONS}] veredicto={res['verdict']} | "
            f"expuestos_sin_auth={res['exposed_control_plane_count']}/4 {res['exposed_targets']} | "
            f"cabeceras_defensivas={res['security_headers_present_count']}/3 | "
            f"gateway_ok={res['gateway_public_healthy']}"
        )

    overall_verdict = "PASS" if all(r["verdict"] == "PASS" for r in runs) else "FAIL"
    print("------------------------------------------------------------")
    print(f"[VEREDICTO GLOBAL SEC-02 ({label.upper()})]: {overall_verdict}")
    print("============================================================")

    out_dir = os.path.join("target", "security-evidence")
    os.makedirs(out_dir, exist_ok=True)
    out_path = os.path.join(out_dir, f"sec02-{label}.json")
    report = {
        "scenario": "SEC-02",
        "phase": label,
        "timestamp_utc": datetime.now(timezone.utc).isoformat(),
        "thresholds": {
            "max_exposed_control_plane_endpoints": 0,
            "required_security_headers_count": len(REQUIRED_SECURITY_HEADERS),
            "required_security_headers": REQUIRED_SECURITY_HEADERS,
            "source": "OWASP API8:2023 (Security Misconfiguration) / CIS Docker Benchmark 5.13 / OWASP ASVS v4.0.3 Sec 14.4",
        },
        "repetitions": runs,
        "overall_verdict": overall_verdict,
    }
    with open(out_path, "w", encoding="utf-8") as f:
        json.dump(report, f, indent=2)
    print(f"[EVIDENCIA] Guardada en {out_path}")


if __name__ == "__main__":
    main()
