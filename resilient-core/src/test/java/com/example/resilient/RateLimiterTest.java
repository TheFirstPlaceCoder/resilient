package com.example.resilient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigInteger;
import java.time.Duration;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

class RateLimiterTest {
	private static final long UNITS = 1_000_000_000L;

	@Test
	void shouldCarryFractionalCreditAcrossAcquisitionBoundaries() throws Exception {
		ManualTime time = new ManualTime();
		RateLimiter limiter = RateLimiter.of(new RateLimiter.Config(4, 2, 3), time, PolicyListener.noop());

		assertTrue(limiter.tryAcquire(2));
		assertFalse(limiter.tryAcquire());

		time.advance(Duration.ofNanos(333_333_333));
		assertEquals(new RateLimiter.Snapshot(0, 999_999_999, 4, 1), limiter.snapshot());
		assertThrows(RateLimitExceededException.class, () -> limiter.execute(() -> "too soon"));

		time.advance(Duration.ofNanos(1));
		assertEquals("ok", limiter.execute(() -> "ok"));
		assertEquals(2, limiter.snapshot().fractionalBillionths());
		var rejected = assertThrows(CompletionException.class,
				() -> limiter.executeAsync(() -> CompletableFuture.completedFuture("no")).toCompletableFuture().join());
		assertInstanceOf(RateLimitExceededException.class, rejected.getCause());

		time.advance(Duration.ofSeconds(2));
		assertEquals("ok", limiter.executeAsync(() -> CompletableFuture.completedFuture("ok")).toCompletableFuture().join());
		assertEquals(3, limiter.snapshot().availableTokens());
	}

	@Test
	void shouldSaturateWithoutOverflowAndIgnoreRegressedReadings() {
		AtomicLong clock = new AtomicLong(1);
		RateLimiter limiter = RateLimiter.of(new RateLimiter.Config(Integer.MAX_VALUE, 0, Integer.MAX_VALUE),
				clock::get, PolicyListener.noop());

		clock.set(Long.MAX_VALUE - 1);
		assertTrue(limiter.tryAcquire(Integer.MAX_VALUE));

		clock.decrementAndGet();
		assertFalse(limiter.tryAcquire());
		clock.set(Long.MAX_VALUE - 1);
		assertEquals(0, limiter.snapshot().fractionalBillionths());

		clock.set(Long.MAX_VALUE);
		assertTrue(limiter.tryAcquire(2));
		assertEquals(147_483_647, limiter.snapshot().fractionalBillionths());
		clock.set(Long.MIN_VALUE);
		assertTrue(limiter.tryAcquire(2));
	}

	@Test
	void shouldMatchSeededIntegerCreditModel() {
		Random random = new Random(262913);
		AtomicLong clock = new AtomicLong();
		int capacity = 13;
		int rate = 23;
		RateLimiter limiter = RateLimiter.of(new RateLimiter.Config(capacity, 5, rate), clock::get, PolicyListener.noop());
		BigInteger cap = BigInteger.valueOf(capacity * UNITS);
		BigInteger model = BigInteger.valueOf(5 * UNITS);
		long previous = 0;
		long rejected = 0;

		for (int index = 0; index < 3_000; index++) {
			long now = clock.addAndGet(random.nextInt(-200_000_000, 220_000_000));
			if (now > previous) {
				model = model.add(BigInteger.valueOf(now - previous).multiply(BigInteger.valueOf(rate))).min(cap);
				previous = now;
			}

			int permits = random.nextInt(1, capacity + 1);
			BigInteger cost = BigInteger.valueOf(permits * UNITS);
			boolean allowed = model.compareTo(cost) >= 0;
			assertEquals(allowed, limiter.tryAcquire(permits), "step " + index);
			if (allowed) {
				model = model.subtract(cost);
			} else {
				rejected++;
			}

			var snapshot = limiter.snapshot();
			assertEquals(model.longValueExact(), snapshot.availableTokens() * UNITS + snapshot.fractionalBillionths());
			assertEquals(rejected, snapshot.rejectedCalls());
		}
	}
}
