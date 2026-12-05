package com.piggymetrics.gateway.integration.se4.support;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Identificador del caso de prueba de integración documentado en el Entregable 2 (p. ej. "TC-02").
 * {@link Se4VerdictListener} lo utiliza para reportar un veredicto explícito por caso.
 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface TestCaseId {
	String value();
}
