package com.example.resilient.examples;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Timeout(25)
class DemoServiceIT {
	private static final JsonMapper JSON = new JsonMapper();
	private static final Duration REQUEST_LIMIT = Duration.ofSeconds(6);

	@Test
	void shouldRetryOpenRejectAndRecoverOverRealHttp() throws Exception {
		try (var app = start(); var client = HttpClient.newHttpClient()) {
			String base = base(app);
			assertEquals("UP", get(client, base + "/actuator/health/readiness").body().path("status").asString());

			assertEquals(200, configure(client, base, 2, DemoUpstream.Mode.STATUS));
			Response recovered = get(client, base + "/demo/call");
			assertEquals(200, recovered.status());
			assertEquals(3, recovered.body().path("attempts").asInt());
			assertEquals("healthy", recovered.body().path("outcome").asString());

			assertEquals(200, configure(client, base, 8, DemoUpstream.Mode.STATUS));
			assertEquals(503, get(client, base + "/demo/call").status());
			assertEquals("OPEN", get(client, base + "/demo/state").body().path("state").asString());
			Response denied = get(client, base + "/demo/call");
			assertEquals("CircuitOpenException", denied.body().path("outcome").asString());
			assertEquals(0, denied.body().path("attempts").asInt());

			assertEquals(200, configure(client, base, 0, DemoUpstream.Mode.STATUS));
			long start = System.nanoTime();
			Response probe = get(client, base + "/demo/call");
			while (probe.status() == 503 && System.nanoTime() - start < Duration.ofSeconds(4).toNanos()) {
				Thread.sleep(Duration.ofMillis(25));
				probe = get(client, base + "/demo/call");
			}
			assertEquals(200, probe.status());
			assertEquals("CLOSED", probe.body().path("circuit").asString());

			Response metric = get(client, base + "/actuator/metrics/resilient.circuit.transitions");
			assertEquals(200, metric.status());
			assertEquals(3, metric.body().path("measurements").get(0).path("value").asInt());
			assertEquals(400, configure(client, base, -1, DemoUpstream.Mode.STATUS));
		}
	}

	@ParameterizedTest
	@EnumSource(value = DemoUpstream.Mode.class, names = {"MALFORMED", "DISCONNECT", "STALL"})
	void shouldRecoverFromMalformedDisconnectedOrSlowDependency(DemoUpstream.Mode mode) throws Exception {
		try (var app = start(); var client = HttpClient.newHttpClient()) {
			String base = base(app);
			assertEquals(200, configure(client, base, 2, mode));
			Response result = get(client, base + "/demo/call");

			assertEquals(200, result.status());
			assertEquals("healthy", result.body().path("outcome").asString());
			assertTrue(result.body().path("attempts").asInt() >= 2);
			assertEquals(3, result.body().path("upstreamRequests").asInt());
		}
	}

	private static ConfigurableApplicationContext start() {
		return SpringApplication.run(DemoApplication.class,
				"--server.address=127.0.0.1", "--server.port=0", "--spring.main.banner-mode=off",
				"--logging.level.root=ERROR");
	}

	private static String base(ConfigurableApplicationContext app) {
		return "http://127.0.0.1:" + app.getEnvironment().getRequiredProperty("local.server.port");
	}

	private static Response get(HttpClient client, String uri) throws Exception {
		var response = client.send(HttpRequest.newBuilder(URI.create(uri)).timeout(REQUEST_LIMIT).GET().build(),
				HttpResponse.BodyHandlers.ofString());
		return new Response(response.statusCode(), JSON.readTree(response.body()));
	}

	private static int configure(HttpClient client, String base, int failures, DemoUpstream.Mode mode) throws Exception {
		var uri = URI.create(base + "/demo/upstream?failures=" + failures + "&mode=" + mode);
		var request = HttpRequest.newBuilder(uri).timeout(REQUEST_LIMIT).POST(HttpRequest.BodyPublishers.noBody()).build();
		return client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
	}

	private record Response(int status, JsonNode body) {
	}
}
