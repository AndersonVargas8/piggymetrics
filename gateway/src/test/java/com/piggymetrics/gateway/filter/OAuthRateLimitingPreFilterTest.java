package com.piggymetrics.gateway.filter;

import com.netflix.zuul.context.RequestContext;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class OAuthRateLimitingPreFilterTest {

	@Before
	public void setUp() {
		RequestContext.testSetCurrentContext(new RequestContext());
	}

	@After
	public void tearDown() {
		RequestContext.getCurrentContext().clear();
	}

	@Test
	public void shouldAllowUpToMaxAttemptsAndThrottleSubsequentRequestsWith429() {
		Clock fixedClock = Clock.fixed(Instant.parse("2026-12-16T20:00:00Z"), ZoneOffset.UTC);
		OAuthRateLimitingPreFilter filter = new OAuthRateLimitingPreFilter(5, 60, fixedClock);

		for (int i = 1; i <= 5; i++) {
			RequestContext ctx = preparePostTokenContext("10.0.0.5", "alice");
			assertTrue(filter.shouldFilter());
			filter.run();
			assertTrue("Intento " + i + " debe reenviarse a auth-service", ctx.sendZuulResponse());
		}

		RequestContext blockedCtx = preparePostTokenContext("10.0.0.5", "alice");
		filter.run();

		assertFalse("Intento 6 debe bloquearse en el Gateway", blockedCtx.sendZuulResponse());
		assertEquals(429, blockedCtx.getResponseStatusCode());
		assertNotNull(blockedCtx.getResponse().getHeader("Retry-After"));
		assertTrue(blockedCtx.getResponseBody().contains("Too Many Requests"));
	}

	@Test
	public void shouldNotFilterNonOAuthTokenEndpoints() {
		Clock fixedClock = Clock.fixed(Instant.parse("2026-12-16T20:00:00Z"), ZoneOffset.UTC);
		OAuthRateLimitingPreFilter filter = new OAuthRateLimitingPreFilter(5, 60, fixedClock);

		MockHttpServletRequest req = new MockHttpServletRequest("GET", "/accounts/demo");
		RequestContext ctx = new RequestContext();
		ctx.setRequest(req);
		ctx.setResponse(new MockHttpServletResponse());
		RequestContext.testSetCurrentContext(ctx);

		assertFalse(filter.shouldFilter());
	}

	private RequestContext preparePostTokenContext(String ip, String username) {
		MockHttpServletRequest req = new MockHttpServletRequest("POST", "/uaa/oauth/token");
		req.setRemoteAddr(ip);
		req.setParameter("username", username);
		MockHttpServletResponse resp = new MockHttpServletResponse();

		RequestContext ctx = new RequestContext();
		ctx.setRequest(req);
		ctx.setResponse(resp);
		ctx.setSendZuulResponse(true);
		RequestContext.testSetCurrentContext(ctx);
		return ctx;
	}
}
