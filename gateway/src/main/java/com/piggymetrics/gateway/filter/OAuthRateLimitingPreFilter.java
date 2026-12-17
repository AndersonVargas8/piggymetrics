package com.piggymetrics.gateway.filter;

import com.netflix.zuul.ZuulFilter;
import com.netflix.zuul.context.RequestContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.netflix.zuul.filters.support.FilterConstants;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Tactica arquitectonica de seguridad (Entregable 4 - Escenario SEC-01):
 * Categoria: Resist Attacks -> Limit Access / Throttle (API Gateway Rate Limiter Pre-Filter).
 *
 * <p>Limita la tasa de intentos de autenticacion en {@code POST /uaa/oauth/token} por clave
 * compuesta {@code (IP cliente + username)} dentro de una ventana temporal deslizante/fija
 * (por defecto 5 intentos cada 60 segundos, alineado con OWASP ASVS v4.0.3 Control 2.2.1).
 * Al superar el umbral, corta la peticion en el borde con {@code HTTP 429 Too Many Requests}
 * y cabecera {@code Retry-After} sin reenviar carga de hashing BCrypt hacia {@code auth-service}.
 */
@Component
public class OAuthRateLimitingPreFilter extends ZuulFilter {

	private static final Logger log = LoggerFactory.getLogger(OAuthRateLimitingPreFilter.class);
	private static final String OAUTH_TOKEN_PATH = "/uaa/oauth/token";
	private static final int MAX_TRACKED_BUCKETS = 10_000;

	private final int maxAttempts;
	private final long windowMillis;
	private final Clock clock;
	private final ConcurrentHashMap<String, WindowBucket> buckets = new ConcurrentHashMap<>();

	@Autowired
	public OAuthRateLimitingPreFilter(
			@Value("${security.ratelimit.oauth.max-attempts:5}") int maxAttempts,
			@Value("${security.ratelimit.oauth.window-seconds:60}") long windowSeconds) {
		this(maxAttempts, windowSeconds, Clock.systemUTC());
	}

	OAuthRateLimitingPreFilter(int maxAttempts, long windowSeconds, Clock clock) {
		this.maxAttempts = maxAttempts;
		this.windowMillis = windowSeconds * 1000L;
		this.clock = clock;
	}

	@Override
	public String filterType() {
		return FilterConstants.PRE_TYPE;
	}

	@Override
	public int filterOrder() {
		return FilterConstants.PRE_DECORATION_FILTER_ORDER + 1;
	}

	@Override
	public boolean shouldFilter() {
		RequestContext ctx = RequestContext.getCurrentContext();
		HttpServletRequest request = ctx.getRequest();
		if (request == null) {
			return false;
		}
		String uri = request.getRequestURI();
		return "POST".equalsIgnoreCase(request.getMethod())
				&& uri != null
				&& (uri.equals(OAUTH_TOKEN_PATH) || uri.startsWith(OAUTH_TOKEN_PATH + "/"));
	}

	@Override
	public Object run() {
		RequestContext ctx = RequestContext.getCurrentContext();
		HttpServletRequest request = ctx.getRequest();
		HttpServletResponse response = ctx.getResponse();

		long now = clock.millis();
		evictExpiredIfNeeded(now);

		String key = buildSubjectKey(request);
		WindowBucket bucket = buckets.compute(key, (k, existing) -> {
			if (existing == null || now - existing.windowStartMillis >= windowMillis) {
				return new WindowBucket(now, 1);
			}
			existing.counter.incrementAndGet();
			return existing;
		});

		int currentCount = bucket.counter.get();
		int remaining = Math.max(0, maxAttempts - currentCount);

		if (response != null) {
			response.setHeader("X-RateLimit-Limit", String.valueOf(maxAttempts));
			response.setHeader("X-RateLimit-Remaining", String.valueOf(remaining));
		}

		if (currentCount > maxAttempts) {
			long elapsedMillis = Math.max(0L, now - bucket.windowStartMillis);
			long retryAfterSeconds = Math.max(1L, (windowMillis - elapsedMillis + 999L) / 1000L);

			ctx.setSendZuulResponse(false);
			ctx.setResponseStatusCode(HttpStatus.TOO_MANY_REQUESTS.value());
			if (response != null) {
				response.setHeader("Retry-After", String.valueOf(retryAfterSeconds));
				response.setContentType("application/json;charset=UTF-8");
			}
			ctx.setResponseBody("{\"status\":429,\"error\":\"Too Many Requests\","
					+ "\"message\":\"Rate limit exceeded for OAuth2 token endpoint. Try again later.\"}");
			log.warn("Rate limit exceeded on POST /uaa/oauth/token for key={} (attempt={}/{})",
					key, currentCount, maxAttempts);
		}

		return null;
	}

	private String buildSubjectKey(HttpServletRequest request) {
		String clientIp = extractClientIp(request);
		String username = request.getParameter("username");
		String normalizedUser = (username == null || username.trim().isEmpty())
				? "_anonymous_"
				: username.trim().toLowerCase();
		return clientIp + "|" + normalizedUser;
	}

	private String extractClientIp(HttpServletRequest request) {
		String xff = request.getHeader("X-Forwarded-For");
		if (xff != null && !xff.trim().isEmpty()) {
			int comma = xff.indexOf(',');
			return (comma > 0 ? xff.substring(0, comma) : xff).trim();
		}
		String remote = request.getRemoteAddr();
		return remote != null ? remote : "unknown";
	}

	private void evictExpiredIfNeeded(long now) {
		if (buckets.size() < MAX_TRACKED_BUCKETS) {
			return;
		}
		for (Map.Entry<String, WindowBucket> entry : buckets.entrySet()) {
			if (now - entry.getValue().windowStartMillis >= windowMillis) {
				buckets.remove(entry.getKey(), entry.getValue());
			}
		}
	}

	private static final class WindowBucket {
		final long windowStartMillis;
		final AtomicInteger counter;

		WindowBucket(long windowStartMillis, int initialCount) {
			this.windowStartMillis = windowStartMillis;
			this.counter = new AtomicInteger(initialCount);
		}
	}
}
