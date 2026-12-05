package com.piggymetrics.gateway.integration.se4.support;

import org.junit.runner.Description;
import org.junit.runner.Result;
import org.junit.runner.notification.Failure;
import org.junit.runner.notification.RunListener;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardOpenOption;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/**
 * Listener de JUnit que imprime un veredicto (PASS / FAIL / SKIP) por cada caso de prueba de SE-4
 * etiquetado con {@link TestCaseId} y lo registra en {@code target/se4-integration-verdicts.txt}.
 */
public class Se4VerdictListener extends RunListener {

	private static final Path OUTPUT = Paths.get(
			System.getProperty("se4.verdicts.file", "target/se4-integration-verdicts.txt"));

	private final Map<Description, String> outcome = Collections.synchronizedMap(new HashMap<>());

	@Override
	public void testRunStarted(Description description) throws Exception {
		Files.createDirectories(OUTPUT.getParent());
		Files.deleteIfExists(OUTPUT);
	}

	@Override
	public void testFailure(Failure failure) {
		outcome.put(failure.getDescription(), "FAIL");
	}

	@Override
	public void testAssumptionFailure(Failure failure) {
		outcome.put(failure.getDescription(), "SKIP");
	}

	@Override
	public void testIgnored(Description description) {
		record(description, "SKIP");
	}

	@Override
	public void testFinished(Description description) {
		record(description, outcome.getOrDefault(description, "PASS"));
	}

	@Override
	public void testRunFinished(Result result) {
		String summary = String.format("[VEREDICTO-SE4] total=%d aprobadas=%d fallidas=%d ignoradas=%d",
				result.getRunCount(),
				result.getRunCount() - result.getFailureCount() - result.getIgnoreCount(),
				result.getFailureCount(),
				result.getIgnoreCount());
		System.out.println(summary);
		appendLine(summary);
	}

	private void record(Description description, String verdict) {
		if (description.getMethodName() == null) {
			return;
		}
		TestCaseId id = description.getAnnotation(TestCaseId.class);
		String testClass = description.getTestClass() != null
				? description.getTestClass().getSimpleName()
				: description.getClassName();
		String line = String.format("%-4s  %-6s  %s.%s",
				verdict,
				id != null ? id.value() : "-",
				testClass,
				description.getMethodName());
		System.out.println("[VEREDICTO-SE4] " + line);
		appendLine(line);
	}

	private void appendLine(String line) {
		try {
			Files.createDirectories(OUTPUT.getParent());
			Files.write(OUTPUT, (line + System.lineSeparator()).getBytes(StandardCharsets.UTF_8),
					StandardOpenOption.CREATE, StandardOpenOption.APPEND);
		} catch (IOException e) {
			System.err.println("No se pudo escribir " + OUTPUT + ": " + e.getMessage());
		}
	}
}
