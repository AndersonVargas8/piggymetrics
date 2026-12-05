package com.piggymetrics.gateway.integration.se4.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mongodb.MongoClient;
import com.mongodb.MongoCredential;
import com.mongodb.ServerAddress;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import eu.rekawek.toxiproxy.Proxy;
import eu.rekawek.toxiproxy.ToxiproxyClient;
import eu.rekawek.toxiproxy.model.Toxic;
import org.bson.Document;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.Network;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.utility.DockerImageName;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Entorno efímero de integración para la Subestructura 4 (SE-4: API Gateway <-> Account Service).
 *
 * <p>Componentes REALES dentro de SE-4 (sin puertos quemados en el host):
 * <ul>
 *   <li>{@code gateway} (Spring Cloud Zuul + Ribbon)</li>
 *   <li>{@code account-service} (Spring Boot + Spring MVC + Bean Validation)</li>
 *   <li>Soporte real del conector: {@code config} (Spring Cloud Config) y {@code registry} (Eureka)</li>
 *   <li>Proxy TCP transparente en el conector: {@code connector-proxy} (Toxiproxy) para inyectar
 *       latencia (TC-08) y cortes de red controlados (TC-09)</li>
 * </ul>
 *
 * <p>Dependencias externas a SE-4 (fuera de la subestructura):
 * <ul>
 *   <li>{@code auth-service}: Stub HTTP controlado con WireMock (registra llamadas a {@code /uaa/users})</li>
 *   <li>{@code account-mongodb}: Instancia efímera de MongoDB limpiada y sembrada antes de cada test</li>
 * </ul>
 */
public class Se4IntegrationEnvironment {

	private static final String PASSWORD = "se4-ephemeral-password";
	private static final int TOXIPROXY_CONTROL_PORT = 8474;
	private static final int TOXIPROXY_ACCOUNT_PORT = 8666;
	private static final int GATEWAY_PORT = 4000;
	private static final int ACCOUNT_PORT = 6000;
	private static final int EUREKA_PORT = 8761;
	private static final int AUTH_PORT = 5000;
	private static final int MONGO_PORT = 27017;

	private static final ObjectMapper MAPPER = new ObjectMapper();

	private Network network;
	private GenericContainer<?> configServer;
	private GenericContainer<?> registry;
	private GenericContainer<?> accountMongo;
	private GenericContainer<?> authStub;
	private GenericContainer<?> toxiproxy;
	private GenericContainer<?> accountService;
	private GenericContainer<?> gateway;

	private ToxiproxyClient toxiproxyClient;
	private Proxy gatewayToAccountProxy;
	private String toxiproxyIp;
	private MongoClient mongoClient;

	public void start() throws Exception {
		network = Network.newNetwork();

		// 1. Config Server (requerido por fail-fast: true en bootstrap.yml de gateway y account-service)
		// Soporta opcionalmente -Dse4.defect=D1|D2|D3 únicamente para los experimentos de detección de defectos (Sección 3.5).
		String injectedDefect = System.getProperty("se4.defect", "").trim().toUpperCase();
		configServer = new GenericContainer<>(DockerImageName.parse("sqshq/piggymetrics-config:latest"))
				.withNetwork(network)
				.withNetworkAliases("config")
				.withExposedPorts(8888)
				.withEnv("CONFIG_SERVICE_PASSWORD", PASSWORD)
				.waitingFor(Wait.forHttp("/actuator/health")
						.forPort(8888)
						.forStatusCode(200)
						.withStartupTimeout(Duration.ofSeconds(120)));
		applyConfigDefectIfRequested(configServer, injectedDefect);
		configServer.start();

		// 2. Eureka Registry (parte real del conector Zuul/Ribbon -> account-service)
		registry = new GenericContainer<>(DockerImageName.parse("sqshq/piggymetrics-registry:latest"))
				.withNetwork(network)
				.withNetworkAliases("registry")
				.withExposedPorts(EUREKA_PORT)
				.withEnv("CONFIG_SERVICE_PASSWORD", PASSWORD)
				.waitingFor(Wait.forHttp("/eureka/apps")
						.forPort(EUREKA_PORT)
						.forStatusCode(200)
						.withStartupTimeout(Duration.ofSeconds(120)));
		registry.start();

		// 3. MongoDB efímero (externo a SE-4, controlado para sembrar y verificar aislamiento de datos)
		accountMongo = new GenericContainer<>(DockerImageName.parse("sqshq/piggymetrics-mongodb:latest"))
				.withNetwork(network)
				.withNetworkAliases("account-mongodb")
				.withExposedPorts(MONGO_PORT)
				.withEnv("MONGODB_PASSWORD", PASSWORD)
				.waitingFor(Wait.forLogMessage(".*waiting for connections on port 27017.*", 2)
						.withStartupTimeout(Duration.ofSeconds(120)));
		accountMongo.start();

		// 4. Auth Service Stub con WireMock (externo a SE-4)
		authStub = new GenericContainer<>(DockerImageName.parse("wiremock/wiremock:2.35.0-alpine"))
				.withNetwork(network)
				.withNetworkAliases("auth-service")
				.withExposedPorts(AUTH_PORT)
				.withCommand("--port", String.valueOf(AUTH_PORT), "--verbose")
				.waitingFor(Wait.forHttp("/__admin/mappings")
						.forPort(AUTH_PORT)
						.forStatusCode(200)
						.withStartupTimeout(Duration.ofSeconds(60)));
		authStub.start();

		// 5. Proxy TCP transparente en el conector Gateway -> Account Service (Toxiproxy)
		toxiproxy = new GenericContainer<>(DockerImageName.parse("ghcr.io/shopify/toxiproxy:2.5.0"))
				.withNetwork(network)
				.withNetworkAliases("connector-proxy")
				.withExposedPorts(TOXIPROXY_CONTROL_PORT, TOXIPROXY_ACCOUNT_PORT)
				.waitingFor(Wait.forHttp("/version")
						.forPort(TOXIPROXY_CONTROL_PORT)
						.forStatusCode(200)
						.withStartupTimeout(Duration.ofSeconds(60)));
		toxiproxy.start();

		toxiproxyIp = toxiproxy.getContainerInfo()
				.getNetworkSettings()
				.getNetworks()
				.values()
				.iterator()
				.next()
				.getIpAddress();

		toxiproxyClient = new ToxiproxyClient(toxiproxy.getHost(), toxiproxy.getMappedPort(TOXIPROXY_CONTROL_PORT));
		gatewayToAccountProxy = toxiproxyClient.createProxy(
				"gateway-to-account",
				"0.0.0.0:" + TOXIPROXY_ACCOUNT_PORT,
				"account-service:" + ACCOUNT_PORT
		);

		// Conectar MongoClient efímero (espera breve a que el usuario 'user' quede activo tras --auth)
		connectMongoWithRetry();
		seedDemoAccount();
		resetAuthStub();

		// 6. Account Service REAL (registrado en Eureka apuntando al conector-proxy para observar/inyectar fallos)
		accountService = createAccountServiceContainer();
		accountService.start();

		// 7. API Gateway REAL (Zuul + Ribbon)
		String gatewaySpringJson = "{"
				+ "\"eureka\":{\"client\":{\"registry-fetch-interval-seconds\":2}},"
				+ "\"account-service\":{\"ribbon\":{\"ServerListRefreshInterval\":2000}},"
				+ "\"logging\":{\"level\":{"
				+ "\"org.springframework.cloud.netflix.zuul\":\"DEBUG\","
				+ "\"com.netflix.zuul\":\"DEBUG\","
				+ "\"org.springframework.cloud.netflix.ribbon\":\"DEBUG\""
				+ "}}}";

		gateway = new GenericContainer<>(DockerImageName.parse("sqshq/piggymetrics-gateway:latest"))
				.withNetwork(network)
				.withNetworkAliases("gateway")
				.withExposedPorts(GATEWAY_PORT)
				.withEnv("CONFIG_SERVICE_PASSWORD", PASSWORD)
				.withEnv("SPRING_APPLICATION_JSON", gatewaySpringJson)
				.waitingFor(Wait.forLogMessage(".*Started GatewayApplication.*", 1)
						.withStartupTimeout(Duration.ofSeconds(120)));
		gateway.start();

		// Si se inyectó el defecto D1 (stripPrefix=true), /accounts/demo fallará por diseño: solo esperamos registro en Eureka
		if ("D1".equals(injectedDefect)) {
			waitUntilAccountServiceRegisteredInEureka();
		} else {
			waitUntilAccountServiceRoutableViaGateway();
		}
	}

	private void applyConfigDefectIfRequested(GenericContainer<?> cfg, String defectId) {
		if (defectId.isEmpty() || "NONE".equals(defectId)) {
			return;
		}
		String mutatedGatewayYml;
		if ("D1".equals(defectId)) {
			// Defecto D1: Zuul recorta el prefijo /accounts al reenviar hacia account-service (stripPrefix: true)
			mutatedGatewayYml = baseGatewayYml(20000, 20000, true, "");
		} else if ("D2".equals(defectId)) {
			// Defecto D2: Timeout de lectura reducido de 20 000 ms a 5 000 ms solo del lado Gateway (Ribbon/Hystrix)
			mutatedGatewayYml = baseGatewayYml(5000, 5000, false, "");
		} else if ("D3".equals(defectId)) {
			// Defecto D3: Zuul bloquea cabeceras sensibles (Authorization, Cookie, Set-Cookie) en /accounts/**
			mutatedGatewayYml = baseGatewayYml(20000, 20000, false, "Cookie,Set-Cookie,Authorization");
		} else {
			throw new IllegalArgumentException("Defecto no soportado para se4.defect: " + defectId);
		}
		System.out.println("[ADEQUACY-DEFECT] Inyectando defecto de interacción " + defectId + " en config-server (gateway.yml)");
		cfg.withCopyToContainer(Transferable.of(mutatedGatewayYml.getBytes(StandardCharsets.UTF_8)), "/defect-config/gateway.yml");
		// En Spring Cloud Config (perfil native), las ubicaciones posteriores tienen mayor precedencia
		cfg.withCommand("java", "-Xmx200m", "-jar", "/app/config.jar",
				"--spring.cloud.config.server.native.search-locations=classpath:/shared,file:/defect-config/");
	}

	private static String baseGatewayYml(int hystrixTimeoutMs, int ribbonReadTimeoutMs, boolean stripPrefix, String sensitiveHeaders) {
		return "hystrix:\n"
				+ "  command:\n"
				+ "    default:\n"
				+ "      execution:\n"
				+ "        isolation:\n"
				+ "          thread:\n"
				+ "            timeoutInMilliseconds: " + hystrixTimeoutMs + "\n\n"
				+ "ribbon:\n"
				+ "  ReadTimeout: " + ribbonReadTimeoutMs + "\n"
				+ "  ConnectTimeout: 20000\n\n"
				+ "zuul:\n"
				+ "  ignoredServices: '*'\n"
				+ "  host:\n"
				+ "    connect-timeout-millis: 20000\n"
				+ "    socket-timeout-millis: " + ribbonReadTimeoutMs + "\n"
				+ "  routes:\n"
				+ "    auth-service:\n"
				+ "      path: /uaa/**\n"
				+ "      url: http://auth-service:5000\n"
				+ "      stripPrefix: false\n"
				+ "      sensitiveHeaders:\n"
				+ "    account-service:\n"
				+ "      path: /accounts/**\n"
				+ "      serviceId: account-service\n"
				+ "      stripPrefix: " + stripPrefix + "\n"
				+ "      sensitiveHeaders: " + sensitiveHeaders + "\n"
				+ "    statistics-service:\n"
				+ "      path: /statistics/**\n"
				+ "      serviceId: statistics-service\n"
				+ "      stripPrefix: false\n"
				+ "      sensitiveHeaders:\n"
				+ "    notification-service:\n"
				+ "      path: /notifications/**\n"
				+ "      serviceId: notification-service\n"
				+ "      stripPrefix: false\n"
				+ "      sensitiveHeaders:\n\n"
				+ "server:\n"
				+ "  port: 4000\n";
	}

	private void waitUntilAccountServiceRegisteredInEureka() throws Exception {
		long deadline = System.currentTimeMillis() + 90_000L;
		while (System.currentTimeMillis() < deadline) {
			try {
				HttpResponse eurekaResp = sendHttp("GET", getEurekaBaseUrl() + "/eureka/apps/ACCOUNT-SERVICE", null, null, 5_000);
				if (eurekaResp.statusCode == 200 && eurekaResp.body.contains("UP")) {
					Thread.sleep(5_000); // Dar tiempo a Ribbon en Gateway para refrescar el registro
					return;
				}
			} catch (Exception ignored) {
			}
			Thread.sleep(2000);
		}
		throw new IllegalStateException("ACCOUNT-SERVICE no apareció UP en Eureka");
	}

	private GenericContainer<?> createAccountServiceContainer() {
		String accountSpringJson = "{"
				+ "\"auth-service\":{\"ribbon\":{"
				+ "\"NIWSServerListClassName\":\"com.netflix.loadbalancer.ConfigurationBasedServerList\","
				+ "\"listOfServers\":\"auth-service:" + AUTH_PORT + "\""
				+ "}},"
				+ "\"eureka\":{\"instance\":{"
				+ "\"ip-address\":\"" + toxiproxyIp + "\","
				+ "\"non-secure-port\":" + TOXIPROXY_ACCOUNT_PORT + ","
				+ "\"lease-renewal-interval-in-seconds\":2,"
				+ "\"lease-expiration-duration-in-seconds\":5"
				+ "}},"
				+ "\"logging\":{\"level\":{"
				+ "\"org.springframework.web.servlet.DispatcherServlet\":\"DEBUG\","
				+ "\"com.piggymetrics\":\"DEBUG\""
				+ "}}}";

		return new GenericContainer<>(DockerImageName.parse("sqshq/piggymetrics-account-service:latest"))
				.withNetwork(network)
				.withNetworkAliases("account-service")
				.withExposedPorts(ACCOUNT_PORT)
				.withEnv("CONFIG_SERVICE_PASSWORD", PASSWORD)
				.withEnv("ACCOUNT_SERVICE_PASSWORD", PASSWORD)
				.withEnv("MONGODB_PASSWORD", PASSWORD)
				.withEnv("SPRING_APPLICATION_JSON", accountSpringJson)
				.waitingFor(Wait.forLogMessage(".*Started AccountApplication.*", 1)
						.withStartupTimeout(Duration.ofSeconds(120)));
	}

	private void connectMongoWithRetry() throws Exception {
		MongoCredential credential = MongoCredential.createCredential("user", "piggymetrics", PASSWORD.toCharArray());
		ServerAddress address = new ServerAddress(accountMongo.getHost(), accountMongo.getMappedPort(MONGO_PORT));
		long deadline = System.currentTimeMillis() + 30_000L;
		Exception last = null;
		while (System.currentTimeMillis() < deadline) {
			try {
				MongoClient client = new MongoClient(address, Collections.singletonList(credential));
				client.getDatabase("piggymetrics").runCommand(new Document("ping", 1));
				this.mongoClient = client;
				return;
			} catch (Exception e) {
				last = e;
				Thread.sleep(1000);
			}
		}
		throw new IllegalStateException("No fue posible autenticarse en account-mongodb efímero", last);
	}

	public void waitUntilAccountServiceRoutableViaGateway() throws Exception {
		long deadline = System.currentTimeMillis() + 90_000L;
		HttpResponse lastResp = null;
		while (System.currentTimeMillis() < deadline) {
			try {
				HttpResponse eurekaResp = sendHttp("GET", getEurekaBaseUrl() + "/eureka/apps/ACCOUNT-SERVICE", null, null, 5_000);
				if (eurekaResp.statusCode == 200 && eurekaResp.body.contains("UP")) {
					lastResp = sendToGateway("GET", "/accounts/demo", null, 10_000);
					if (lastResp.statusCode == 200 && lastResp.body.contains("\"demo\"")) {
						return;
					}
				}
			} catch (Exception ignored) {
				// Sigue esperando hasta que Ribbon refresque la lista de servidores de Eureka
			}
			Thread.sleep(2000);
		}
		throw new IllegalStateException("Gateway no logró enrutar /accounts/demo hacia account-service. Última respuesta: "
				+ (lastResp != null ? lastResp.statusCode + " " + lastResp.body : "null"));
	}

	/**
	 * Restaura el entorno limpio antes de cada prueba:
	 * enlace habilitado sin tóxicos, account-service activo, Auth stub reseteado y colección accounts limpia con demo.
	 */
	public void prepareCleanState() throws Exception {
		restoreConnectorLink();
		ensureAccountServiceRunning();
		resetAuthStub();
		resetMongoWithDemoAccount();
	}

	public void restoreConnectorLink() throws Exception {
		if (gatewayToAccountProxy != null) {
			for (Toxic toxic : gatewayToAccountProxy.toxics().getAll()) {
				toxic.remove();
			}
			if (!gatewayToAccountProxy.isEnabled()) {
				gatewayToAccountProxy.enable();
			}
		}
	}

	public void ensureAccountServiceRunning() throws Exception {
		if (accountService == null || !accountService.isRunning()) {
			accountService = createAccountServiceContainer();
			accountService.start();
			waitUntilAccountServiceRoutableViaGateway();
		}
	}

	public void stopAccountService() {
		if (accountService != null && accountService.isRunning()) {
			accountService.stop();
		}
	}

	public boolean isAccountServiceRunning() {
		return accountService != null && accountService.isRunning();
	}

	public Proxy getGatewayToAccountProxy() {
		return gatewayToAccountProxy;
	}

	public void resetMongoWithDemoAccount() {
		MongoDatabase db = mongoClient.getDatabase("piggymetrics");
		db.getCollection("accounts").drop();
		seedDemoAccount();
	}

	private void seedDemoAccount() {
		MongoCollection<Document> accounts = mongoClient.getDatabase("piggymetrics").getCollection("accounts");
		Document demo = new Document("_id", "demo")
				.append("lastSeen", new Date())
				.append("note", "demo note")
				.append("incomes", Collections.singletonList(
						new Document("title", "Salary")
								.append("amount", 42000)
								.append("currency", "USD")
								.append("period", "YEAR")
								.append("icon", "wallet")))
				.append("expenses", Arrays.asList(
						new Document("title", "Rent")
								.append("amount", 1300)
								.append("currency", "USD")
								.append("period", "MONTH")
								.append("icon", "home"),
						new Document("title", "Meal")
								.append("amount", 20)
								.append("currency", "USD")
								.append("period", "DAY")
								.append("icon", "meal")))
				.append("saving", new Document("amount", 5900)
						.append("currency", "USD")
						.append("interest", 3.32)
						.append("deposit", true)
						.append("capitalization", false));
		accounts.replaceOne(new Document("_id", "demo"), demo, new com.mongodb.client.model.UpdateOptions().upsert(true));
	}

	public Document findAccountInMongo(String name) {
		return mongoClient.getDatabase("piggymetrics")
				.getCollection("accounts")
				.find(new Document("_id", name))
				.first();
	}

	public void resetAuthStub() throws Exception {
		String base = getAuthStubBaseUrl();
		sendHttp("POST", base + "/__admin/reset", null, null, 5_000);

		String tokenMapping = "{"
				+ "\"request\":{\"method\":\"POST\",\"urlPath\":\"/uaa/oauth/token\"},"
				+ "\"response\":{\"status\":200,"
				+ "\"headers\":{\"Content-Type\":\"application/json\"},"
				+ "\"body\":\"{\\\"access_token\\\":\\\"se4-stub-token\\\",\\\"token_type\\\":\\\"bearer\\\",\\\"expires_in\\\":3600,\\\"scope\\\":\\\"server\\\"}\"}"
				+ "}";
		HttpResponse r1 = sendHttp("POST", base + "/__admin/mappings", tokenMapping, null, 5_000);
		if (r1.statusCode != 201) {
			throw new IllegalStateException("Error configurando stub /uaa/oauth/token: " + r1.statusCode + " " + r1.body);
		}

		String createUserMapping = "{"
				+ "\"request\":{\"method\":\"POST\",\"urlPath\":\"/uaa/users\"},"
				+ "\"response\":{\"status\":200,\"headers\":{\"Content-Type\":\"application/json\"},\"body\":\"{}\"}"
				+ "}";
		HttpResponse r2 = sendHttp("POST", base + "/__admin/mappings", createUserMapping, null, 5_000);
		if (r2.statusCode != 201) {
			throw new IllegalStateException("Error configurando stub /uaa/users: " + r2.statusCode + " " + r2.body);
		}
	}

	public int countAuthCreateUserRequests() throws Exception {
		String query = "{\"method\":\"POST\",\"urlPath\":\"/uaa/users\"}";
		HttpResponse resp = sendHttp("POST", getAuthStubBaseUrl() + "/__admin/requests/count", query, null, 5_000);
		JsonNode node = MAPPER.readTree(resp.body);
		return node.get("count").asInt();
	}

	public String getGatewayBaseUrl() {
		return "http://" + gateway.getHost() + ":" + gateway.getMappedPort(GATEWAY_PORT);
	}

	public String getAccountServiceDirectBaseUrl() {
		return "http://" + accountService.getHost() + ":" + accountService.getMappedPort(ACCOUNT_PORT);
	}

	public String getEurekaBaseUrl() {
		return "http://" + registry.getHost() + ":" + registry.getMappedPort(EUREKA_PORT);
	}

	public String getAuthStubBaseUrl() {
		return "http://" + authStub.getHost() + ":" + authStub.getMappedPort(AUTH_PORT);
	}

	public String getConfigServerBaseUrl() {
		return "http://" + configServer.getHost() + ":" + configServer.getMappedPort(8888);
	}

	public JsonNode fetchServiceConfig(String appName) throws IOException {
		String urlString = getConfigServerBaseUrl() + "/" + appName + "/default";
		HttpURLConnection conn = (HttpURLConnection) new URL(urlString).openConnection();
		conn.setRequestMethod("GET");
		conn.setConnectTimeout(10_000);
		conn.setReadTimeout(10_000);
		String basic = java.util.Base64.getEncoder()
				.encodeToString(("user:" + PASSWORD).getBytes(StandardCharsets.UTF_8));
		conn.setRequestProperty("Authorization", "Basic " + basic);
		int status = conn.getResponseCode();
		InputStream is = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
		String body = is != null ? readAll(is) : "";
		conn.disconnect();
		if (status != 200) {
			throw new IllegalStateException("Config Server retornó HTTP " + status + " para " + appName + ": " + body);
		}
		return MAPPER.readTree(body);
	}

	public String getGatewayLogs() {
		return gateway != null ? gateway.getLogs() : "";
	}

	public String getAccountServiceLogs() {
		return accountService != null ? accountService.getLogs() : "";
	}

	public String getToxiproxyIp() {
		return toxiproxyIp;
	}

	public int getToxiproxyAccountPort() {
		return TOXIPROXY_ACCOUNT_PORT;
	}

	public HttpResponse sendToGateway(String method, String path, String jsonBody, int readTimeoutMs) throws IOException {
		String traceId = newTraceId();
		return sendHttp(method, getGatewayBaseUrl() + path, jsonBody, traceId, readTimeoutMs);
	}

	public HttpResponse sendDirectToAccountService(String method, String path, String jsonBody, int readTimeoutMs) throws IOException {
		String traceId = newTraceId();
		return sendHttp(method, getAccountServiceDirectBaseUrl() + path, jsonBody, traceId, readTimeoutMs);
	}

	public static String newTraceId() {
		return UUID.randomUUID().toString().replace("-", "").substring(0, 16);
	}

	public static HttpResponse sendHttp(String method, String urlString, String jsonBody, String traceId, int readTimeoutMs) throws IOException {
		long start = System.currentTimeMillis();
		HttpURLConnection conn = (HttpURLConnection) new URL(urlString).openConnection();
		conn.setRequestMethod(method);
		conn.setConnectTimeout(10_000);
		conn.setReadTimeout(readTimeoutMs);
		conn.setRequestProperty("Accept", "application/json");
		if (traceId != null) {
			conn.setRequestProperty("X-B3-TraceId", traceId);
			conn.setRequestProperty("X-B3-SpanId", traceId);
			conn.setRequestProperty("X-B3-Sampled", "1");
		}
		if (jsonBody != null) {
			conn.setDoOutput(true);
			conn.setRequestProperty("Content-Type", "application/json;charset=UTF-8");
			try (OutputStream os = conn.getOutputStream()) {
				os.write(jsonBody.getBytes(StandardCharsets.UTF_8));
			}
		}

		int status = conn.getResponseCode();
		InputStream is = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
		String body = is != null ? readAll(is) : "";
		long duration = System.currentTimeMillis() - start;
		Map<String, List<String>> headers = conn.getHeaderFields();
		String contentType = conn.getContentType();
		conn.disconnect();
		return new HttpResponse(status, contentType, body, duration, traceId, headers);
	}

	private static String readAll(InputStream is) throws IOException {
		ByteArrayOutputStream baos = new ByteArrayOutputStream();
		byte[] buffer = new byte[4096];
		int read;
		while ((read = is.read(buffer)) != -1) {
			baos.write(buffer, 0, read);
		}
		return new String(baos.toByteArray(), StandardCharsets.UTF_8);
	}

	public void stop() {
		if (mongoClient != null) {
			try {
				mongoClient.close();
			} catch (Exception ignored) {
			}
		}
		stopQuietly(gateway);
		stopQuietly(accountService);
		stopQuietly(toxiproxy);
		stopQuietly(authStub);
		stopQuietly(accountMongo);
		stopQuietly(registry);
		stopQuietly(configServer);
		if (network != null) {
			try {
				network.close();
			} catch (Exception ignored) {
			}
		}
	}

	private void stopQuietly(GenericContainer<?> container) {
		if (container != null) {
			try {
				container.stop();
			} catch (Exception ignored) {
			}
		}
	}

	public static class HttpResponse {
		public final int statusCode;
		public final String contentType;
		public final String body;
		public final long durationMs;
		public final String traceId;
		public final Map<String, List<String>> headers;

		public HttpResponse(int statusCode, String contentType, String body, long durationMs,
							String traceId, Map<String, List<String>> headers) {
			this.statusCode = statusCode;
			this.contentType = contentType;
			this.body = body;
			this.durationMs = durationMs;
			this.traceId = traceId;
			this.headers = headers;
		}
	}
}
