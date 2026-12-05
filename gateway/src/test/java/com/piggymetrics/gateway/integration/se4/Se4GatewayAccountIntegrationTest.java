package com.piggymetrics.gateway.integration.se4;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.piggymetrics.gateway.integration.se4.support.Se4IntegrationEnvironment;
import com.piggymetrics.gateway.integration.se4.support.Se4IntegrationEnvironment.HttpResponse;
import com.piggymetrics.gateway.integration.se4.support.TestCaseId;
import eu.rekawek.toxiproxy.model.ToxicDirection;
import eu.rekawek.toxiproxy.model.toxic.Latency;
import org.bson.Document;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.FixMethodOrder;
import org.junit.Test;
import org.junit.runners.MethodSorters;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Suite de verificación a nivel de integración para la Subestructura 4 (SE-4):
 * API Gateway (Zuul + Ribbon + Eureka) <-> Account Service.
 *
 * <p>Casos de prueba implementados (Entregable 2, Sección 4.1):
 * <ul>
 *   <li>TC-02: Conectividad HTTP con evidencia del lado proveedor</li>
 *   <li>TC-04: Límites de interfaz y datos sobre POST /accounts/ (JSON User)</li>
 *   <li>TC-06: Prueba de contrato verificada en consumidor (Zuul) y proveedor (AccountController)</li>
 *   <li>TC-07: Inyección de fallo: proveedor falla (Account Service detenido)</li>
 *   <li>TC-08: Inyección de fallo: proveedor no responde (demora > 20 s)</li>
 *   <li>TC-09: Inyección de fallo: conexión interrumpida entre Gateway y Account Service</li>
 * </ul>
 */
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
public class Se4GatewayAccountIntegrationTest {

	private static final ObjectMapper MAPPER = new ObjectMapper();
	private static Se4IntegrationEnvironment env;

	@BeforeClass
	public static void startEphemeralEnvironment() throws Exception {
		env = new Se4IntegrationEnvironment();
		env.start();
	}

	@AfterClass
	public static void stopEphemeralEnvironment() {
		if (env != null) {
			env.stop();
		}
	}

	@Before
	public void isolateTestState() throws Exception {
		env.prepareCleanState();
	}

	/**
	 * TC-02 — Conectividad HTTP (API Gateway <-> Account Service).
	 * Verifica que Zuul resuelva account-service vía Eureka/Ribbon, conserve el prefijo /accounts/demo
	 * y que Account Service realmente reciba y procese la petición con el mismo traceId.
	 */
	@TestCaseId("TC-02")
	@Test
	public void tc02_shouldRouteGetAccountsDemoFromGatewayToAccountServicePreservingPrefix() throws Exception {
		HttpResponse response = env.sendToGateway("GET", "/accounts/demo", null, 15_000);

		System.out.printf("[TC-02] Gateway response: status=%d duration=%dms traceId=%s body=%s%n",
				response.statusCode, response.durationMs, response.traceId, response.body);

		// 1. Oráculo del lado del driver (respuesta recibida desde API Gateway)
		assertEquals("Gateway debe responder HTTP 200 al enrutar /accounts/demo", 200, response.statusCode);
		JsonNode body = MAPPER.readTree(response.body);
		assertEquals("demo", body.get("name").asText());
		assertNotNull("Debe retornar el objeto saving de la cuenta demo", body.get("saving"));
		assertEquals("demo note", body.get("note").asText());

		// 2. Oráculo del lado del conector (Eureka) y del lado proveedor (Account Service)
		HttpResponse eurekaApps = Se4IntegrationEnvironment.sendHttp(
				"GET", env.getEurekaBaseUrl() + "/eureka/apps/ACCOUNT-SERVICE", null, null, 5_000);
		assertEquals(200, eurekaApps.statusCode);
		assertTrue("Eureka debe registrar la instancia de ACCOUNT-SERVICE apuntando al conector-proxy",
				eurekaApps.body.contains(env.getToxiproxyIp())
						&& eurekaApps.body.contains(String.valueOf(env.getToxiproxyAccountPort())));

		String providerLogs = waitForLogContaining(env::getAccountServiceLogs, response.traceId, 5_000);
		System.out.println("[TC-02] Provider log evidence for traceId " + response.traceId + ":\n"
				+ extractMatchingLines(providerLogs, response.traceId));

		assertTrue("Account Service debe registrar el mismo X-B3-TraceId propagado por Gateway: " + response.traceId,
				providerLogs.contains(response.traceId));
		assertTrue("Account Service debe observar la ruta /accounts/demo con el prefijo conservado (stripPrefix: false)",
				containsLineWithAll(providerLogs, response.traceId, "GET", "/accounts/demo"));
	}

	/**
	 * TC-04 — Límites de interfaz y datos (API Gateway <-> Account Service).
	 * Tabla de valores límite sobre POST /accounts/ con JSON User:
	 * username: 2 (inválido), 3 (mín válido), 20 (máx válido), 21 (inválido)
	 * password: 5 (inválido), 6 (mín válido), 40 (máx válido), 41 (inválido)
	 * Verifica tanto la respuesta HTTP vía Gateway como el oráculo del otro lado
	 * (llamadas recibidas por el stub de Auth Service y documentos persistidos en MongoDB).
	 */
	@TestCaseId("TC-04")
	@Test
	public void tc04_shouldEnforceUserBoundaryValuesAcrossGatewayToAccountService() throws Exception {
		List<UserBoundaryCase> cases = Arrays.asList(
				// Casos inválidos (fuera de límites): deben rechazarse ANTES de invocar Auth o guardar en DB
				new UserBoundaryCase("user_below_min_2",  makeString("u2", 2),   makeString("p6", 6),   false),
				new UserBoundaryCase("user_above_max_21", makeString("u21", 21), makeString("p6", 6),   false),
				new UserBoundaryCase("pwd_below_min_5",   makeString("u3i", 3),  makeString("p5", 5),   false),
				new UserBoundaryCase("pwd_above_max_41",  makeString("u20i", 20), makeString("p41", 41), false),

				// Casos válidos (en los límites exactos 3/20 y 6/40) con nombres únicos
				new UserBoundaryCase("min_user_3_min_pwd_6",   makeString("u3a", 3),  makeString("p6v", 6),   true),
				new UserBoundaryCase("max_user_20_max_pwd_40", makeString("u20a", 20), makeString("p40v", 40), true),
				new UserBoundaryCase("min_user_3_max_pwd_40",  makeString("u3b", 3),  makeString("p40w", 40), true),
				new UserBoundaryCase("max_user_20_min_pwd_6",  makeString("u20b", 20), makeString("p6w", 6),   true)
		);

		for (UserBoundaryCase c : cases) {
			int authCallsBefore = env.countAuthCreateUserRequests();
			String payload = String.format("{\"username\":\"%s\",\"password\":\"%s\"}", c.username, c.password);

			HttpResponse response = env.sendToGateway("POST", "/accounts/", payload, 15_000);

			int authCallsAfter = env.countAuthCreateUserRequests();
			int authDelta = authCallsAfter - authCallsBefore;
			Document savedDoc = env.findAccountInMongo(c.username);

			String providerLogs = waitForLogContaining(env::getAccountServiceLogs, response.traceId, 5_000);

			System.out.printf("[TC-04] case=%-22s userLen=%2d pwdLen=%2d expectedValid=%-5s -> status=%d authDelta=%d inMongo=%-5s body=%s%n",
					c.label, c.username.length(), c.password.length(), c.expectedValid,
					response.statusCode, authDelta, savedDoc != null, response.body);

			// Verificar que la petición cruzó realmente el conector hasta Account Service
			assertTrue("Account Service debe observar la petición POST /accounts/ para " + c.label,
					containsLineWithAll(providerLogs, response.traceId, "POST", "/accounts/"));

			if (c.expectedValid) {
				assertEquals("Caso válido " + c.label + " debe retornar HTTP 200", 200, response.statusCode);
				JsonNode json = MAPPER.readTree(response.body);
				assertEquals("La respuesta debe contener el nombre de cuenta creado", c.username, json.get("name").asText());
				assertNotNull("La cuenta creada debe incluir saving inicial", json.get("saving"));
				assertEquals("Caso válido " + c.label + " debe invocar exactamente 1 vez a Auth stub (/uaa/users)",
						1, authDelta);
				assertNotNull("Caso válido " + c.label + " debe persistir el documento en MongoDB", savedDoc);
			} else {
				assertEquals("Caso inválido " + c.label + " debe rechazarse con HTTP 400 (Bean Validation)",
						400, response.statusCode);
				assertEquals("Caso inválido " + c.label + " NO debe invocar Auth stub antes de fallar validación",
						0, authDelta);
				assertNull("Caso inválido " + c.label + " NO debe crear documento en MongoDB", savedDoc);
			}
		}
	}

	/**
	 * TC-06 — Prueba de contrato verificada en consumidor (API Gateway / Zuul) y proveedor (Account Service).
	 * Compara la ruta configurada en Zuul (/accounts/**, serviceId=account-service, stripPrefix=false)
	 * contra el endpoint real del AccountController (GET /{name} bajo context-path /accounts) y valida
	 * que método, ruta, Content-Type y representación JSON de Account coincidan en ambos lados.
	 */
	@TestCaseId("TC-06")
	@Test
	public void tc06_shouldSatisfyGetAccountsDemoContractOnBothConsumerAndProviderSides() throws Exception {
		// 1. Verificación del contrato del lado CONSUMIDOR (configuración real de Zuul en Gateway)
		JsonNode gatewayConfig = env.fetchServiceConfig("gateway");
		String zuulPath = findConfigProperty(gatewayConfig, "zuul.routes.account-service.path");
		String zuulServiceId = findConfigProperty(gatewayConfig, "zuul.routes.account-service.serviceId");
		String zuulStripPrefix = findConfigProperty(gatewayConfig, "zuul.routes.account-service.stripPrefix");
		String zuulSensitiveHeaders = findConfigProperty(gatewayConfig, "zuul.routes.account-service.sensitiveHeaders");

		assertEquals("/accounts/**", zuulPath);
		assertEquals("account-service", zuulServiceId);
		assertEquals("false", zuulStripPrefix);
		// Fortalecimiento tras experimento D3 (Adecuación 3.5): sensitiveHeaders debe quedar vacío para reenviar Authorization
		assertTrue("sensitiveHeaders en /accounts/** debe estar vacío para no bloquear Authorization (observado: '"
						+ zuulSensitiveHeaders + "')",
				zuulSensitiveHeaders == null || zuulSensitiveHeaders.trim().isEmpty());

		HttpResponse consumerResp = env.sendToGateway("GET", "/accounts/demo", null, 15_000);
		assertEquals("Consumidor (Gateway) debe recibir HTTP 200", 200, consumerResp.statusCode);
		assertNotNull("Consumidor debe recibir Content-Type", consumerResp.contentType);
		assertTrue("Content-Type del consumidor debe ser JSON",
				consumerResp.contentType.toLowerCase().contains("application/json"));

		// Confirmar en los logs del proveedor que el consumidor envió exactamente GET /accounts/demo
		String providerLogs = waitForLogContaining(env::getAccountServiceLogs, consumerResp.traceId, 5_000);
		assertTrue("El conector debe entregar GET /accounts/demo conservando el prefijo",
				containsLineWithAll(providerLogs, consumerResp.traceId, "GET", "/accounts/demo"));

		// 2. Verificación del contrato del lado PROVEEDOR (context-path + llamada directa a AccountController)
		JsonNode accountConfig = env.fetchServiceConfig("account-service");
		String contextPath = findConfigProperty(accountConfig, "server.servlet.context-path");
		assertEquals("/accounts", contextPath);

		HttpResponse providerResp = env.sendDirectToAccountService("GET", "/accounts/demo", null, 15_000);
		assertEquals("Proveedor (Account Service directo) debe responder HTTP 200", 200, providerResp.statusCode);
		assertNotNull("Proveedor debe responder Content-Type", providerResp.contentType);
		assertTrue("Content-Type del proveedor debe ser JSON",
				providerResp.contentType.toLowerCase().contains("application/json"));

		// 3. Verificación del esquema JSON de Account en ambos lados y equivalencia exacta
		JsonNode consumerJson = MAPPER.readTree(consumerResp.body);
		JsonNode providerJson = MAPPER.readTree(providerResp.body);

		Set<String> expectedTopFields = new HashSet<>(Arrays.asList(
				"name", "lastSeen", "incomes", "expenses", "saving", "note"));
		Set<String> consumerFields = fieldNamesOf(consumerJson);
		Set<String> providerFields = fieldNamesOf(providerJson);

		System.out.printf("[TC-06] Consumer (Gateway Zuul): route=%s -> serviceId=%s stripPrefix=%s | GET /accounts/demo -> status=%d contentType=%s fields=%s%n",
				zuulPath, zuulServiceId, zuulStripPrefix, consumerResp.statusCode, consumerResp.contentType, consumerFields);
		System.out.printf("[TC-06] Provider (AccountService): contextPath=%s | GET /accounts/demo -> status=%d contentType=%s fields=%s%n",
				contextPath, providerResp.statusCode, providerResp.contentType, providerFields);

		assertEquals("Los campos JSON del consumidor deben coincidir con el contrato Account",
				expectedTopFields, consumerFields);
		assertEquals("Los campos JSON del proveedor deben coincidir con el contrato Account",
				expectedTopFields, providerFields);
		assertEquals("La representación Account entregada por Gateway debe ser idéntica a la del proveedor",
				providerJson, consumerJson);

		// Validar sub-estructura de saving e items del contrato
		assertEquals("demo", providerJson.get("name").asText());
		assertTrue("incomes debe ser arreglo JSON", providerJson.get("incomes").isArray());
		assertTrue("expenses debe ser arreglo JSON", providerJson.get("expenses").isArray());
		assertFalse("incomes de demo no debe estar vacío", providerJson.get("incomes").size() == 0);
		assertTrue("saving debe ser objeto JSON", providerJson.get("saving").isObject());

		Set<String> expectedSavingFields = new HashSet<>(Arrays.asList(
				"amount", "currency", "interest", "deposit", "capitalization"));
		assertEquals("saving debe respetar todos los campos del contrato",
				expectedSavingFields, fieldNamesOf(providerJson.get("saving")));

		Set<String> expectedItemFields = new HashSet<>(Arrays.asList(
				"title", "amount", "currency", "period", "icon"));
		assertEquals("Cada item de incomes debe respetar los campos del contrato",
				expectedItemFields, fieldNamesOf(providerJson.get("incomes").get(0)));
	}

	/**
	 * TC-07 — Inyección de fallo: proveedor falla (Account Service detenido).
	 * Detiene el contenedor real de Account Service antes de enviar GET /accounts/demo al Gateway.
	 * Captura código HTTP, cuerpo, duración y evidencia en los logs del Gateway.
	 */
	@TestCaseId("TC-07")
	@Test
	public void tc07_shouldReportProviderFailureWhenAccountServiceIsStopped() throws Exception {
		try {
			env.stopAccountService();
			assertFalse("El contenedor de Account Service debe estar detenido antes de enviar la solicitud",
					env.isAccountServiceRunning());

			HttpResponse response = env.sendToGateway("GET", "/accounts/demo", null, 30_000);
			String gatewayLogs = waitForLogContaining(env::getGatewayLogs, response.traceId, 5_000);

			System.out.printf("[TC-07] Provider stopped -> status=%d duration=%dms traceId=%s body=%s%n",
					response.statusCode, response.durationMs, response.traceId, response.body);
			System.out.println("[TC-07] Gateway log evidence for traceId " + response.traceId + ":\n"
					+ extractMatchingLines(gatewayLogs, response.traceId));

			// 1. La solicitud no debe devolver datos de la cuenta
			assertTrue("Gateway debe retornar error 5xx cuando Account Service está detenido (observado: "
					+ response.statusCode + ")", response.statusCode >= 500);
			assertFalse("La respuesta de error no debe contener datos de la cuenta demo",
					response.body.contains("\"demo note\"") || response.body.contains("\"Salary\""));

			// 2. El fallo debe detectarse dentro del tiempo límite configurado en Gateway (~20 s)
			assertTrue("El Gateway debe reportar el fallo dentro del timeout configurado (duración: "
					+ response.durationMs + "ms)", response.durationMs < 25_000L);

			// 3. Evidencia en los logs del Gateway (error de enrutamiento/conexión)
			assertTrue("Gateway debe registrar el traceId del fallo en sus logs",
					gatewayLogs.contains(response.traceId));
		} finally {
			// Restaurar el contenedor para mantener aislamiento con las pruebas posteriores
			env.ensureAccountServiceRunning();
		}
	}

	/**
	 * TC-08 — Inyección de fallo: proveedor no responde (demora > 20 s).
	 * Inyecta una latencia controlada de 25 000 ms en el conector (Toxiproxy) superior al límite
	 * configurado de 20 000 ms en Gateway (gateway.yml) y verifica que Gateway aplica el timeout.
	 */
	@TestCaseId("TC-08")
	@Test
	public void tc08_shouldApplyGatewayTimeoutWhenAccountServiceExceeds20Seconds() throws Exception {
		Latency latencyToxic = null;
		try {
			latencyToxic = env.getGatewayToAccountProxy()
					.toxics()
					.latency("tc08-timeout-delay", ToxicDirection.DOWNSTREAM, 25_000L);

			HttpResponse response = env.sendToGateway("GET", "/accounts/demo", null, 45_000);
			String gatewayLogs = waitForLogContaining(env::getGatewayLogs, response.traceId, 5_000);
			String providerLogs = waitForLogContaining(env::getAccountServiceLogs, response.traceId, 5_000);

			System.out.printf("[TC-08] Latency 25000ms -> status=%d duration=%dms traceId=%s body=%s%n",
					response.statusCode, response.durationMs, response.traceId, response.body);
			System.out.println("[TC-08] Gateway log evidence for traceId " + response.traceId + ":\n"
					+ extractMatchingLines(gatewayLogs, response.traceId));

			// 1. Gateway corta la espera por timeout sin devolver datos de la cuenta
			assertTrue("Gateway debe responder error 5xx al exceder timeout (observado: " + response.statusCode + ")",
					response.statusCode >= 500);
			assertFalse("No deben entregarse datos de cuenta tras timeout",
					response.body.contains("\"demo note\"") || response.body.contains("\"Salary\""));

			// 2. Confirmar el límite efectivo de timeout (gateway.yml configura 20 000 ms)
			assertTrue("La espera debe acercarse al timeout efectivo de ~20s y cortar antes de los 25s inyectados (observado: "
							+ response.durationMs + "ms)",
					response.durationMs >= 18_000L && response.durationMs < 24_500L);

			// 3. Oráculo en ambos lados: Gateway registró timeout y Account Service sí recibió la solicitud demorada
			assertTrue("Gateway debe registrar el traceId del timeout en sus logs",
					gatewayLogs.contains(response.traceId));
			assertTrue("Account Service debe mostrar en logs que recibió la petición cuya respuesta fue retenida en el conector",
					containsLineWithAll(providerLogs, response.traceId, "GET", "/accounts/demo"));
		} finally {
			if (latencyToxic != null) {
				latencyToxic.remove();
			}
			env.restoreConnectorLink();
		}
	}

	/**
	 * TC-09 — Inyección de fallo: conexión interrumpida entre Gateway y Account Service.
	 * Deshabilita el enlace TCP en el conector (Toxiproxy) y verifica que el Gateway informe un fallo
	 * de conexión mientras del lado de Account Service NO se registra ninguna solicitud completada.
	 */
	@TestCaseId("TC-09")
	@Test
	public void tc09_shouldReportConnectionErrorAndNotReachProviderWhenLinkIsCut() throws Exception {
		try {
			env.getGatewayToAccountProxy().disable();
			assertFalse("El enlace del conector debe estar deshabilitado antes de enviar la solicitud",
					env.getGatewayToAccountProxy().isEnabled());

			HttpResponse response = env.sendToGateway("GET", "/accounts/demo", null, 30_000);
			String gatewayLogs = waitForLogContaining(env::getGatewayLogs, response.traceId, 5_000);
			// Pausa breve para asegurar que cualquier log eventual en Account Service hubiera sido escrito
			Thread.sleep(500);
			String providerLogs = env.getAccountServiceLogs();

			System.out.printf("[TC-09] Link cut -> status=%d duration=%dms traceId=%s body=%s%n",
					response.statusCode, response.durationMs, response.traceId, response.body);
			System.out.println("[TC-09] Gateway log evidence for traceId " + response.traceId + ":\n"
					+ extractMatchingLines(gatewayLogs, response.traceId));
			System.out.printf("[TC-09] Provider received traceId %s? %s%n",
					response.traceId, providerLogs.contains(response.traceId));

			// 1. Oráculo lado consumidor (Gateway)
			assertTrue("Gateway debe informar fallo 5xx al cortarse la conexión (observado: " + response.statusCode + ")",
					response.statusCode >= 500);
			assertFalse("No deben devolverse datos de cuenta durante la interrupción de red",
					response.body.contains("\"demo note\"") || response.body.contains("\"Salary\""));
			assertTrue("Gateway debe registrar el fallo en sus logs para traceId " + response.traceId,
					gatewayLogs.contains(response.traceId));

			// 2. Oráculo lado proveedor (Account Service): NO debe haber recibido la solicitud
			assertFalse("Account Service NO debe registrar ni completar la solicitud durante el corte de red",
					providerLogs.contains(response.traceId));
		} finally {
			env.restoreConnectorLink();
		}
	}

	private static String findConfigProperty(JsonNode configResponse, String propertyName) {
		JsonNode sources = configResponse.get("propertySources");
		if (sources != null && sources.isArray()) {
			for (JsonNode ps : sources) {
				JsonNode source = ps.get("source");
				if (source != null && source.has(propertyName)) {
					return source.get(propertyName).asText();
				}
			}
		}
		return null;
	}

	private static Set<String> fieldNamesOf(JsonNode node) {
		Set<String> names = new HashSet<>();
		Iterator<String> it = node.fieldNames();
		while (it.hasNext()) {
			names.add(it.next());
		}
		return names;
	}

	private static String makeString(String prefix, int exactLength) {
		StringBuilder sb = new StringBuilder(prefix);
		char next = 'a';
		while (sb.length() < exactLength) {
			sb.append(next);
			next = (next == 'z') ? 'a' : (char) (next + 1);
		}
		String result = sb.substring(0, exactLength);
		assertEquals(exactLength, result.length());
		return result;
	}

	private static final class UserBoundaryCase {
		final String label;
		final String username;
		final String password;
		final boolean expectedValid;

		UserBoundaryCase(String label, String username, String password, boolean expectedValid) {
			this.label = label;
			this.username = username;
			this.password = password;
			this.expectedValid = expectedValid;
		}
	}

	private static String waitForLogContaining(java.util.function.Supplier<String> logSupplier,
											   String token, long timeoutMs) throws InterruptedException {
		long deadline = System.currentTimeMillis() + timeoutMs;
		String logs = logSupplier.get();
		while (!logs.contains(token) && System.currentTimeMillis() < deadline) {
			Thread.sleep(250);
			logs = logSupplier.get();
		}
		return logs;
	}

	private static boolean containsLineWithAll(String logs, String... tokens) {
		for (String line : logs.split("\\r?\\n")) {
			boolean match = true;
			for (String token : tokens) {
				if (!line.contains(token)) {
					match = false;
					break;
				}
			}
			if (match) {
				return true;
			}
		}
		return false;
	}

	private static String extractMatchingLines(String logs, String token) {
		StringBuilder sb = new StringBuilder();
		for (String line : logs.split("\\r?\\n")) {
			if (line.contains(token)) {
				sb.append("  ").append(line).append(System.lineSeparator());
			}
		}
		return sb.toString();
	}
}
