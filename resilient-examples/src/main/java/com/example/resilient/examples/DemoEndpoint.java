package com.example.resilient.examples;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import com.example.resilient.CircuitBreaker;
import com.example.resilient.PolicyChain;
import com.example.resilient.RejectedCallException;
import com.example.resilient.RetryBudgetExceededException;
import com.example.resilient.RetryExhaustedException;
import com.example.resilient.TimeoutExceededException;
import com.example.resilient.spring.PolicyRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

@RestController
final class DemoEndpoint {
	private static final String UPSTREAM = "upstream";
	private static final int MAX_CONFIGURED_FAILURES = 1_000;

	private final DemoUpstream upstream;
	private final JsonMapper mapper;
	private final HttpClient client;
	private final HttpRequest request;
	private final CircuitBreaker breaker;
	private final PolicyChain invocation;

	DemoEndpoint(DemoUpstream upstream, JsonMapper mapper, PolicyRegistry policies,
			@Value("${demo.upstream.request-timeout:PT0.6S}") Duration requestTimeout) {
		this.upstream = upstream;
		this.mapper = mapper;
		this.client = HttpClient.newBuilder().connectTimeout(requestTimeout).build();
		this.request = HttpRequest.newBuilder(upstream.endpoint()).timeout(requestTimeout).GET().build();

		this.breaker = policies.circuitBreaker(UPSTREAM);
		this.invocation = PolicyChain.builder()
				.add(policies.retry(UPSTREAM))
				.add(breaker)
				.add(policies.bulkhead(UPSTREAM))
				.add(policies.timeout(UPSTREAM))
				.build();
	}

	@PostMapping("/demo/upstream")
	UpstreamState configure(@RequestParam int failures, @RequestParam(defaultValue = "STATUS") DemoUpstream.Mode mode) {
		if (failures < 0 || failures > MAX_CONFIGURED_FAILURES) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "failures must be between 0 and 1000");
		}

		upstream.configure(failures, mode);
		return new UpstreamState(failures, mode);
	}

	@GetMapping("/demo/state")
	CircuitBreaker.Snapshot state() {
		return breaker.snapshot();
	}

	@GetMapping("/demo/call")
	ResponseEntity<CallResult> call() throws Exception {
		AtomicInteger attempts = new AtomicInteger();

		try {
			String value = invocation.execute(() -> {
				attempts.incrementAndGet();
				HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());

				if (response.statusCode() != 200) {
					throw new IOException("Unexpected upstream status " + response.statusCode());
				}

				return mapper.readValue(response.body(), Payload.class).value();
			});

			return ResponseEntity.ok(result(attempts.get(), value));
		} catch (RejectedCallException | RetryBudgetExceededException | RetryExhaustedException
				| TimeoutExceededException | IOException failure) {
			return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
					.body(result(attempts.get(), failure.getClass().getSimpleName()));
		}
	}

	@jakarta.annotation.PreDestroy
	void closeClient() {
		client.close();
	}

	private CallResult result(int attempts, String outcome) {
		return new CallResult(outcome, attempts, upstream.requests(), breaker.snapshot().state());
	}

	record Payload(String value) {
	}

	record UpstreamState(int failures, DemoUpstream.Mode mode) {
	}

	record CallResult(String outcome, int attempts, int upstreamRequests, CircuitBreaker.State circuit) {
	}
}
