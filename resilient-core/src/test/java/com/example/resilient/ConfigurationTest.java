package com.example.resilient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ConfigurationTest {
	@ParameterizedTest
	@ValueSource(doubles = {0, -1, 101, Double.NaN, Double.POSITIVE_INFINITY})
	void shouldRejectInvalidCircuitThresholds(double threshold) {
		assertThrows(IllegalArgumentException.class,
				() -> CircuitBreaker.Config.counting(2, 1, threshold, Duration.ofSeconds(1), 1));
	}

	@ParameterizedTest
	@ValueSource(ints = {-1, 0, 4, Integer.MAX_VALUE})
	void shouldRejectWeightsOutsideBucketCapacity(int permits) {
		var limiter = RateLimiter.of(new RateLimiter.Config(3, 3, 1));
		assertThrows(IllegalArgumentException.class, () -> limiter.tryAcquire(permits));
	}

	@Test
	void shouldRejectInvalidPolicyCapacitiesAndTimes() {
		assertThrows(IllegalArgumentException.class, () -> new Bulkhead.Config(0));
		assertThrows(IllegalArgumentException.class, () -> new RateLimiter.Config(0, 0, 1));
		assertThrows(IllegalArgumentException.class, () -> new RateLimiter.Config(1, -1, 1));
		assertThrows(IllegalArgumentException.class, () -> new RateLimiter.Config(1, 2, 1));
		assertThrows(IllegalArgumentException.class, () -> new RateLimiter.Config(1, 1, 0));
		assertThrows(IllegalArgumentException.class, () -> new Timeout.Config(Duration.ZERO));
		assertThrows(IllegalArgumentException.class, () -> new Timeout.Config(Duration.ofSeconds(Long.MAX_VALUE)));
		assertThrows(IllegalArgumentException.class, () -> new Timeout.Config(Duration.ofNanos(-1)));
		assertThrows(IllegalArgumentException.class,
				() -> CircuitBreaker.Config.counting(1_000_001, 1, 50, Duration.ofSeconds(1), 1));
		assertThrows(IllegalArgumentException.class,
				() -> CircuitBreaker.Config.counting(2, 3, 50, Duration.ofSeconds(1), 1));
		assertThrows(IllegalArgumentException.class,
				() -> CircuitBreaker.Config.counting(2, 1, 50, Duration.ofSeconds(1), 0));
	}

	@Test
	void shouldRejectInvalidBackoffConfiguration() {
		Duration second = Duration.ofSeconds(1);
		assertThrows(IllegalArgumentException.class, () -> Retry.Config.fixed(0, Duration.ZERO, second));
		assertThrows(IllegalArgumentException.class, () -> Retry.Config.fixed(2, Duration.ofMillis(-1), second));
		assertThrows(IllegalArgumentException.class, () -> Retry.Config.fixed(2, Duration.ZERO, Duration.ZERO));
		assertThrows(IllegalArgumentException.class, () -> invalid(second, Duration.ZERO, 1, 0));
		assertThrows(IllegalArgumentException.class, () -> invalid(second, second, 0.5, 0));
		assertThrows(IllegalArgumentException.class, () -> invalid(second, second, 1, -1));
		assertThrows(IllegalArgumentException.class, () -> invalid(second, second, 1, 1.1));
		assertThrows(IllegalArgumentException.class, () -> invalid(second, second, 1, Double.NaN));
		assertThrows(IllegalArgumentException.class, () -> invalid(second, second, Double.POSITIVE_INFINITY, 0));
	}

	@Test
	void shouldExecuteThroughAnEmptyChain() throws Exception {
		var chain = PolicyChain.builder().build();
		assertEquals(2, chain.execute(() -> 2));
		assertEquals(3, chain.executeAsync(() -> CompletableFuture.completedFuture(3)).toCompletableFuture().join());
	}

	private static Retry.Config invalid(Duration initial, Duration max, double multiplier, double jitter) {
		return new Retry.Config(2, initial, max, multiplier, jitter, Duration.ofSeconds(2),
				failure -> true, value -> false);
	}
}
