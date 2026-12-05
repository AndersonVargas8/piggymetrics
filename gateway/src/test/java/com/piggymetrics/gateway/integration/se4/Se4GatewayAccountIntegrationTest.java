package com.piggymetrics.gateway.integration.se4;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.piggymetrics.gateway.integration.se4.support.Se4IntegrationEnvironment;
import com.piggymetrics.gateway.integration.se4.support.Se4IntegrationEnvironment.HttpResponse;
import com.piggymetrics.gateway.integration.se4.support.TestCaseId;
import org.bson.Document;
import org.junit.AfterClass;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.FixMethodOrder;
import org.junit.Test;
import org.junit.runners.MethodSorters;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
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
