# Entregable 2 — Verificación a Nivel de Integración (Aporte Subestructura 4)

**Sistema bajo prueba:** PiggyMetrics (`https://github.com/dcifuentesg/piggymetrics`)  
**Rama de implementación:** `feat/se4-gateway-account-integration`  
**Subestructura asignada:** **SE-4 — Lógica ↔ Borde (`API Gateway ↔ Account Service`)**  
**Casos de prueba implementados:** `TC-02`, `TC-04`, `TC-06`, `TC-07`, `TC-08`, `TC-09`  
**Responsable:** Anderson Vargas (Equipo B)

> Este documento contiene las **Secciones 5, 6, 7 y 8** listas para integrar directamente en el documento consolidado `Entregable2_GrupoB_ArquitecturaCalidadSoftware.docx` (`team-B-p2.pdf`).

---

## 5. Ambiente, implementación y ejecución (Subestructura 4 — SE-4)

### 5.1. Herramientas utilizadas

| Rol en la suite SE-4 | Herramienta / Tecnología | Propósito |
| :--- | :--- | :--- |
| Framework de pruebas y aserciones | **JUnit 4** (`junit:4.12`), **Jackson** (`ObjectMapper`) | Ejecución de casos etiquetados con `@TestCaseId` y verificación estructural JSON |
| Orquestación efímera de contenedores | **Testcontainers 1.19.8** (`GenericContainer`, `Network`) sobre **Docker Desktop 27.4.0** | Creación y destrucción automática de la red privada y todos los servicios reales sin puertos fijos |
| Inyección de fallos de red en el conector | **Toxiproxy 2.5.0** (`org.testcontainers:toxiproxy:1.19.8`, `ToxiproxyClient`) | Proxy TCP transparente en el conector `Gateway → Account Service` para inyectar latencia (`TC-08`) y cortes de enlace (`TC-09`) |
| Stub externo de autenticación | **WireMock 2.35.0** (`wiremock/wiremock:2.35.0-alpine`) | Doble controlado de `auth-service` (fuera de SE-4) para responder `/uaa/oauth/token` y `/uaa/users` y auditar exactamente cuántas invocaciones recibió |
| Verificación directa de datos | **MongoDB Java Driver 3.6.4** (`org.mongodb:mongo-java-driver`) | Limpieza, sembrado de cuenta `demo` y verificación de documentos en `account-mongodb` efímero |
| Trazabilidad distribuida (oráculo proveedor) | **Spring Cloud Sleuth** (`X-B3-TraceId`) + logs de `DispatcherServlet` / `Zuul` | Correlacionar cada petición del driver con la recepción exacta de método y ruta del lado proveedor (`Account Service`) |
| Reporte de veredictos por caso | `Se4VerdictListener` + `@TestCaseId` + **Maven Surefire** (`-Pse4-integration`) | Imprimir veredicto (`PASS`/`FAIL`/`SKIP`) por cada `TC-XX` en consola y en `gateway/target/se4-integration-verdicts.txt` |

### 5.2. Arquitectura del entorno efímero y aislamiento de datos

Todas las dependencias reales se crean programáticamente en `Se4IntegrationEnvironment.java` dentro de una red Docker privada efímera (`Network.newNetwork()`), **sin direcciones ni puertos quemados en el host** (Docker asigna puertos efímeros aleatorios y **Ryuk** elimina automáticamente contenedores y red al finalizar):

* **Componentes REALES dentro de SE-4:**
  * `gateway` (`sqshq/piggymetrics-gateway:latest`, Zuul + Ribbon, puerto interno `4000` mapeado dinámicamente).
  * `account-service` (`sqshq/piggymetrics-account-service:latest`, Spring Boot + Bean Validation, contexto `/accounts`, puerto interno `6000` mapeado dinámicamente).
  * Infraestructura real del conector: `config` (`sqshq/piggymetrics-config:latest`, requerido por `fail-fast: true`), `registry` (`sqshq/piggymetrics-registry:latest`, descubrimiento Eureka) y `connector-proxy` (`ghcr.io/shopify/toxiproxy:2.5.0`) intercalado en el conector `Gateway → Account Service` (`account-service` se registra en Eureka anunciando `ip-address` de Toxiproxy y puerto `8666`, que reenvía a `account-service:6000`).
* **Dependencias EXTERNAS a SE-4 (sustituidas/controladas):**
  * `auth-service` → Stub HTTP en WireMock (`auth-service:5000`), invocado solo en los casos válidos de `TC-04`.
  * `account-mongodb` → Instancia efímera de MongoDB (`sqshq/piggymetrics-mongodb:latest`), controlada directamente por la suite.
* **Estrategia de aislamiento de datos y estado entre pruebas (`@Before prepareCleanState()`):**
  1. Se remueven todos los tóxicos activos y se rehabilita el enlace en Toxiproxy.
  2. Si `account-service` fue detenido (tras `TC-07`), se vuelve a iniciar y se espera confirmación de enrutamiento desde Gateway.
  3. Se reinicia WireMock (`POST /__admin/reset`) y se reinstalan los stubs de `/uaa/oauth/token` y `/uaa/users` dejando el contador de peticiones en `0`.
  4. Se elimina la colección `accounts` en MongoDB (`drop()`) y se siembra nuevamente un documento `demo` limpio e idéntico.
  5. Cada petición HTTP enviada por el driver genera un identificador único de traza `X-B3-TraceId` de 16 caracteres hexadecimales, aislando completamente la lectura de logs de `gateway` y `account-service` entre pruebas.
  6. En `TC-04`, cada combinación válida usa un `username` único (`u3a`, `u20a...`, `u3b`, `u20b...`) para evitar colisiones.

### 5.3. Ubicación en el repositorio y comando único de ejecución

* **Suite de pruebas:** `gateway/src/test/java/com/piggymetrics/gateway/integration/se4/Se4GatewayAccountIntegrationTest.java`
* **Infraestructura efímera y soporte:** `gateway/src/test/java/com/piggymetrics/gateway/integration/se4/support/` (`Se4IntegrationEnvironment.java`, `TestCaseId.java`, `Se4VerdictListener.java`)
* **Perfil Maven dedicado:** `se4-integration` en `gateway/pom.xml` (excluido del `mvn test` unitario por defecto).
* **Comando único de ejecución** (crea el entorno efímero, ejecuta las 6 pruebas, reporta el veredicto por caso y destruye el entorno):
  * En **PowerShell (Windows):**
    ```powershell
    .\scripts\test-se4-integration.ps1
    ```
  * En **CMD (Windows):**
    ```cmd
    scripts\test-se4-integration.cmd
    ```
  * Con **Maven directamente (JDK 8):**
    ```bash
    mvn test -pl gateway -Pse4-integration
    ```

### 5.4. Evidencia de ejecución y resultados observados

```text
[INFO] Running com.piggymetrics.gateway.integration.se4.Se4GatewayAccountIntegrationTest
[VEREDICTO-SE4] PASS  TC-02   Se4GatewayAccountIntegrationTest.tc02_shouldRouteGetAccountsDemoFromGatewayToAccountServicePreservingPrefix
[VEREDICTO-SE4] PASS  TC-04   Se4GatewayAccountIntegrationTest.tc04_shouldEnforceUserBoundaryValuesAcrossGatewayToAccountService
[VEREDICTO-SE4] PASS  TC-06   Se4GatewayAccountIntegrationTest.tc06_shouldSatisfyGetAccountsDemoContractOnBothConsumerAndProviderSides
[VEREDICTO-SE4] PASS  TC-07   Se4GatewayAccountIntegrationTest.tc07_shouldReportProviderFailureWhenAccountServiceIsStopped
[VEREDICTO-SE4] PASS  TC-08   Se4GatewayAccountIntegrationTest.tc08_shouldApplyGatewayTimeoutWhenAccountServiceExceeds20Seconds
[VEREDICTO-SE4] PASS  TC-09   Se4GatewayAccountIntegrationTest.tc09_shouldReportConnectionErrorAndNotReachProviderWhenLinkIsCut
[INFO] Tests run: 6, Failures: 0, Errors: 0, Skipped: 0, Time elapsed: 132.931 s
[VEREDICTO-SE4] total=6 aprobadas=6 fallidas=0 ignoradas=0
[INFO] BUILD SUCCESS
```

#### Detalle observado en ambos lados del conector por caso de prueba

| ID | Aspecto | Respuesta observada en Gateway (consumidor) | Observación en conector / proveedor (`Account Service` / Stubs) | Veredicto |
| :---: | :--- | :--- | :--- | :---: |
| **`TC-02`** | Conectividad HTTP | `HTTP 200` (`19 ms`), JSON de cuenta `demo` (`note: "demo note"`) | Eureka resuelve `ACCOUNT-SERVICE` en `connector-proxy:8666`; logs de `account-service` confirman el mismo `X-B3-TraceId` procesando `GET [/accounts/demo]` (`stripPrefix: false`). | **PASS** |
| **`TC-04`** | Límites de interfaz (`POST /accounts/`) | 4 casos fuera de límite (`user`: 2, 21; `pwd`: 5, 41) → **`HTTP 400 Bad Request`**.<br>4 casos en límites válidos (`3/20`, `6/40`) → **`HTTP 200 OK`**. | Inválidos: `account-service` recibió `POST /accounts/`, **`0` llamadas** al stub `auth-service` (`/uaa/users`) y **`0` documentos** en MongoDB.<br>Válidos: **`+1` llamada** al stub `auth-service` y documento creado en MongoDB. | **PASS** |
| **`TC-06`** | Contrato (consumidor y proveedor) | Ruta Zuul `/accounts/** → serviceId=account-service`, `stripPrefix=false`, `sensitiveHeaders` vacío; `HTTP 200`, `application/json;charset=UTF-8`. | Llamada directa a proveedor `GET /accounts/demo` (`context-path=/accounts`) devuelve exactamente los 6 campos raíz (`name`, `lastSeen`, `incomes`, `expenses`, `saving`, `note`) y subcampos de `saving`/`incomes`, idénticos al consumidor. | **PASS** |
| **`TC-07`** | Fallo: proveedor detenido | **`HTTP 500`** (`61 ms`), `{"status":500,"error":"Internal Server Error","message":"GENERAL"}`, sin datos de cuenta. | Contenedor `account-service` detenido (`isRunning=false`); Gateway registra `SendErrorFilter: Error during filtering` con el `traceId`. | **PASS** |
| **`TC-08`** | Fallo: proveedor no responde (> 20 s) | **`HTTP 500`** (**`20 648 – 20 761 ms`**), `{"status":500,"error":"Internal Server Error","message":"TIMEOUT"}`, sin datos de cuenta. | Latencia de `25 000 ms` activa en Toxiproxy; Gateway corta alrededor del límite efectivo de `~20 s` y `account-service` sí registra en logs la recepción de `GET /accounts/demo`. | **PASS** |
| **`TC-09`** | Fallo: conexión interrumpida | **`HTTP 500`** (`12 ms`), `{"status":500,"error":"Internal Server Error","message":"GENERAL"}`, sin datos de cuenta. | Enlace deshabilitado en Toxiproxy (`isEnabled=false`); Gateway registra el error y **`Account Service` registra `false` (0 solicitudes recibidas)** para el `traceId`. | **PASS** |

---

## 6. Adecuación de las pruebas (Subestructura 4 — SE-4)

### 6.1. Cobertura de interacción

* **Conectores ejercitados:**
  * Conector #3 (`API Gateway → account-service`, HTTP/JSON vía Zuul + Ribbon): **Cubierto** en operación normal, límites de entrada, verificación contractual de ambos lados y 3 modos de fallo (caída de proveedor, latencia/timeout y corte de enlace).
  * Conector #6 / #18 (`API Gateway ↔ registry` y `account-service ↔ registry`, descubrimiento Eureka): **Cubierto** de forma real en cada arranque y recuperación tras `TC-07`.
* **Operaciones de la interfaz `/accounts/**` ejercitadas:**
  * `GET /accounts/{name}` (con `name = "demo"`): **Cubierta** (`TC-02`, `TC-06`, `TC-07`, `TC-08`, `TC-09`).
  * `POST /accounts/` (creación de cuenta y validación `@Valid` de `User`): **Cubierta** (`TC-04`, 8 combinaciones de bordes).
* **Operaciones no cubiertas en SE-4 y justificación:**
  * `GET /accounts/current` y `PUT /accounts/current`: **No ejercitadas directamente en SE-4** porque requieren autenticación OAuth2 con token Bearer validado contra `auth-service` (`CustomUserInfoTokenServices` → `GET /uaa/users/current`) y `PUT /accounts/current` invoca además a `statistics-service`. Ambas interacciones involucran conectores fuera del límite de SE-4 (y el manejo de `PUT /accounts/current` sobre la base real se cubre en SE-3 / `TC-05`, mientras que el riesgo de cabeceras `Authorization` en Zuul se mitigó fortaleciendo `TC-06`).

### 6.2. Detección de defectos de interacción (Fault Detection)

Para evaluar la capacidad de detección de la suite (requisito 3.5), se introdujeron **3 defectos reales de interacción** en la configuración servida por `config-server` (`gateway.yml`) mediante el parámetro efímero `-Dse4.defect=D1|D2|D3` (sin alterar el código de producción) y se ejecutaron las pruebas contra los contenedores reales:

| ID Defecto | Defecto inyectado en la interacción | Comando reproducible | Resultado inicial | Tests que lo detectaron | Acción de fortalecimiento y resultado final |
| :---: | :--- | :--- | :---: | :--- | :--- |
| **`D1`** | **Cambio de formato de ruta en el consumidor:** `zuul.routes.account-service.stripPrefix` cambiado de `false` a `true` (Zuul recorta `/accounts` y envía `/demo` en vez de `/accounts/demo`). | `mvn test -pl gateway -Pse4-integration -Dse4.defect=D1` | **Detectado** | **`TC-02`** (`FAIL`: esperaba `200`, obtuvo `500`), **`TC-04`** (`FAIL`: `Account Service` no observó `POST /accounts/`), **`TC-06`** (`FAIL`: `stripPrefix` esperado `false`, observado `true`). | No requirió cambios; 3 tests detectaron el defecto desde el primer intento. |
| **`D2`** | **Estrechamiento de límite temporal en un solo lado:** `ribbon.ReadTimeout` (y `socket-timeout-millis`/`hystrix`) reducido de `20 000 ms` a `5 000 ms` solo en Gateway. | `mvn test -pl gateway -Pse4-integration -Dse4.defect=D2` | **Detectado** | **`TC-08`** (`FAIL`: Gateway cortó en **`5 217 ms`**, violando la aserción del límite efectivo `18 000 – 24 500 ms`). | No requirió cambios; `TC-08` detectó la regresión temporal con precisión. *(Nota: en una primera iteración solo se redujo `hystrix...timeoutInMilliseconds` a `5 000 ms` y el corte siguió en `20 716 ms`, revelando un hallazgo adicional documentado en la Sección 7).* |
| **`D3`** | **Cambio de contrato de reenvío de cabeceras en Zuul:** `zuul.routes.account-service.sensitiveHeaders` configurado como `Cookie,Set-Cookie,Authorization` (comportamiento por defecto si se borra la línea vacía). | `mvn test -pl gateway -Pse4-integration -Dse4.defect=D3` | **NO detectado** (`TC-02`, `TC-04` y `TC-06` pasaron en verde) | Ninguno inicialmente (los endpoints públicos `/demo` y `POST /` no requieren cabecera `Authorization`). | **Se fortaleció `TC-06`** agregando una aserción contractual del lado consumidor sobre `zuul.routes.account-service.sensitiveHeaders` (debe permanecer vacío para no bloquear `Authorization`). Al re-ejecutar `D3`, **`TC-06` falló inmediatamente** (`FAIL`: observado `'Cookie,Set-Cookie,Authorization'`). |

Tras fortalecer `TC-06`, la tasa de detección de defectos de interacción en SE-4 pasó de **2/3 (66.7%)** a **3/3 (100%)**, y la re-ejecución limpia de la suite completa (sin defectos) aprobó **6/6 tests**.

---

## 7. Hallazgos (Subestructura 4 — SE-4)

### 7.1. Defectos encontrados en la interacción

1. **H-SE4-01 — Exposición de contraseña en texto plano en errores de validación (`API Gateway ↔ Account Service`, `POST /accounts/`):**
   * *Partes y conector:* `Account Service` → `API Gateway` → cliente HTTP (`TC-04`).
   * *Resultado esperado:* Rechazar payloads con `password` fuera de rango (5 o 41 caracteres) con `HTTP 400` sin exponer credenciales sensibles en el cuerpo de respuesta.
   * *Resultado observado:* `Account Service` carece de manejador para `MethodArgumentNotValidException` en `ErrorHandler.java` (tiene un comentario `// TODO add MethodArgumentNotValidException handler`), por lo que Spring Boot retorna el objeto de error por defecto incluyendo `"field":"password","rejectedValue":"p5abc"` en texto plano a través del Gateway.
2. **H-SE4-02 — Códigos HTTP de error genéricos `500` para fallos de conectividad y timeout (`API Gateway ↔ Account Service`):**
   * *Partes y conector:* `API Gateway (Zuul)` ante fallos de `Account Service` (`TC-07`, `TC-08`, `TC-09`).
   * *Resultado esperado:* Según convenciones HTTP REST para un API Gateway, distinguir servicio caído/no disponible (`502 Bad Gateway` / `503 Service Unavailable`) y tiempo de espera agotado (`504 Gateway Timeout`).
   * *Resultado observado:* Zuul devuelve **`HTTP 500 Internal Server Error`** en los tres escenarios: `"message":"GENERAL"` tanto cuando el proveedor está detenido (`TC-07`) como cuando se corta la red (`TC-09`), y `"message":"TIMEOUT"` cuando se agota el tiempo de espera (`TC-08`), impidiendo al consumidor (FrontEnd) distinguir un error interno de un fallo temporal de red o disponibilidad.

### 7.2. Problemas e imprecisiones en los contratos

1. **Desalineación entre timeouts de Hystrix y Ribbon en `gateway.yml` (confirmado en `TC-08` y `D2`):**
   * `gateway.yml` declara `hystrix.command.default.execution.isolation.thread.timeoutInMilliseconds: 20000` y `ribbon.ReadTimeout: 20000`.
   * Al ejecutar `TC-08` y el experimento `D2`, se confirmó que: (a) Zuul emite en cada llamada el aviso `WARN AbstractRibbonCommand: The Hystrix timeout of 20000ms for the command account-service is set lower than the combination of the Ribbon read and connect timeout, 80000ms`, y (b) al reducir solo el timeout de Hystrix a `5 000 ms`, el Gateway igualmente esperó **`20 716 ms`** porque Zuul opera con aislamiento `SEMAPHORE` por defecto y el límite efectivo real lo gobierna `ribbon.ReadTimeout: 20000` (el corte solo bajó a `5 217 ms` al cambiar `ribbon.ReadTimeout`). El contrato documentado en `gateway.yml` induce a error al sugerir que el timeout de Hystrix en modo `thread` controla la espera.
2. **Contrato de errores implícito confirmado en ejecución:**
   * Los supuestos dejados abiertos en la Sección 3.2 del documento del equipo quedaron confirmados empíricamente: `POST /accounts/` inválido retorna `HTTP 400` con payload estándar de Spring Boot (y sin invocar a `auth-service` ni escribir en MongoDB), y los fallos de proveedor/red/timeout en Zuul retornan `HTTP 500` con `message` igual a `GENERAL` o `TIMEOUT`.

### 7.3. Interacciones difíciles de verificar y razón

1. **Interceptación del conector dinámico `Zuul → Eureka/Ribbon → Account Service` para inyección de latencia y corte de red (`TC-08`, `TC-09`):**
   * *Razón:* `gateway.yml` enruta por `serviceId: account-service` (sin URL fija) y `application.yml` en `config-server` impone `eureka.instance.prefer-ip-address: true` con mayor precedencia que las variables de entorno locales. Por ello, no basta con pasar una URL fija al Gateway; fue necesario intercalar **Toxiproxy** en la red efímera y anunciar su IP/puerto (`eureka.instance.ip-address` + `non-secure-port=8666`) desde `account-service` hacia Eureka.
2. **Propagación de dependencias de `POST /accounts/` hacia `auth-service` vía Ribbon + OAuth2 (`TC-04`):**
   * *Razón:* Aunque `POST /accounts/` es público (`permitAll()`), cuando los datos de `User` pasan `@Valid`, `AccountServiceImpl.create()` solicita primero un token `client_credentials` a `http://auth-service:5000/uaa/oauth/token` y luego invoca `@FeignClient(name = "auth-service")` mediante Ribbon. Para mantener `auth-service` como stub externo fuera de SE-4 sin registrarlo en Eureka, se configuró `ConfigurationBasedServerList` apuntando al contenedor WireMock.
3. **Observación del lado proveedor en ausencia de acceso directo a memoria del proceso:**
   * *Razón:* Al ejecutarse `gateway` y `account-service` en contenedores Docker independientes, el oráculo no puede usar mocks en memoria; se resolvió propagando `X-B3-TraceId` único por petición y verificando los logs de `DispatcherServlet` en `account-service` junto con el registro de solicitudes de WireMock y el estado real de MongoDB.

---

## 8. Conclusiones (Aporte SE-4)

* La verificación a nivel de integración de la **Subestructura 4 (`API Gateway ↔ Account Service`)** con componentes reales en un entorno efímero de Testcontainers + Toxiproxy + WireMock permitió comprobar el comportamiento real de enrutamiento Zuul/Ribbon/Eureka, los límites de validación de `POST /accounts/`, la equivalencia contractual consumidor-proveedor y la respuesta ante tres fallos de infraestructura que ninguna prueba unitaria podía reproducir.
* El análisis de adecuación mediante inyección de 3 defectos reales de interacción (`D1`, `D2`, `D3`) demostró el valor práctico de evaluar la suite: `D3` (bloqueo de `Authorization` en `sensitiveHeaders`) evidenció un punto ciego inicial que se corrigió fortaleciendo `TC-06`, llevando la detección al 100% y dejando hallazgos accionables de seguridad (exposición de `password` en `rejectedValue`) y de contrato operativo (uso de `HTTP 500` genérico y predominio real de `ribbon.ReadTimeout` sobre Hystrix).
