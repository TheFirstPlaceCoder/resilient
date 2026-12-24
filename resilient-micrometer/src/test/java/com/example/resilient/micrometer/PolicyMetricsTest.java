package com.example.resilient.micrometer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;

import com.example.resilient.Bulkhead;
import com.example.resilient.CircuitBreaker;
import com.example.resilient.PolicyEvent;
import com.example.resilient.RateLimiter;
import com.example.resilient.Ticker;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

class PolicyMetricsTest {
	@Test
	void shouldExposeStableTagsCountersAndLiveGauges() throws Exception {
		var registry = new SimpleMeterRegistry();
		try {
			var circuitMetrics = PolicyMetrics.of(registry, "upstream", PolicyMetrics.Kind.CIRCUIT_BREAKER);
			var breaker = CircuitBreaker.of(CircuitBreaker.Config.counting(1, 1, 100, Duration.ofHours(1), 1),
					Ticker.system(), circuitMetrics);
			circuitMetrics.bind(breaker);

			assertThrows(IOException.class, () -> breaker.execute(() -> { throw new IOException("unavailable"); }));
			assertEquals(1, registry.get("resilient.circuit.transitions").tags(
					"policy", "upstream", "kind", "circuit_breaker", "from", "closed", "to", "open").counter().count());
			assertEquals(1, registry.get("resilient.circuit.state").tag("policy", "upstream").gauge().value());
			assertEquals(1, registry.get("resilient.calls.duration").tag("outcome", "failure").timer().count());

			var bulkheadMetrics = PolicyMetrics.of(registry, "upstream", PolicyMetrics.Kind.BULKHEAD);
			var bulkhead = Bulkhead.of(new Bulkhead.Config(1), Ticker.system(), bulkheadMetrics);
			bulkheadMetrics.bind(bulkhead);
			var source = new CompletableFuture<String>();
			var admitted = bulkhead.executeAsync(() -> source);
			assertEquals(1, registry.get("resilient.bulkhead.inflight").gauge().value());
			assertEquals(1, registry.get("resilient.bulkhead.capacity").gauge().value());

			bulkhead.executeAsync(() -> CompletableFuture.completedFuture("rejected"));
			assertEquals(1, registry.get("resilient.calls.rejected").tag("kind", "bulkhead").counter().count());
			source.complete("ok");
			assertEquals("ok", admitted.toCompletableFuture().join());
			assertEquals(0, registry.get("resilient.bulkhead.inflight").gauge().value());

			var rateMetrics = PolicyMetrics.of(registry, "upstream", PolicyMetrics.Kind.RATE_LIMITER);
			var limiter = RateLimiter.of(new RateLimiter.Config(2, 2, 1), () -> 0, rateMetrics);
			rateMetrics.bind(limiter);
			limiter.tryAcquire();
			assertEquals(1, registry.get("resilient.rate.tokens").gauge().value());
		} finally {
			registry.close();
		}
	}

	@Test
	void shouldRecordRetryAndTimeoutWithFixedTagValues() {
		var registry = new SimpleMeterRegistry();
		try {
			var retry = PolicyMetrics.of(registry, "db-read", PolicyMetrics.Kind.RETRY);
			retry.onEvent(new PolicyEvent.RetryProgress(PolicyEvent.RetryPhase.RETRY, 3, 20));
			assertEquals(1, registry.get("resilient.retry.events").tag("phase", "retry").counter().count());

			var timeout = PolicyMetrics.of(registry, "db-read", PolicyMetrics.Kind.TIMEOUT);
			timeout.onEvent(new PolicyEvent.Expiry(10));
			assertEquals(1, registry.get("resilient.calls.timeout").tag("policy", "db-read").counter().count());
			assertThrows(IllegalArgumentException.class,
					() -> PolicyMetrics.of(registry, "request/123456", PolicyMetrics.Kind.TIMEOUT));
		} finally {
			registry.close();
		}
	}
}
