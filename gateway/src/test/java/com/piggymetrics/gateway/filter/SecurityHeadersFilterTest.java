package com.piggymetrics.gateway.filter;

import org.junit.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class SecurityHeadersFilterTest {

	@Test
	public void shouldAttachDefensiveSecurityHeadersToGatewayResponses() throws Exception {
		SecurityHeadersFilter filter = new SecurityHeadersFilter();
		MockHttpServletRequest request = new MockHttpServletRequest("GET", "/");
		MockHttpServletResponse response = new MockHttpServletResponse();
		MockFilterChain chain = new MockFilterChain();

		filter.doFilter(request, response, chain);

		assertEquals("nosniff", response.getHeader("X-Content-Type-Options"));
		assertEquals("DENY", response.getHeader("X-Frame-Options"));
		assertEquals("strict-origin-when-cross-origin", response.getHeader("Referrer-Policy"));
		String csp = response.getHeader("Content-Security-Policy");
		assertNotNull(csp);
		assertTrue(csp.contains("script-src 'self'"));
		assertTrue(csp.contains("frame-ancestors 'none'"));
	}
}
