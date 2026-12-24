import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

final class Smoke {
	private static final String VERSION = "0.1.0";
	private static final Pattern LISTENER = Pattern.compile("Tomcat started on port (\\d+)");
	private static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(8);
	private static final Path SPRING_JAR = Path.of("resilient-examples", "target",
			"resilient-examples-" + VERSION + "-boot.jar");

	public static void main(String[] args) throws Exception {
		if (args.length != 0) {
			throw new IllegalArgumentException("The smoke runner takes no arguments");
		}

		Files.createDirectories(Path.of("test-reports"));
		Path reports = Files.createTempDirectory(Path.of("test-reports"), "smoke-");
		System.out.println("Smoke logs in " + reports);
		require(Files.isRegularFile(SPRING_JAR), "Run the Maven verify build before smoke");

		Path core = Path.of("resilient-core", "target", "resilient-core-" + VERSION + ".jar");
		Path examples = Path.of("resilient-examples", "target", "resilient-examples-" + VERSION + ".jar");
		Process console = javaProcess("-cp", core + File.pathSeparator + examples,
				"com.example.resilient.examples.ConsoleDemo").inheritIO().start();

		try {
			require(console.waitFor(15, TimeUnit.SECONDS) && console.exitValue() == 0, "Console demo failed");
		} finally {
			stopIfRunning(console);
		}

		try (HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build()) {
			int reusablePort = exercise(client, reports.resolve("spring-first.log"), 0, false);
			exercise(client, reports.resolve("spring-restart.log"), reusablePort, true);
		}

		System.out.println("PASS Spring HTTP, readiness, metrics, graceful shutdown and same-port restart");
	}

	private static int exercise(HttpClient client, Path log, int requestedPort, boolean restart) throws Exception {
		Process process = javaProcess("-jar", SPRING_JAR.toString(), "--server.address=127.0.0.1",
				"--server.port=" + requestedPort, "--spring.main.banner-mode=off",
				"--management.endpoints.web.exposure.include=health,metrics,shutdown",
				"--management.endpoint.shutdown.access=unrestricted")
				.redirectErrorStream(true).redirectOutput(log.toFile()).start();

		try {
			int port = awaitPort(process, log);
			String base = "http://127.0.0.1:" + port;
			awaitReadiness(client, base);

			if (restart) {
				check(request(client, base, "/demo/call", false), 200, "\"outcome\":\"healthy\"", "\"attempts\":1");
			} else {
				check(request(client, base, "/demo/upstream?failures=2", true), 200, "\"failures\":2");
				check(request(client, base, "/demo/call", false), 200, "\"outcome\":\"healthy\"", "\"attempts\":3");
				check(request(client, base, "/demo/upstream?failures=9", true), 200, "\"failures\":9");
				check(request(client, base, "/demo/call", false), 503, "\"circuit\":\"OPEN\"");
				check(request(client, base, "/demo/call", false), 503, "\"outcome\":\"CircuitOpenException\"",
						"\"attempts\":0");
				check(request(client, base, "/demo/upstream?failures=0", true), 200, "\"failures\":0");
				awaitRecovery(client, base);
				check(request(client, base, "/actuator/metrics/resilient.circuit.transitions", false), 200,
						"\"value\":3.0");
				check(request(client, base, "/demo/upstream?failures=-1", true), 400);
			}

			check(request(client, base, "/actuator/shutdown", true), 200);
			require(process.waitFor(12, TimeUnit.SECONDS) && process.exitValue() == 0,
					"Spring process failed to exit gracefully. See " + log);

			String output = Files.readString(log);
			require(output.contains("Graceful shutdown complete"), "Missing graceful stop in " + log);
			require(!output.contains(" ERROR ") && !output.contains("\tat com.example.resilient"),
					"Unexpected application error in " + log);
			return port;
		} finally {
			stopIfRunning(process);
		}
	}

	private static int awaitPort(Process process, Path log) throws Exception {
		long deadline = System.nanoTime() + Duration.ofSeconds(35).toNanos();

		while (process.isAlive() && System.nanoTime() < deadline) {
			if (Files.exists(log)) {
				var match = LISTENER.matcher(Files.readString(log));
				if (match.find()) {
					return Integer.parseInt(match.group(1));
				}
			}
			Thread.sleep(Duration.ofMillis(100));
		}

		throw new IllegalStateException("Example failed to start. See " + log);
	}

	private static void awaitReadiness(HttpClient client, String base) throws Exception {
		long deadline = System.nanoTime() + Duration.ofSeconds(8).toNanos();

		while (System.nanoTime() < deadline) {
			try {
				var response = request(client, base, "/actuator/health/readiness", false);
				if (response.statusCode() == 200 && response.body().contains("\"status\":\"UP\"")) {
					return;
				}
			} catch (IOException ignored) {
				// The HTTP listener can appear before the readiness endpoint starts accepting requests
			}
			Thread.sleep(Duration.ofMillis(100));
		}

		throw new IllegalStateException("Readiness did not reach UP");
	}

	private static void awaitRecovery(HttpClient client, String base) throws Exception {
		long deadline = System.nanoTime() + Duration.ofSeconds(6).toNanos();
		while (System.nanoTime() < deadline) {
			var response = request(client, base, "/demo/call", false);
			if (response.statusCode() == 200) {
				check(response, 200, "\"outcome\":\"healthy\"", "\"circuit\":\"CLOSED\"");
				return;
			}
			require(response.statusCode() == 503, "Unexpected response waiting for probe: " + response.body());
			Thread.sleep(Duration.ofMillis(100));
		}
		throw new IllegalStateException("Circuit did not recover");
	}

	private static HttpResponse<String> request(HttpClient client, String base, String route, boolean post)
			throws Exception {
		HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(base + route)).timeout(REQUEST_TIMEOUT);
		if (post) {
			request.POST(HttpRequest.BodyPublishers.noBody());
		}
		return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
	}

	private static void check(HttpResponse<String> response, int status, String... bodyParts) {
		System.out.println(response.request().method() + " " + response.uri().getPath() + " "
				+ response.statusCode() + " " + response.body());
		require(status == response.statusCode(), "Unexpected HTTP status " + response.statusCode());
		for (String part : bodyParts) {
			require(response.body().contains(part), "Expected response to contain " + part);
		}
	}

	private static ProcessBuilder javaProcess(String... arguments) {
		Path bin = Path.of(System.getProperty("java.home"), "bin");
		Path windows = bin.resolve("java.exe");
		Path launcher = Files.isRegularFile(windows) ? windows : bin.resolve("java");
		List<String> command = new ArrayList<>();
		command.add(launcher.toString());
		command.addAll(Arrays.asList(arguments));
		return new ProcessBuilder(command);
	}

	private static void stopIfRunning(Process process) throws InterruptedException {
		if (process.isAlive()) {
			process.destroy();
			if (!process.waitFor(5, TimeUnit.SECONDS)) {
				process.destroyForcibly();
				process.waitFor(5, TimeUnit.SECONDS);
			}
		}
	}

	private static void require(boolean condition, String message) {
		if (!condition) {
			throw new IllegalStateException(message);
		}
	}
}
