# Entregable 03 — Pruebas de sistema con Playwright

Pruebas de caja negra de PiggyMetrics desde la interfaz web: casos TC-01 a TC-11 del informe del Equipo B, más dos pruebas que documentan hallazgos (H-02 y H-06).

## Cómo ejecutarlas

```bash
# 1. Sistema levantado (desde la raíz del repositorio)
docker compose -f docker-compose.yml -f docker-compose.dev.yml up -d
# Esperar 2-3 minutos hasta que http://localhost/ cargue

# 2. Una sola vez: instalar Playwright y Chromium
npm install
npx playwright install chromium

# 3. Ejecutar
npx playwright test                          # todos los casos
npx playwright test e2e/tc04-login.spec.js   # un caso
npx playwright show-report                   # reporte HTML con capturas
RATES=live npx playwright test               # con la API de tasas real (reproduce H-05)
```

En Windows (PowerShell), el último comando se escribe `$env:RATES="live"; npx playwright test`.

**Si los casos salen como omitidos (INCONCLUSO) o aparece `net::ERR_SOCKET_NOT_CONNECTED`:** el gateway todavía no responde. Después de `docker compose up`, los servicios de Spring tardan 2-3 minutos en arrancar. Antes de ejecutar, comprueba que `curl -s -o /dev/null -w '%{http_code}' http://localhost/` devuelva `200`, o que `http://localhost/` cargue en el navegador.

## Estructura

| Archivo | Contenido |
|---|---|
| `playwright.config.js` (raíz) | `baseURL` `http://localhost`. Ejecución en serie (un solo sistema compartido). Captura de pantalla en cada caso; video y traza si falla. |
| `e2e/pages/PiggyMetricsApp.js` | Page Object: acciones y localizadores de las cuatro pantallas. |
| `e2e/support/fixtures.js` | Fixture `app`: navegador limpio y doble de la API de tasas. Marca INCONCLUSO si el sistema no responde y adjunta mensajes y errores como evidencia. |
| `e2e/support/data.js` | Usuarios únicos por ejecución, contraseña mínima válida y correos `@example.com` (sin datos reales). |
| `e2e/tcNN-*.spec.js` | Un archivo por caso de prueba. |
| `e2e/h02-*.spec.js`, `e2e/h06-*.spec.js` | Evidencia de hallazgos. |

## Qué cambió respecto a los borradores TC-01 a TC-05

- **Se agregaron aserciones.** Los borradores solo hacían clics (no tenían oráculo), así que pasaban aunque la aplicación no mostrara lo esperado. Ahora cada caso verifica el resultado esperado de la tabla 3.2.
- **El login es automático, sin breakpoint.** Después de Enter, la interfaz gira el formulario y pone el foco en el campo de contraseña. La prueba escribe la contraseña con el teclado sobre ese campo enfocado, como una persona (ver H-03).
- **Datos controlados:** cada ejecución crea usuarios nuevos. TC-02 usa un usuario aleatorio de 3 caracteres y reintenta si ya existe. Ya no se usa el usuario fijo `aaa` ni un correo personal real.
- **Mensajes del sistema:** la interfaz informa con `alert()`. El Page Object los escucha, los acepta y los usa como oráculo (ver H-02).

## Ejecución (sección 4.4)

Ejecución del 2026-12-11, con el doble de tasas (modo por defecto), Chromium y Playwright 1.65.1.

| Caso | Requisitos | Descripción | Resultado esperado | Veredicto |
|---|---|---|---|---|
| TC-01 | FR-01 | Abrir cuenta demo | Ingresos, gastos y ahorros visibles, sin errores | Pasa |
| TC-02 | FR-02 | Registro con usuario de 3 y contraseña de 6 | Avanza al correo y luego a la cuenta | Pasa |
| TC-03 | FR-03 | Registro con usuario de 2 / contraseña de 5 (2 casos) | Mensaje con la regla; no avanza | Pasa |
| TC-04 | FR-04, FR-05 | Tabla de decisión R1, R2, R3 (3 casos) | Solo R1 entra; R2 y R3 muestran "Something went wrong. Please, check your credentials" | Pasa |
| TC-05 | FR-04, FR-06 | Transición de estados: entrar → cuenta → salir → recargar | Vuelve la pantalla de acceso y sigue cerrada al recargar | Pasa |
| TC-06 | FR-07 | Ingreso válido | Visible y persiste al volver a entrar | Pasa |
| TC-07 | FR-08, FR-09 | Gasto válido, valor 0 y título vacío | Solo el válido se guarda; los inválidos se marcan en rojo | Pasa |
| TC-08 | FR-11 | Monto 0, 1, 999999999 y 1000000000; interés 0.00, 0.01, 99.99 y 100.00; guardado de los máximos (9 casos) | Dentro de rango se acepta; fuera de rango no se acepta; los máximos persisten | Pasa |
| TC-09 | FR-10 | Monto, depósito, capitalización e interés; activar y desactivar | Se conservan al volver a entrar | Pasa |
| TC-10 | FR-07, FR-08, FR-12 | Ingreso 1 000/mes, gasto 300/mes → estadísticas | Ingresos 1 000, gastos 300, ahorro disponible 700 | Pasa |
| TC-11 | FR-02, FR-06, FR-09, FR-10, FR-12 | Escenario completo, omitiendo e ingresando correo (2 casos) | Datos y ahorros se conservan al volver a entrar | Pasa |

**Con la API de tasas real (`RATES=live`)** fallan TC-01, TC-06, TC-07, TC-08 (guardado de máximos), TC-09, TC-10 y TC-11, todos por la misma causa (H-05). TC-02 a TC-05 y los límites de TC-08 pasan porque no vuelven a abrir una cuenta con montos.

**Sobre TC-05:** el informe lo marca como "Falla", pero ese fallo venía del problema de automatización de la contraseña (H-03), no de la aplicación. Con el login automático, el cierre de sesión funciona.

## Hallazgos

### Revisión de los hallazgos del informe

| ID | Conclusión tras la ejecución |
|---|---|
| H-01 Acceso poco visible a la demo | **Se confirma** (usabilidad, severidad baja). El botón "Demo account" solo aparece después de pulsar el ícono "i". |
| H-02 Sin mensaje para usuario ya registrado | **No se confirma: es un falso positivo de la automatización.** La aplicación sí muestra "Sorry, account with the same name already exists." en un `alert()`. Playwright descarta los diálogos automáticamente si la prueba no los escucha, por eso la automatización no lo vio y esperó hasta el timeout. Evidencia: `h02-usuario-duplicado.spec.js` (pasa). Sigue habiendo una observación de usabilidad menor: el mensaje es un diálogo del navegador, no un mensaje en la página. |
| H-03 Campo de contraseña no visible | **Se confirma como problema de usabilidad, pero ya no bloquea la automatización.** Al presionar Enter, la interfaz gira el formulario (animación 3D) y deja el foco en el campo de contraseña. Ese campo no siempre se ve como un campo de texto, pero recibe lo que se escribe. La prueba escribe con el teclado sobre el campo enfocado y verifica antes que tenga el foco. Ya no hace falta el breakpoint manual. |
| H-04 Cerrar sesión solo en la bienvenida | **Se confirma** (usabilidad, severidad baja). "Log out" solo existe en la pantalla de bienvenida; desde la configuración hay que volver con el logo. |

### Hallazgos nuevos

#### H-05. La cuenta se muestra vacía si falla el servicio externo de tasas de cambio

**Casos asociados:** TC-01, TC-06, TC-07, TC-08, TC-09, TC-10 y TC-11 en modo `RATES=live`.

**Descripción:** la interfaz pide las tasas de cambio desde el navegador a `https://api.exchangeratesapi.io/latest?base=RUB&symbols=EUR,USD`. Ese servicio ahora exige una API key y responde con error (`missing_access_key`).

**Qué pasa en la interfaz:**
1. Las tasas quedan en 0.
2. Los cálculos de un monto en USD o EUR dan `NaN`.
3. Al abrir la cuenta, el control deslizante de ahorro lanza el error de JavaScript `noUiSlider: 'step' is not numeric`.
4. Ese error interrumpe la carga de la pantalla. La bienvenida aparece sin nombre ("metrics"), y la configuración aparece sin ingresos, sin gastos y sin monto de ahorro.

Los datos **sí están guardados** en el servidor; es la interfaz la que no los muestra. Afecta a toda cuenta con montos en USD o EUR, incluida la demo. Las cuentas recién creadas, todavía sin montos, no se ven afectadas.

**Impacto:** la persona usuaria cree que perdió sus datos. Las funciones FR-01, FR-07, FR-08, FR-10 y FR-12 quedan inutilizables mientras el servicio externo no responda.

**Severidad sugerida:** crítica.

**Recomendación:** obtener las tasas desde el backend, que ya tiene un servicio de tasas con fallback en statistics-service, o manejar el error con valores por defecto. Además, la carga de la pantalla no debería depender de un componente decorativo.

**Cómo se trató en las pruebas:**
- En modo por defecto, la API de tasas se sustituye en el borde de red (`page.route`) con tasas fijas: 1 USD = 80 RUB y 1 EUR = 100 RUB. Así se puede verificar el resto del sistema de forma repetible.
- El modo `RATES=live` reproduce el fallo, con captura de pantalla y el error de JavaScript adjunto como evidencia.

#### H-06. Un segundo cambio hecho dentro de 1,8 segundos se pierde sin aviso

**Caso asociado:** `h06-guardado-descartado.spec.js` (evidencia; marcado como falla esperada). Afecta a FR-07, FR-08 y FR-10.

**Descripción:** cada cambio (añadir, editar o borrar un ítem, o pulsar "Save changes") llama a la función de guardado. Esa función está envuelta en un "debounce" (`main.js:316`) que **descarta** cualquier llamada que llegue menos de 1 800 ms después de la anterior, en lugar de posponerla.

**Resultado observado:** al añadir un ingreso y luego un gasto rápidamente, el gasto se ve en pantalla. Al volver a entrar, el gasto desapareció, porque nunca se envió al servidor. No hay ningún mensaje.

**Impacto:** pérdida silenciosa de datos para quien trabaja rápido, por ejemplo al borrar dos ítems seguidos o al añadir un ítem y pulsar "Save changes" enseguida.

**Severidad sugerida:** alta.

**Recomendación:** usar un debounce real, que guarde el último estado al terminar la ventana, o guardar siempre al cerrar la ventana de edición.

**Cómo se trató en las pruebas:** en TC-06 a TC-11 el Page Object espera a que pase esa ventana antes de la siguiente acción que guarda, como lo haría una persona. Esa espera es explícita y está documentada en `PiggyMetricsApp.js` (`SAVE_WINDOW_MS`). El defecto queda cubierto por su propia prueba.

#### Notas para la automatización

- **Interruptores de ahorro:** los checkbox de depósito y capitalización están ocultos (`display: none`) y lo que se pulsa es su interruptor dibujado. El Page Object pulsa el interruptor.
- **Contenedor de la configuración:** `#settingspage` mide 0×0 aunque la pantalla se vea, así que Playwright lo considera oculto. Se usa la columna de ahorros como señal de que esa pantalla está abierta.
