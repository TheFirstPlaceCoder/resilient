package com.example.resilient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

class RetryTest {
	private static final Duration BUDGET = Duration.ofSeconds(1);

	@Test
	void shouldIncludeTheFirstAttemptAndPreserveTheLastFailure() {
		ManualTime clock = new ManualTime();
		Retry retry = Retry.of(Retry.Config.fixed(3, Duration.ZERO, BUDGET), clock);
		IOException last = new IOException("last");
		AtomicInteger attempts = new AtomicInteger();

		RetryExhaustedException error = assertThrows(RetryExhaustedException.class, () -> retry.execute(() -> {
			attempts.incrementAndGet();
			throw last;
		}));

		assertSame(last, error.getCause());
		assertEquals(3, error.attempts());
		assertEquals(3, attempts.get());
		assertFalse(clock.isShutdown());
	}

	@Test
	void shouldRetryResultAndBoundExponentialJitter() {
		ManualTime time = new ManualTime();
		List<Long> delays = new ArrayList<>();
		AtomicInteger attempts = new AtomicInteger();
		Retry.Config config = new Retry.Config(4, Duration.ofNanos(10), Duration.ofNanos(30), 2, 0.5,
				BUDGET, failure -> false, "busy"::equals);
		Retry retry = Retry.of(config, time, time, () -> 0.75, event -> {
			if (event instanceof PolicyEvent.RetryProgress progress && progress.phase() == PolicyEvent.RetryPhase.RETRY) {
				delays.add(progress.delayNanos());
			}
		});

		var result = retry.executeAsync(() -> CompletableFuture.completedFuture(
				attempts.incrementAndGet() < 4 ? "busy" : "ok")).toCompletableFuture();
		assertFalse(result.isDone());
		time.advance(Duration.ofNanos(11));
		assertEquals(1, attempts.get());
		time.advance(Duration.ofNanos(1));
		assertEquals(2, attempts.get());
		time.advance(Duration.ofNanos(25));
		assertEquals(3, attempts.get());

		time.advance(Duration.ofNanos(30));
		assertEquals("ok", result.join());
		assertEquals(List.of(12L, 25L, 30L), delays);
		assertEquals(0, time.pending());
	}

	@Test
	void shouldStopBeforeOverspendingBudgetAndWhenDispatchIsLate() {
		ManualTime time = new ManualTime();
		IOException original = new IOException("dependency");
		Retry shortRetry = Retry.of(Retry.Config.fixed(3, Duration.ofNanos(5), Duration.ofNanos(5)),
				time, time, () -> 0.5, PolicyListener.noop());

		RetryBudgetExceededException sync = assertThrows(RetryBudgetExceededException.class,
				() -> shortRetry.execute(() -> { throw original; }));
		assertEquals(1, sync.attempts());
		assertSame(original, sync.getCause());

		var rejectedDelay = shortRetry.executeAsync(() -> CompletableFuture.failedFuture(original)).toCompletableFuture();
		assertInstanceOf(RetryBudgetExceededException.class,
				assertThrows(CompletionException.class, rejectedDelay::join).getCause());

		Retry retry = Retry.of(Retry.Config.fixed(3, Duration.ofNanos(4), Duration.ofNanos(10)),
				time, time, () -> 0.5, PolicyListener.noop());
		var late = retry.executeAsync(() -> CompletableFuture.failedFuture(original)).toCompletableFuture();
		time.jump(Duration.ofNanos(10));
		time.advance(Duration.ZERO);
		var result = assertInstanceOf(RetryBudgetExceededException.class,
				assertThrows(CompletionException.class, late::join).getCause());
		assertEquals(1, result.attempts());
		assertSame(original, result.getCause());
	}

	@Test
	void shouldCancelScheduledRetriesAndKeepRunningSourceUnchanged() {
		ManualTime clock = new ManualTime();
		Retry retry = Retry.of(Retry.Config.fixed(3, Duration.ofNanos(5), BUDGET),
				clock, clock, () -> 0.5, PolicyListener.noop());
		AtomicInteger attempts = new AtomicInteger();

		var waiting = retry.executeAsync(() -> {
			attempts.incrementAndGet();
			return CompletableFuture.failedFuture(new IOException());
		}).toCompletableFuture();
		assertEquals(1, clock.pending());
		assertTrue(waiting.cancel(false));
		assertThrows(CancellationException.class, waiting::join);
		assertEquals(0, clock.pending());
		clock.advance(Duration.ofMillis(1));
		assertEquals(1, attempts.get());

		var raw = new CompletableFuture<String>();
		var running = retry.executeAsync(() -> raw).toCompletableFuture();
		assertTrue(running.cancel(true));
		assertFalse(raw.isDone());
		raw.completeExceptionally(new IOException());
		assertEquals(0, clock.pending());
	}

	@Test
	void shouldLeaveInterruptSetAndAvoidRetryingNonRetryableOutcomes() {
		ManualTime clock = new ManualTime();
		Retry retry = Retry.of(Retry.Config.defaults(), clock);
		try {
			InterruptedException failure = new InterruptedException("fixture");
			assertSame(failure, assertThrows(InterruptedException.class, () -> retry.execute(() -> { throw failure; })));
			assertTrue(Thread.currentThread().isInterrupted());
			assertThrows(InterruptedException.class, () -> retry.execute(() -> "should not run"));
		} finally {
			Thread.interrupted();
		}

		CancellationException cancellation = new CancellationException();
		assertSame(cancellation, assertThrows(CancellationException.class,
				() -> retry.execute(() -> { throw cancellation; })));
		AssertionError error = new AssertionError();
		assertSame(error, assertThrows(AssertionError.class, () -> retry.execute(() -> { throw error; })));
		var denied = RateLimiter.of(new RateLimiter.Config(1, 0, 1));
		assertThrows(RateLimitExceededException.class, () -> retry.execute(() -> denied.execute(() -> "no")));
		var cancelled = retry.executeAsync(() -> CompletableFuture.failedFuture(cancellation)).toCompletableFuture();
		assertTrue(cancelled.isCancelled());
		assertEquals(0, clock.pending());
	}

	@Test
	void shouldPreserveWrappedCancellationWithoutReplayingTheCall() {
		ManualTime clock = new ManualTime();
		var attempts = new AtomicInteger();
		var cancellation = new CancellationException("cancelled work");
		var retry = Retry.of(Retry.Config.defaults(), clock);
		var breaker = CircuitBreaker.of(CircuitBreaker.Config.defaults());
		var chain = PolicyChain.builder().add(retry).add(breaker).build();

		assertSame(cancellation, assertThrows(CancellationException.class, () -> chain.execute(() -> {
			attempts.incrementAndGet();
			throw new CompletionException(new CompletionException(cancellation));
		})));

		assertEquals(1, attempts.get());
		assertEquals(0, breaker.snapshot().countedCalls());
	}

	@Test
	void shouldCompleteWhenSchedulerIsClosedOrPredicateFails() {
		ManualTime clock = new ManualTime();
		Retry retry = Retry.of(Retry.Config.defaults(), clock);
		clock.shutdown();
		var rejected = retry.executeAsync(() -> CompletableFuture.failedFuture(new IOException())).toCompletableFuture();
		assertInstanceOf(RejectedExecutionException.class,
				assertThrows(CompletionException.class, rejected::join).getCause());

		var invalid = new Retry.Config(2, Duration.ZERO, Duration.ZERO, 1, 0, BUDGET,
				failure -> true, value -> { throw new IllegalStateException("fixture"); });
		var predicate = Retry.of(invalid, clock).executeAsync(() -> CompletableFuture.completedFuture("ok"))
				.toCompletableFuture();
		assertInstanceOf(IllegalStateException.class, assertThrows(CompletionException.class, predicate::join).getCause());
	}

	@Test
	void shouldScheduleZeroDelayAttemptsWithoutStackGrowth() {
		ManualTime clock = new ManualTime();
		Retry retry = Retry.of(Retry.Config.fixed(5_000, Duration.ZERO, BUDGET), clock, clock,
				() -> 0.5, PolicyListener.noop());
		var result = retry.executeAsync(() -> CompletableFuture.failedFuture(new IOException())).toCompletableFuture();
		clock.advance(Duration.ZERO);
		var failure = assertInstanceOf(RetryExhaustedException.class,
				assertThrows(CompletionException.class, result::join).getCause());
		assertEquals(5_000, failure.attempts());
	}
}
