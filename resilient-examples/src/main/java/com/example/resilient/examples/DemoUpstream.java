package com.example.resilient.examples;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

final class DemoUpstream implements AutoCloseable {
	private static final String LOOPBACK = "127.0.0.1";

	private final HttpServer server;
	private final ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
	private final AtomicReference<Plan> plan = new AtomicReference<>(new Plan(0, Mode.STATUS));

	DemoUpstream() throws IOException {
		server = HttpServer.create(new InetSocketAddress(LOOPBACK, 0), 0);
		server.createContext("/value", this::handle);
		server.setExecutor(workers);
		server.start();
	}

	URI endpoint() {
		return URI.create("http://" + LOOPBACK + ":" + server.getAddress().getPort() + "/value");
	}

	int requests() {
		return plan.get().requests().get();
	}

	void configure(int failures, Mode mode) {
		plan.set(new Plan(failures, mode));
	}

	@Override
	public void close() {
		server.stop(0);
		workers.shutdownNow();
	}

	private void handle(HttpExchange exchange) throws IOException {
		try (exchange) {
			Plan current = plan.get();

			if (current.requests().incrementAndGet() <= current.failures()) {
				switch (current.mode()) {
					case STATUS -> send(exchange, 503, "{\"error\":\"unavailable\"}");
					case MALFORMED -> send(exchange, 200, "{invalid");
					case DISCONNECT -> { }
					case STALL -> {
						try {
							Thread.sleep(Duration.ofSeconds(2));
							send(exchange, 503, "{\"error\":\"late\"}");
						} catch (InterruptedException interrupted) {
							Thread.currentThread().interrupt();
						}
					}
				}
			} else {
				send(exchange, 200, "{\"value\":\"healthy\"}");
			}
		}
	}

	private static void send(HttpExchange exchange, int code, String body) throws IOException {
		byte[] bytes = body.getBytes(StandardCharsets.UTF_8);

		exchange.getResponseHeaders().set("Content-Type", "application/json");
		exchange.sendResponseHeaders(code, bytes.length);
		exchange.getResponseBody().write(bytes);
	}

	enum Mode {
		STATUS, DISCONNECT, MALFORMED, STALL
	}

	private record Plan(int failures, Mode mode, AtomicInteger requests) {
		Plan(int failures, Mode mode) {
			this(failures, mode, new AtomicInteger());
		}
	}
}
