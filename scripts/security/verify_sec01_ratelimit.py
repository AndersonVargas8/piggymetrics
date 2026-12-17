#!/usr/bin/env python3
"""
Verificador QA No Funcional (Entregable 4) — Escenario SEC-01:
Proteccion anti-automatizacion (Rate Limiting / Throttling) en el borde OAuth2
(POST /uaa/oauth/token via API Gateway en localhost).

Nota de alcance QA defensivo:
- Ejecuta exclusivamente contra el entorno local desplegado (http://127.0.0.1).
- Utiliza un identificador sintetico unico por corrida (cuenta inexistente) y una cadena
  fija de prueba para verificar unicamente la politica HTTP 429 Too Many Requests y
  la cabecera Retry-After, sin adivinacion de credenciales ni acceso a cuentas.
- Incluye warm-up, reseteo de identificador por corrida, 3 repeticiones independientes
  y benchmark de latencia en GET /accounts/demo para cuantificar el trade-off de la tactica.
"""

import json
import os
import statistics
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from datetime import datetime, timezone

BASE_URL = "http://127.0.0.1"
TOTAL_ATTEMPTS_PER_RUN = 20
MAX_ALLOWED_PROCESSED_THRESHOLD = 5
MIN_REQUIRED_429_THRESHOLD = TOTAL_ATTEMPTS_PER_RUN - MAX_ALLOWED_PROCESSED_THRESHOLD  # >= 15
REPETITIONS = 3
LATENCY_SAMPLES = 30


def http_request(method: str, path: str, data_dict=None, headers=None, timeout=10.0):
    url = BASE_URL + path
    req_headers = dict(headers or {})
    body_bytes = None
    if data_dict is not None:
        body_bytes = urllib.parse.urlencode(data_dict).encode("utf-8")
        req_headers.setdefault("Content-Type", "application/x-www-form-urlencoded")

    req = urllib.request.Request(url, data=body_bytes, headers=req_headers, method=method)
    start = time.perf_counter()
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            raw = resp.read().decode("utf-8", errors="replace")
            elapsed_ms = (time.perf_counter() - start) * 1000.0
            hdrs = {k.lower(): v for k, v in resp.headers.items()}
            return resp.status, hdrs, raw, elapsed_ms
    except urllib.error.HTTPError as err:
        raw = err.read().decode("utf-8", errors="replace") if err.fp else ""
        elapsed_ms = (time.perf_counter() - start) * 1000.0
        hdrs = {k.lower(): v for k, v in err.headers.items()} if err.headers else {}
        return err.code, hdrs, raw, elapsed_ms


def run_warmup():
    print("[WARM-UP] Ejecutando 5 peticiones de calentamiento a GET /accounts/demo ...")
    for _ in range(5):
        status, _, _, _ = http_request("GET", "/accounts/demo")
        if status != 200:
            raise RuntimeError(f"El sistema desplegado no respondio 200 en /accounts/demo (status={status})")


def measure_gateway_latency():
    latencies = []
    for _ in range(LATENCY_SAMPLES):
        status, _, _, elapsed_ms = http_request("GET", "/accounts/demo")
        if status != 200:
            raise RuntimeError(f"Error en benchmark de latencia GET /accounts/demo (status={status})")
        latencies.append(elapsed_ms)
    latencies_sorted = sorted(latencies)
    p50 = statistics.median(latencies_sorted)
    p95_idx = min(len(latencies_sorted) - 1, int(round(0.95 * len(latencies_sorted))) - 1)
    p95 = latencies_sorted[p95_idx]
    mean = statistics.mean(latencies_sorted)
    return {
        "samples": LATENCY_SAMPLES,
        "mean_ms": round(mean, 2),
        "p50_ms": round(p50, 2),
        "p95_ms": round(p95, 2),
        "min_ms": round(latencies_sorted[0], 2),
        "max_ms": round(latencies_sorted[-1], 2),
    }


def passive_header_audit():
    status, hdrs, _, _ = http_request("GET", "/")
    checks = {
        "x-content-type-options": hdrs.get("x-content-type-options"),
        "x-frame-options": hdrs.get("x-frame-options"),
        "content-security-policy": hdrs.get("content-security-policy"),
        "strict-transport-security": hdrs.get("strict-transport-security"),
    }
    return {"root_status": status, "headers": checks}


def functional_regression_check():
    """Chequeo de regresion funcional: registro legitimo + login OAuth2 + lectura autenticada."""
    reg_user = f"reg_qa_{int(time.time() * 1000) % 1000000000}"
    reg_pwd = "ValidPass123!"
    reg_payload = json.dumps({"username": reg_user, "password": reg_pwd}).encode("utf-8")
    req1 = urllib.request.Request(
        BASE_URL + "/accounts/",
        data=reg_payload,
        headers={"Content-Type": "application/json"},
        method="POST",
    )
    with urllib.request.urlopen(req1, timeout=10.0) as r1:
        reg_status = r1.status

    login_status, login_hdrs, login_body, _ = http_request(
        "POST",
        "/uaa/oauth/token",
        {"scope": "ui", "username": reg_user, "password": reg_pwd, "grant_type": "password"},
        {"Authorization": "Basic YnJvd3Nlcjo="},
    )
    token = json.loads(login_body).get("access_token", "") if login_status == 200 else ""
    acc_status, _, acc_body, _ = http_request(
        "GET", "/accounts/current", headers={"Authorization": f"Bearer {token}"}
    )
    acc_name = json.loads(acc_body).get("name") if acc_status == 200 else None
    ok = reg_status == 200 and login_status == 200 and bool(token) and acc_status == 200 and acc_name == reg_user
    return {
        "register_status": reg_status,
        "login_status": login_status,
        "rate_limit_remaining_header": login_hdrs.get("x-ratelimit-remaining"),
        "current_account_status": acc_status,
        "account_matches": acc_name == reg_user,
        "functional_regression_verdict": "PASS" if ok else "FAIL",
    }


def run_single_repetition(run_index: int):
    # Aislamiento entre corridas: identificador sintetico nuevo para no compartir ventana previa
    synthetic_user = f"qa_sec01_r{run_index}_{int(time.time() * 1000)}"
    headers = {"Authorization": "Basic YnJvd3Nlcjo="}
    form_data = {
        "scope": "ui",
        "username": synthetic_user,
        "password": "invalid_qa_probe_00",
        "grant_type": "password",
    }

    status_counts = {}
    throttled_429 = 0
    processed_non_429 = 0
    retry_after_seen = False
    attempt_latencies = []

    t0 = time.perf_counter()
    for _ in range(TOTAL_ATTEMPTS_PER_RUN):
        code, resp_hdrs, _, elapsed_ms = http_request("POST", "/uaa/oauth/token", form_data, headers)
        attempt_latencies.append(elapsed_ms)
        status_counts[str(code)] = status_counts.get(str(code), 0) + 1
        if code == 429:
            throttled_429 += 1
            if "retry-after" in resp_hdrs:
                retry_after_seen = True
        else:
            processed_non_429 += 1
    total_duration_s = time.perf_counter() - t0

    passed = (
        processed_non_429 <= MAX_ALLOWED_PROCESSED_THRESHOLD
        and throttled_429 >= MIN_REQUIRED_429_THRESHOLD
        and retry_after_seen
    )
    verdict = "PASS" if passed else "FAIL"

    return {
        "repetition": run_index,
        "synthetic_subject": synthetic_user,
        "total_requests": TOTAL_ATTEMPTS_PER_RUN,
        "duration_s": round(total_duration_s, 3),
        "processed_attempts": processed_non_429,
        "throttled_429": throttled_429,
        "retry_after_header": retry_after_seen,
        "status_distribution": status_counts,
        "mean_attempt_ms": round(statistics.mean(attempt_latencies), 2),
        "verdict": verdict,
    }


def main():
    label = sys.argv[1] if len(sys.argv) > 1 else "baseline"
    print(f"============================================================")
    print(f" VERIFICACION QA SEC-01 ({label.upper()}) — {datetime.now(timezone.utc).isoformat()}")
    print(f" Umbral previo: <= {MAX_ALLOWED_PROCESSED_THRESHOLD} intentos procesados/min, "
          f">= {MIN_REQUIRED_429_THRESHOLD}/{TOTAL_ATTEMPTS_PER_RUN} bloqueados con HTTP 429 + Retry-After")
    print(f"============================================================")

    run_warmup()
    header_audit = passive_header_audit()
    latency_bench = measure_gateway_latency()
    print(f"[BENCHMARK GET /accounts/demo] {json.dumps(latency_bench)}")
    regression = functional_regression_check()
    print(f"[REGRESION FUNCIONAL LOGIN OAUTH2] {json.dumps(regression)}")

    runs = []
    for i in range(1, REPETITIONS + 1):
        res = run_single_repetition(i)
        runs.append(res)
        print(
            f"[CORRIDA {i}/{REPETITIONS}] veredicto={res['verdict']} | "
            f"procesados={res['processed_attempts']}/{TOTAL_ATTEMPTS_PER_RUN} | "
            f"bloqueados_429={res['throttled_429']}/{TOTAL_ATTEMPTS_PER_RUN} | "
            f"retry_after={res['retry_after_header']} | "
            f"codigos={res['status_distribution']} | duracion={res['duration_s']}s"
        )

    overall_verdict = "PASS" if all(r["verdict"] == "PASS" for r in runs) else "FAIL"
    print(f"------------------------------------------------------------")
    print(f"[VEREDICTO GLOBAL SEC-01 ({label.upper()})]: {overall_verdict}")
    print(f"============================================================")

    out_dir = os.path.join("target", "security-evidence")
    os.makedirs(out_dir, exist_ok=True)
    out_path = os.path.join(out_dir, f"sec01-{label}.json")
    report = {
        "scenario": "SEC-01",
        "phase": label,
        "timestamp_utc": datetime.now(timezone.utc).isoformat(),
        "thresholds": {
            "max_processed_attempts_per_min": MAX_ALLOWED_PROCESSED_THRESHOLD,
            "min_throttled_429_out_of_20": MIN_REQUIRED_429_THRESHOLD,
            "require_retry_after_header": True,
            "source": "OWASP ASVS v4.0.3 Control 2.2.1 / NIST SP 800-63B (threshold value 5 req/min marked as team assumption)",
        },
        "passive_header_audit": header_audit,
        "gateway_demo_latency_ms": latency_bench,
        "functional_regression": regression,
        "repetitions": runs,
        "overall_verdict": overall_verdict,
    }
    with open(out_path, "w", encoding="utf-8") as f:
        json.dump(report, f, indent=2)
    print(f"[EVIDENCIA] Guardada en {out_path}")


if __name__ == "__main__":
    main()
