package com.piggymetrics.gateway.filter;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import javax.servlet.FilterChain;
import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.IOException;

/**
 * Tactica arquitectonica de seguridad en el borde (Entregable 4 - Escenario SEC-02):
 * Categoria: Resist Attacks -> Limit Exposure / Harden HTTP Edge Responses.
 *
 * <p>Filtro Servlet global que aplica cabeceras HTTP defensivas recomendadas por
 * OWASP ASVS v4.0.3 (Seccion 14.4) tanto a los recursos estaticos del SPA ({@code /}, {@code /js/**})
 * como a todas las rutas API enrutadas por Zuul ({@code /accounts/**}, {@code /uaa/**}, etc.).
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class SecurityHeadersFilter extends OncePerRequestFilter {

	static final String CSP_POLICY =
			"default-src 'self'; "
			+ "script-src 'self'; "
			+ "style-src 'self' 'unsafe-inline'; "
			+ "img-src 'self' data:; "
			+ "font-src 'self'; "
			+ "connect-src 'self' https://api.exchangeratesapi.io; "
			+ "frame-ancestors 'none'";

	@Override
	protected void doFilterInternal(HttpServletRequest request,
									HttpServletResponse response,
									FilterChain filterChain) throws ServletException, IOException {
		response.setHeader("X-Content-Type-Options", "nosniff");
		response.setHeader("X-Frame-Options", "DENY");
		response.setHeader("Referrer-Policy", "strict-origin-when-cross-origin");
		response.setHeader("Content-Security-Policy", CSP_POLICY);
		filterChain.doFilter(request, response);
	}
}
