package com.example.resilient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.time.Duration;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

class CompositionTest {
	@Test
	void shouldCountAttemptsOrLogicalOutcomesAccordingToCompositionOrder() throws Exception {
		ManualTime time = new ManualTime();
		Retry retry = Retry.of(Retry.Config.fixed(3, Duration.ZERO, Duration.ofSeconds(1)), time);
		var config = CircuitBreaker.Config.counting(10, 10, 100, Duration.ofSeconds(1), 1);
		CircuitBreaker inner = CircuitBreaker.of(config);
		CircuitBreaker outer = CircuitBreaker.of(config);

		assertEquals(3, PolicyChain.builder().add(retry).add(inner).build().execute(failTwice()));
		assertEquals(3, PolicyChain.builder().add(outer).add(retry).build().execute(failTwice()));

		assertEquals(3, inner.snapshot().countedCalls());
		assertEquals(2, inner.snapshot().failedCalls());
		assertEquals(1, outer.snapshot().countedCalls());
		assertEquals(0, outer.snapshot().failedCalls());
	}

	@Test
	void shouldCancelPlannedAttemptsWhenAnOuterTotalTimeoutExpires() {
		ManualTime time = new ManualTime();
		Timeout deadline = Timeout.of(new Timeout.Config(Duration.ofMillis(12)), time, time, time, PolicyListener.noop());
		Retry retry = Retry.of(Retry.Config.fixed(6, Duration.ofMillis(10), Duration.ofSeconds(1)),
				time, time, () -> 0.5, PolicyListener.noop());
		var calls = new AtomicInteger();

		var result = PolicyChain.builder().add(deadline).add(retry).build().executeAsync(() -> {
			calls.incrementAndGet();
			return CompletableFuture.failedFuture(new IOException());
		}).toCompletableFuture();

		time.advance(Duration.ofMillis(12));
		assertInstanceOf(TimeoutExceededException.class, assertThrows(CompletionException.class, result::join).getCause());
		time.advance(Duration.ofSeconds(1));
		assertEquals(2, calls.get());
		assertEquals(0, time.pending());
	}

	@Test
	void shouldTrackAllDetachedRetryAttemptsUntilTheyActuallyFinish() {
		ManualTime time = new ManualTime();
		Timeout timeout = Timeout.of(new Timeout.Config(Duration.ofNanos(4)), time, time, time, PolicyListener.noop());
		Retry retry = Retry.of(Retry.Config.fixed(2, Duration.ZERO, Duration.ofNanos(20)),
				time, time, () -> 0.5, PolicyListener.noop());
		Bulkhead bulkhead = Bulkhead.of(new Bulkhead.Config(1));
		var initial = new CompletableFuture<String>();
		var second = new CompletableFuture<String>();
		var calls = new AtomicInteger();

		var result = PolicyChain.builder().add(bulkhead).add(retry).add(timeout).build()
				.executeAsync(() -> calls.getAndIncrement() == 0 ? initial : second).toCompletableFuture();
		time.advance(Duration.ofNanos(4));
		assertEquals(2, calls.get());
		assertFalse(result.isDone());

		second.complete("ok");
		assertEquals("ok", result.join());
		assertEquals(1, bulkhead.snapshot().inFlight());

		initial.complete("late");
		assertEquals(0, bulkhead.snapshot().inFlight());
	}

	@Test
	void shouldMatchSeededPerAttemptAndPerCallRateAccounting() {
		Random random = new Random(605318);
		ManualTime time = new ManualTime();
		Retry retry = Retry.of(Retry.Config.fixed(4, Duration.ZERO, Duration.ofSeconds(1)), time);

		for (int iteration = 0; iteration < 200; iteration++) {
			int expectedAttempts = random.nextInt(1, 5);
			boolean limiterOutside = random.nextBoolean();
			RateLimiter rate = RateLimiter.of(new RateLimiter.Config(4, 4, 1), time, PolicyListener.noop());
			PolicyChain.Builder builder = PolicyChain.builder();
			if (limiterOutside) {
				builder.add(rate).add(retry);
			} else {
				builder.add(retry).add(rate);
			}

			var chain = builder.build();
			builder.add(ignoredPolicy());
			AtomicInteger attempted = new AtomicInteger();
			var result = chain.executeAsync(() -> attempted.incrementAndGet() == expectedAttempts
					? CompletableFuture.completedFuture("ok") : CompletableFuture.failedFuture(new IOException()))
					.toCompletableFuture();

			time.advance(Duration.ZERO);
			assertEquals("ok", result.join());
			assertEquals(4 - (limiterOutside ? 1 : expectedAttempts), rate.snapshot().availableTokens());
		}
	}

	private static Policy ignoredPolicy() {
		return RateLimiter.of(new RateLimiter.Config(1, 0, 1));
	}

	private static CheckedSupplier<Integer> failTwice() {
		AtomicInteger attempts = new AtomicInteger();
		return () -> {
			int count = attempts.incrementAndGet();
			if (count < 3) {
				throw new IOException();
			}
			return count;
		};
	}
}
