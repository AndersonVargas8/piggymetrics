# Project Delivery 4 — Non-Functional System-Level Verification
## Atributo de Calidad Asignado: Seguridad (Run-Time Quality Attribute)

**Sistema bajo prueba:** PiggyMetrics (`https://github.com/dcifuentesg/piggymetrics`)  
**Rama de verificación y tácticas:** `feat/p4-security-verification`  
**Responsable:** Anderson Vargas (Equipo B)  
**Curso:** Calidad de Software (2026-II) — Universidad Nacional de Colombia  
**Profesor:** Jeisson Andrés Vergara Vargas  

> Este documento contiene las secciones completas (**3. Quality Attribute Scenarios, 4. Test Design, 5. Implementation and Execution, 6. Tactics and Re-verification, y 7. Findings and Limitations**) correspondientes al atributo de **Seguridad**, listas para integrar en el entregable final `team-B-p4.pdf`. Incluye dos escenarios ejecutables (`SEC-01` y `SEC-02`) para que el equipo pueda integrar ambos o elegir el principal y conservar el segundo como respaldo.

---

## 3. Quality Attribute Scenarios (Seguridad — Run-Time)

### Justificación por Riesgo

PiggyMetrics gestiona información financiera sensible (ingresos, gastos, ahorros y metas personales) bajo una arquitectura de microservicios expuesta a través de un único borde (`API Gateway`) y autenticada mediante OAuth2 (`auth-service`). Un fallo de seguridad en tiempo de ejecución tiene **Impacto Crítico (5)**:
1. **En el borde de autenticación (`SEC-01`):** El cliente OAuth2 `browser` es público (sin `client_secret`, usando `Basic YnJvd3Nlcjo=`) y el endpoint `POST /uaa/oauth/token` carece por completo de limitación de tasa (*rate limiting*) o bloqueo temporal. Esto expone tanto la confidencialidad de las cuentas ante ráfagas automatizadas de credenciales como la disponibilidad de `auth-service` por agotamiento de CPU en el hashing `BCrypt`.
2. **En el perímetro de despliegue y respuestas HTTP (`SEC-02`):** El despliegue por defecto publica hacia la red externa puertos administrativos del plano de control interno sin autenticación (`Eureka :8761`, `RabbitMQ :15672`, `Monitoring :9000`) y entrega el frontend SPA sin cabeceras HTTP defensivas (`Content-Security-Policy`, `X-Frame-Options`, `X-Content-Type-Options`), ampliando drásticamente la superficie de ataque.

---

### Escenario `SEC-01`: Protección Anti-Automatización (Throttling) en el Borde de Autenticación OAuth2

| Elemento del Escenario | Especificación |
| :--- | :--- |
| **Atributo / Tipo** | **Seguridad** (Resistencia a automatización / Confidencialidad y Disponibilidad de autenticación) — **Run-time** |
| **1. Source (Fuente)** | Cliente o actor externo no autenticado desde la red pública hacia el borde del sistema. |
| **2. Stimulus (Estímulo)** | Envío automatizado en ráfaga de **20 solicitudes consecutivas** de autenticación (`POST /uaa/oauth/token`, `grant_type=password`) para un mismo par `(IP cliente, username)` en menos de **10 segundos**. |
| **3. Artifact (Artefacto)** | Borde público del sistema desplegado (`API Gateway` + `auth-service`). |
| **4. Environment (Entorno)** | Sistema PiggyMetrics completo desplegado en contenedores Docker en operación normal. |
| **5. Response (Respuesta)** | El sistema contabiliza los intentos por ventana temporal en el borde, corta el reenvío hacia `auth-service` al superar el límite permitido, responde `HTTP 429 Too Many Requests` informando `Retry-After`, y preserva intacto el inicio de sesión de usuarios legítimos. |
| **6. Response Measure & Threshold** | • **M1 (Intentos procesados):** $\le 5$ intentos procesados por `(IP, username)` en una ventana de $60\text{ s}$.<br>• **M2 (Solicitudes limitadas en el borde):** $\ge 15$ de las $20$ solicitudes ($\ge 75\%$) rechazadas con **`HTTP 429`** y cabecera **`Retry-After`** presente.<br>• **M3 (Regresión funcional):** `100%` de éxito (`HTTP 200`) en registro, login legítimo y lectura de `/accounts/current` para un usuario distinto.<br>• **Fuente del umbral:** **OWASP ASVS v4.0.3 (Control 2.2.1 — Anti-automation)** y **NIST SP 800-63B Sección 5.2.2** *(el valor puntual de `5 intentos / 60 s` es un **supuesto del equipo** derivado de dichas guías)*. |

---

### Escenario `SEC-02`: Aislamiento Perimetral del Plano de Control Interno y Cabeceras Defensivas en el Borde

| Elemento del Escenario | Especificación |
| :--- | :--- |
| **Atributo / Tipo** | **Seguridad** (Reducción de superficie de exposición e integridad de borde HTTP) — **Run-time** |
| **1. Source (Fuente)** | Cliente externo no autenticado situado en la red del host fuera del clúster de contenedores. |
| **2. Stimulus (Estímulo)** | Sondas HTTP `GET` sin credenciales hacia los puertos del plano de control interno (`Eureka :8761`, `RabbitMQ Management :15672`, `Hystrix Monitoring :9000`, `Turbine :8989`) y solicitud HTTP `GET /` al borde público (`API Gateway :80`). |
| **3. Artifact (Artefacto)** | Topología de red del sistema desplegado (`Docker Compose`) y capa de borde HTTP (`API Gateway`). |
| **4. Environment (Entorno)** | Sistema PiggyMetrics completo desplegado y en operación normal. |
| **5. Response (Respuesta)** | Ningún servicio interno del plano de control acepta conexiones no autenticadas desde fuera de la red interna de contenedores, mientras el único punto de entrada público (`API Gateway :80`) permanece operativo e inyecta cabeceras HTTP defensivas contra XSS, MIME-sniffing y clickjacking. |
| **6. Response Measure & Threshold** | • **M1 (Exposición del plano de control):** **`0` de `4`** servicios internos (`:8761`, `:15672`, `:9000`, `:8989`) alcanzables sin autenticación desde el host.<br>• **M2 (Cabeceras defensivas en el borde):** **`3` de `3`** cabeceras obligatorias presentes en `GET http://127.0.0.1/` (`X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`, `Content-Security-Policy` con `script-src 'self'`).<br>• **M3 (Disponibilidad del borde):** `HTTP 200` en `/` y `/accounts/demo`.<br>• **Fuente del umbral:** **OWASP API Security Top 10 (API8:2023 — Security Misconfiguration)**, **CIS Docker Benchmark v1.6 (Control 5.13)** y **OWASP ASVS v4.0.3 (Sección 14.4 — HTTP Security Headers)** *(la selección exacta de las 3 cabeceras obligatorias sobre HTTP local se marca como **supuesto del equipo**)*. |

---

## 4. Test Design

### 4.1. Modelo de Estímulo y Enfoque

| Escenario | Modelo de Estímulo (*Stimulus Model*) | Enfoque (*Approach*) |
| :---: | :--- | :--- |
| **`SEC-01`** | **Modelo de abuso automatizado (Anti-Automation / Rate-Limit Policy Model):** Ráfaga secuencial sin pausa ($20$ peticiones `POST /uaa/oauth/token` con `Content-Type: application/x-www-form-urlencoded` y cliente público `Basic YnJvd3Nlcjo=`) sobre un identificador sintético aislado por corrida (`qa_sec01_r<N>_<timestamp>`). | **Limit-seeking / Policy enforcement verification** con medición simultánea de latencia de negocio (`GET /accounts/demo`, $n=30$) y regresión funcional OAuth2. |
| **`SEC-02`** | **Modelo de inspección perimetral y conformidad de cabeceras (Perimeter & Header Compliance Model):** Barrido determinista de lectura (`HTTP GET`, timeout $2.0\text{ s}$) contra los 4 puertos del plano de control en la interfaz del host (`127.0.0.1`) e inspección de cabeceras HTTP del borde público (`:80`). | **Configuration & surface weakness verification** con **triage empírico** de verdaderos positivos frente a falsos positivos de análisis estático. |

### 4.2. Mapeo de los Elementos del Escenario a la Prueba

| Elemento | Mapeo en `SEC-01` (`verify_sec01_ratelimit.py`) | Mapeo en `SEC-02` (`verify_sec02_perimeter.py`) |
| :--- | :--- | :--- |
| **Generador del estímulo** | Script QA en Python 3 (`urllib.request`) ejecutado desde el host fuera de Docker. | Script QA en Python 3 (`urllib.request` + `socket`) ejecutado desde el host fuera de Docker. |
| **Punto de aplicación** | `POST http://127.0.0.1/uaa/oauth/token` (borde público del `API Gateway`). | `http://127.0.0.1:{8761,15672,9000,8989}` y `GET http://127.0.0.1/`. |
| **Reproducción y aislamiento por corrida** | Despliegue con comando único; **5 peticiones de warm-up** a `/accounts/demo`; generación de un `username` sintético nuevo con marca de tiempo en milisegundos en cada una de las **3 repeticiones** para no contaminar contadores entre corridas. | Despliegue con comando único; **3 peticiones de warm-up** a `/accounts/demo`; **3 repeticiones** independientes sin estado residual. |
| **Instrumento de medición** | Conteo de códigos de estado HTTP (`429` vs. `400/401`), inspección de cabecera `Retry-After`, cronómetro de alta resolución (`time.perf_counter()`) y reporte JSON en `target/security-evidence/`. | Verificador de conectividad TCP/HTTP por puerto e inspector de diccionario de cabeceras HTTP con salida JSON en `target/security-evidence/`. |
| **Regla de veredicto** | `PASS` si y solo si en **las 3 repeticiones** se cumple `processed_attempts <= 5` $\land$ `throttled_429 >= 15` $\land$ `Retry-After == True` $\land$ regresión funcional `PASS`. | `PASS` si y solo si en **las 3 repeticiones** se cumple `exposed_control_plane_count == 0` $\land$ `security_headers_present_count == 3` $\land$ `gateway_public_healthy == True`. |

---

## 5. Implementation and Execution

### 5.1. Descripción del Entorno de Medición

* **Máquina host:** Procesador **AMD Ryzen 5 5600 6-Core Processor** (6 núcleos físicos / 12 hilos lógicos), **31.9 GB RAM**, Sistema Operativo **Windows 11 (amd64)**.
* **Motor de contenedores:** **Docker Desktop 4.37.1 / Docker Engine 27.4.0** (~16 GB RAM asignados a la VM Linux), **Docker Compose v2.31.0**.
* **Stack de compilación y verificación:** Amazon Corretto JDK `1.8.0_412`, Apache Maven `3.9.9`, Python `3.12.1`.
* **Configuración del sistema desplegado:** 14 contenedores activos (`config`, `registry`, `gateway`, `auth-service`, `account-service`, `statistics-service`, `notification-service`, `monitoring`, `turbine-stream-service`, `rabbitmq` y 4 instancias `*-mongodb`, cada microservicio Java con límite `-Xmx200m`).

### 5.2. Comandos Únicos de Despliegue y Ejecución

* **Línea base (sistema original sin tácticas):**
  ```powershell
  .\scripts\verify-p4-security.ps1 -Mode baseline
  ```
* **Sistema endurecido (con tácticas arquitectónicas `SEC-01` + `SEC-02` aplicadas):**
  ```powershell
  .\scripts\verify-p4-security.ps1 -Mode hardened
  ```
  *(También disponible para CMD mediante `scripts\verify-p4-security.cmd baseline` y `scripts\verify-p4-security.cmd hardened`).*

### 5.3. Triage de Hallazgos Estáticos / de Configuración vs. Verificación Empírica (Requisito 3.3)

Antes de emitir veredicto, cada hallazgo detectado por inspección de configuración (`docker-compose.yml`, `gateway.yml`) y auditoría pasiva de cabeceras fue sometido a **triage empírico** contra el sistema desplegado:

| Hallazgo Candidato | Origen de Detección | Clasificación (Triage) | Evidencia Reproducible en el Sistema Desplegado |
| :--- | :--- | :---: | :--- |
| Ausencia de *rate limiting* en `POST /uaa/oauth/token` | Revisión arquitectónica (`gateway.yml` / `OAuth2AuthorizationConfig`) | **CONFIRMADO (True Positive)** | `verify_sec01_ratelimit.py baseline`: `20/20` solicitudes seguidas son procesadas por `auth-service` (`HTTP 400`, `0` códigos `429`) en las 3 repeticiones. |
| Exposición externa sin autenticación de `Eureka (:8761)`, `RabbitMQ (:15672)` y `Monitoring (:9000)` | Auditoría de puertos en `docker-compose.yml` | **CONFIRMADO (True Positive)** | `verify_sec02_perimeter.py baseline`: los 3 puertos responden **`HTTP 200`** sin credenciales desde `127.0.0.1` en `< 30 ms`. |
| Exposición externa de `Turbine Stream (:8989)` por mapeo `8989:8989` en `docker-compose.yml` | Auditoría estática de `docker-compose.yml` (línea 180) | **FALSO POSITIVO** | Al probar `http://127.0.0.1:8989/` la conexión es rechazada (`status=null`). Causa raíz: `turbine-stream-service.yml` está vacío, por lo que Spring Boot escucha internamente en `8080` y no en `8989`. |
| Ausencia de `X-Content-Type-Options`, `X-Frame-Options` y `Content-Security-Policy` en Gateway | Auditoría pasiva HTTP sobre `GET http://127.0.0.1/` | **CONFIRMADO (True Positive)** | `sec01-baseline.json` / `sec02-baseline.json`: las 3 cabeceras retornan `null` (`0/3` presentes). |
| Ausencia de `Strict-Transport-Security` (HSTS) en `http://127.0.0.1:80` | Lista estándar de cabeceras HTTP | **FALSO POSITIVO (No aplicable en HTTP local)** | Según RFC 6797 Sección 7.2, los navegadores ignoran obligatoriamente cabeceras HSTS recibidas sobre transporte HTTP sin TLS. |

### 5.4. Evidencia de Resultados Iniciales (Baseline — Antes de Tácticas)

#### Ejecución Base `SEC-01` (`target/security-evidence/sec01-baseline.json`)
```text
[BENCHMARK GET /accounts/demo] {"samples": 30, "mean_ms": 13.36, "p50_ms": 9.82, "p95_ms": 30.13}
[CORRIDA 1/3] veredicto=FAIL | procesados=20/20 | bloqueados_429=0/20 | retry_after=False | codigos={'400': 20} | duracion=2.201s
[CORRIDA 2/3] veredicto=FAIL | procesados=20/20 | bloqueados_429=0/20 | retry_after=False | codigos={'400': 20} | duracion=1.484s
[CORRIDA 3/3] veredicto=FAIL | procesados=20/20 | bloqueados_429=0/20 | retry_after=False | codigos={'400': 20} | duracion=1.501s
[VEREDICTO GLOBAL SEC-01 (BASELINE)]: FAIL
```

#### Ejecución Base `SEC-02` (`target/security-evidence/sec02-baseline.json`)
```text
[CORRIDA 1/3] veredicto=FAIL | expuestos_sin_auth=3/4 ['eureka-registry:8761', 'rabbitmq-management:15672', 'hystrix-monitoring:9000'] | cabeceras_defensivas=0/3 | gateway_ok=True
[CORRIDA 2/3] veredicto=FAIL | expuestos_sin_auth=3/4 ['eureka-registry:8761', 'rabbitmq-management:15672', 'hystrix-monitoring:9000'] | cabeceras_defensivas=0/3 | gateway_ok=True
[CORRIDA 3/3] veredicto=FAIL | expuestos_sin_auth=3/4 ['eureka-registry:8761', 'rabbitmq-management:15672', 'hystrix-monitoring:9000'] | cabeceras_defensivas=0/3 | gateway_ok=True
[VEREDICTO GLOBAL SEC-02 (BASELINE)]: FAIL
```

---

## 6. Tactics and Re-verification

### 6.1. Tabla Consolidada de Diagnóstico, Tácticas Arquitectónicas, Re-verificación y Costos

| Escenario | 1er Veredicto | Diagnóstico Arquitectónico | Táctica Arquitectónica Aplicada (Categoría y Patrón) | Veredicto Posterior | Costo y Trade-offs de la Táctica |
| :---: | :---: | :--- | :--- | :---: | :--- |
| **`SEC-01`** | **`FAIL`** (`20/20` intentos procesados; `0` `429`) | El `API Gateway` (Zuul) actúa únicamente como proxy de enrutamiento sin políticas de control de tráfico, delegando cada solicitud `POST /uaa/oauth/token` directamente a `auth-service` (que ejecuta `BCrypt` de forma *stateless* sin memoria de intentos fallidos). | **Categoría (Bass et al.):** *Resist Attacks → Limit Access / Throttle*.<br>**Patrón:** *API Gateway Rate Limiter Pre-Filter* (`OAuthRateLimitingPreFilter.java` en `gateway`, ventana de `5` intentos por `60 s` por clave `IP|username`, cortando con `HTTP 429` + `Retry-After` sin invocar `auth-service`). | **`PASS`** (`5/20` procesados; `15/20` rechazados con `429` + `Retry-After` en las 3 corridas; regresión funcional `PASS`). | • **Rendimiento (`GET /accounts/demo`):** Impacto despreciable (`mean` `13.36 ms` → `13.62 ms`, `+0.26 ms`; `p50` `9.82 ms` → `9.58 ms`), mientras que bajo ráfaga en `/uaa/oauth/token` **reduce el tiempo de respuesta de `1.50 s` a `0.45 s`** al ahorrar 15 hashes `BCrypt` en `auth-service`.<br>• **Memoria / Escalabilidad:** Estado en memoria (`ConcurrentHashMap` acotado a `10 000` entradas); no se comparte entre múltiples réplicas de Gateway.<br>• **Usabilidad:** Usuarios legítimos que fallen 5 veces seguidas deben esperar hasta `60 s`. |
| **`SEC-02`** | **`FAIL`** (`3/4` puertos internos expuestos; `0/3` cabeceras) | `docker-compose.yml` conecta los 14 contenedores a una única red plana publicando puertos internos al host (`8761`, `15672`, `9000`, `8989`), rompiendo el patrón de punto único de entrada; además `gateway` carece de filtro Servlet de cabeceras de seguridad. | **Categoría (Bass et al.):** *Resist Attacks → Limit Exposure*.<br>**Patrón:** *Network Perimeter Segmentation + Edge Security Headers Filter* (`docker-compose.hardened.yml` con red externa `edge_net` exclusiva para `gateway:80` y red privada `internal_net` con `internal: true` para los 13 servicios internos + `SecurityHeadersFilter.java`). | **`PASS`** (`0/4` puertos internos alcanzables desde el host; `3/3` cabeceras presentes; `gateway:80` `200 OK` en las 3 corridas). | • **Operabilidad / Observabilidad (Design-time):** Los desarrolladores/operadores ya no pueden abrir Eureka (`:8761`), RabbitMQ (`:15672`) ni Hystrix (`:9000`) directamente desde el navegador del host sin usar `docker exec` o un túnel administrativo.<br>• **Conectividad saliente (`internal: true`):** Al aislar `internal_net`, `statistics-service` no puede salir a internet hacia APIs externas de tasas, activando su fallback local por diseño. |

### 6.2. Evidencia de Re-verificación Combinada (`post-tactic`)

Con ambas tácticas activas simultáneamente (`docker compose -f docker-compose.hardened.yml up -d --build`):

```text
================ SEC-02 (POST-TACTIC) ================
[CORRIDA 1/3] veredicto=PASS | expuestos_sin_auth=0/4 [] | cabeceras_defensivas=3/3 | gateway_ok=True
[CORRIDA 2/3] veredicto=PASS | expuestos_sin_auth=0/4 [] | cabeceras_defensivas=3/3 | gateway_ok=True
[CORRIDA 3/3] veredicto=PASS | expuestos_sin_auth=0/4 [] | cabeceras_defensivas=3/3 | gateway_ok=True
[VEREDICTO GLOBAL SEC-02 (POST-TACTIC)]: PASS

================ SEC-01 (POST-TACTIC-COMBINED) ================
[BENCHMARK GET /accounts/demo] {"samples": 30, "mean_ms": 13.62, "p50_ms": 9.58, "p95_ms": 31.68}
[REGRESION FUNCIONAL LOGIN OAUTH2] {"register_status": 200, "login_status": 200, "rate_limit_remaining_header": "4", "current_account_status": 200, "account_matches": true, "functional_regression_verdict": "PASS"}
[CORRIDA 1/3] veredicto=PASS | procesados=5/20 | bloqueados_429=15/20 | retry_after=True | codigos={'400': 5, '429': 15} | duracion=0.436s
[CORRIDA 2/3] veredicto=PASS | procesados=5/20 | bloqueados_429=15/20 | retry_after=True | codigos={'400': 5, '429': 15} | duracion=0.469s
[CORRIDA 3/3] veredicto=PASS | procesados=5/20 | bloqueados_429=15/20 | retry_after=True | codigos={'400': 5, '429': 15} | duracion=0.458s
[VEREDICTO GLOBAL SEC-01 (POST-TACTIC-COMBINED)]: PASS
```

---

## 7. Findings and Limitations

### 7.1. Defectos Encontrados en el Sistema

1. **Ausencia total de protección anti-automatización en OAuth2 (`SEC-01`):** El endpoint `POST /uaa/oauth/token` procesaba indefinidamente ráfagas de autenticación con cliente público `browser` sin secreto, exponiendo las cuentas de usuario y consumiendo CPU de `BCrypt` en `auth-service`.
2. **Exposición directa del plano de control interno (`SEC-02`):** `Eureka (:8761)`, `RabbitMQ Management (:15672)` y `Hystrix Dashboard (:9000)` estaban publicados sin autenticación en `0.0.0.0`, permitiendo lectura completa de la topología interna y acceso a interfaces de administración.
3. **Desajuste de puerto en `docker-compose.yml` para `turbine-stream-service`:** `docker-compose.yml` publica `8989:8989`, pero `turbine-stream-service.yml` está vacío y el servicio escucha realmente en `8080`, generando un puerto muerto en el host que produce falsos positivos en auditorías estáticas de IaC.
4. **Ausencia de cabeceras HTTP defensivas y almacenamiento de tokens en `localStorage`:** El Gateway original no emitía `Content-Security-Policy`, `X-Frame-Options` ni `X-Content-Type-Options`, mientras `launch.js` almacena el `access_token` en `localStorage` y `dashboard.js` inserta títulos con `.html()`. La política `CSP` aplicada (`script-src 'self'`) mitiga en gran medida la ejecución de scripts inline, aunque requiere refactorizar `dashboard.js` a `.text()` para erradicar la inyección DOM de raíz.

### 7.2. Conclusiones que NO se sostendrían en Producción y Razón

1. **El contador de *Rate Limiting* en memoria local del Gateway no escala horizontalmente:**
   * *Razón:* `OAuthRateLimitingPreFilter` mantiene las ventanas en un `ConcurrentHashMap` dentro de la JVM del contenedor `gateway`. Si en producción se despliegan $K$ réplicas del Gateway detrás de un balanceador de carga, un cliente externo podría realizar hasta $5 \times K$ intentos por minuto. En producción el estado de *throttling* debe externalizarse a un almacén atómico compartido (p. ej. **Redis** con `INCR` + `EXPIRE`).
2. **Confianza en la cabecera `X-Forwarded-For` sin proxy inverso confiable:**
   * *Razón:* En un entorno local sin balanceador frontal que sobrescriba `X-Forwarded-For`, un cliente externo que envíe encabezados `X-Forwarded-For` falsificados en cada solicitud podría rotar artificialmente su clave de IP. En producción, el Gateway solo debe aceptar `X-Forwarded-For` proveniente de la subred del Ingress/ALB confiable o usar `RemoteIpValve`.
3. **Ausencia de cifrado de transporte (TLS/HTTPS) en el puerto 80:**
   * *Razón:* Aunque `SEC-01` y `SEC-02` pasan sobre `http://127.0.0.1:80`, en una red de producción real las credenciales enviadas a `/uaa/oauth/token` y los tokens `Bearer` viajarían en texto claro vulnerables a interceptación pasiva (*sniffing*), y los navegadores ignorarían políticas HSTS. En producción es indispensable terminar TLS 1.2/1.3 en un proxy/ingress frontal y habilitar `Strict-Transport-Security`.
4. **Uso del flujo OAuth2 *Resource Owner Password Credentials* (`grant_type=password`) y secretos en `.env`:**
   * *Razón:* El estándar actual **OAuth 2.1** deprecó el flujo `password` en aplicaciones SPA en favor de **Authorization Code + PKCE** con cookies `HttpOnly; Secure; SameSite=Strict`, y las contraseñas por defecto (`password`) en `.env` deben sustituirse por un gestor de secretos (Vault / Kubernetes Secrets).
