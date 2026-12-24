package com.example.resilient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

class CircuitBreakerTest {
	private static final Duration OPEN_FOR = Duration.ofNanos(100);

	@Test
	void shouldOpenAtExactThresholdOnlyAfterMinimumCallsAndRetainOpeningStats() throws Exception {
		ManualTime clock = new ManualTime();
		List<PolicyEvent> events = new ArrayList<>();
		CircuitBreaker breaker = CircuitBreaker.of(CircuitBreaker.Config.counting(4, 4, 50, OPEN_FOR, 2),
				clock, events::add);

		fail(breaker);
		succeed(breaker);
		fail(breaker);
		assertEquals(CircuitBreaker.State.CLOSED, breaker.snapshot().state());
		succeed(breaker);
		CircuitBreaker.Snapshot opened = breaker.snapshot();
		assertEquals(new CircuitBreaker.Snapshot(CircuitBreaker.State.OPEN, 1, 4, 2, 0, 0), opened);

		clock.advance(OPEN_FOR.minusNanos(1));
		CircuitOpenException rejection = assertThrows(CircuitOpenException.class, () -> succeed(breaker));
		assertEquals(CircuitBreaker.State.OPEN, rejection.state());

		clock.advance(Duration.ofNanos(1));
		succeed(breaker);
		assertEquals(CircuitBreaker.State.HALF_OPEN, breaker.snapshot().state());
		succeed(breaker);
		assertEquals(new CircuitBreaker.Snapshot(CircuitBreaker.State.CLOSED, 3, 0, 0, 0, 1), breaker.snapshot());
		assertEquals(2, opened.failedCalls());
		assertEquals(List.of(
				new PolicyEvent.Transition(CircuitBreaker.State.CLOSED, CircuitBreaker.State.OPEN, 1),
				new PolicyEvent.Transition(CircuitBreaker.State.OPEN, CircuitBreaker.State.HALF_OPEN, 2),
				new PolicyEvent.Transition(CircuitBreaker.State.HALF_OPEN, CircuitBreaker.State.CLOSED, 3)),
				events.stream().filter(PolicyEvent.Transition.class::isInstance).toList());
	}

	@Test
	void shouldReplaceIgnoredAndCancelledProbesAndOpenAgainOnFailure() {
		ManualTime clock = new ManualTime();
		CircuitBreaker.Config config = new CircuitBreaker.Config(1, 1, 100, OPEN_FOR, 1,
				failure -> true, IllegalArgumentException.class::isInstance, "ignore"::equals);
		CircuitBreaker breaker = CircuitBreaker.of(config, clock, PolicyListener.noop());

		fail(breaker);
		clock.advance(OPEN_FOR);
		CompletableFuture<String> raw = new CompletableFuture<>();
		CompletableFuture<String> probe = breaker.executeAsync(() -> raw).toCompletableFuture();
		CompletionException denied = assertThrows(CompletionException.class,
				() -> breaker.executeAsync(() -> CompletableFuture.completedFuture("too many")).toCompletableFuture().join());
		assertEquals(CircuitBreaker.State.HALF_OPEN, assertInstanceOf(CircuitOpenException.class, denied.getCause()).state());

		assertTrue(probe.cancel(false));
		assertEquals("ignore", breaker.executeAsync(() -> CompletableFuture.completedFuture("ignore")).toCompletableFuture().join());
		assertThrows(IllegalArgumentException.class, () -> breaker.execute(() -> { throw new IllegalArgumentException(); }));
		assertEquals(0, breaker.snapshot().countedCalls());

		raw.complete("late");
		fail(breaker);
		assertEquals(new CircuitBreaker.Snapshot(CircuitBreaker.State.OPEN, 3, 1, 1, 0, 1), breaker.snapshot());
	}

	@Test
	void shouldIgnoreCompletionsFromAnEarlierGeneration() throws Exception {
		ManualTime clock = new ManualTime();
		CircuitBreaker breaker = CircuitBreaker.of(CircuitBreaker.Config.counting(1, 1, 100, OPEN_FOR, 1),
				clock, PolicyListener.noop());
		CompletableFuture<String> first = new CompletableFuture<>();
		var original = breaker.executeAsync(() -> first);

		fail(breaker);
		clock.advance(OPEN_FOR);
		succeed(breaker);

		first.completeExceptionally(new IOException("stale"));
		assertThrows(CompletionException.class, () -> original.toCompletableFuture().join());
		assertEquals(new CircuitBreaker.Snapshot(CircuitBreaker.State.CLOSED, 3, 0, 0, 0, 0), breaker.snapshot());
	}

	@Test
	void shouldMatchSeededWindowModelAcrossAllThreeStates() {
		ManualTime clock = new ManualTime();
		int capacity = 7;
		int minimum = 4;
		int probes = 3;
		int threshold = 60;
		CircuitBreaker breaker = CircuitBreaker.of(CircuitBreaker.Config.counting(capacity, minimum, threshold,
				OPEN_FOR, probes), clock, PolicyListener.noop());
		ArrayDeque<Boolean> model = new ArrayDeque<>();
		Random random = new Random(482761);
		CircuitBreaker.State expected = CircuitBreaker.State.CLOSED;
		long generation = 0;

		for (int index = 0; index < 2_000; index++) {
			if (expected == CircuitBreaker.State.OPEN) {
				assertThrows(CircuitOpenException.class, () -> succeed(breaker));
				clock.advance(OPEN_FOR);
				generation++;
				model.clear();
				expected = CircuitBreaker.State.HALF_OPEN;
			}

			boolean fails = random.nextBoolean();
			if (fails) {
				fail(breaker);
			} else {
				assertEquals("ok", breaker.executeAsync(() -> CompletableFuture.completedFuture("ok"))
						.toCompletableFuture().join());
			}

			model.addLast(fails);
			if (expected == CircuitBreaker.State.CLOSED && model.size() > capacity) {
				model.removeFirst();
			}
			long failureCount = model.stream().filter(Boolean::booleanValue).count();
			boolean overThreshold = 100 * failureCount >= threshold * model.size();
			if (expected == CircuitBreaker.State.CLOSED && model.size() >= minimum && overThreshold) {
				expected = CircuitBreaker.State.OPEN;
				generation++;
			} else if (expected == CircuitBreaker.State.HALF_OPEN && model.size() == probes) {
				expected = overThreshold ? CircuitBreaker.State.OPEN : CircuitBreaker.State.CLOSED;
				generation++;
				if (!overThreshold) {
					model.clear();
					failureCount = 0;
				}
			}

			var snapshot = breaker.snapshot();
			assertEquals(expected, snapshot.state(), "step " + index);
			assertEquals(generation, snapshot.generation());
			assertEquals(model.size(), snapshot.countedCalls());
			assertEquals(failureCount, snapshot.failedCalls());
		}
	}

	@Test
	void shouldAllowReentrancyAndIsolateListenerFailures() throws Exception {
		AtomicReference<CircuitBreaker> reference = new AtomicReference<>();
		CircuitBreaker breaker = CircuitBreaker.of(CircuitBreaker.Config.counting(1, 1, 100, OPEN_FOR, 1),
				new ManualTime(), event -> {
					if (event instanceof PolicyEvent.Transition) {
						assertEquals(CircuitBreaker.State.OPEN, reference.get().snapshot().state());
						assertThrows(CircuitOpenException.class, () -> succeed(reference.get()));
						throw new IllegalStateException("listener fixture");
					}
				});
		reference.set(breaker);
		fail(breaker);
		assertEquals(1, breaker.snapshot().rejectedCalls());
	}

	@Test
	void shouldExcludeDefaultRejectionsAndErrorsAndKeepOriginalExceptions() {
		CircuitBreaker breaker = CircuitBreaker.of(CircuitBreaker.Config.defaults());
		Bulkhead limited = Bulkhead.of(new Bulkhead.Config(1));
		assertThrows(BulkheadFullException.class,
				() -> limited.execute(() -> breaker.execute(() -> limited.execute(() -> "never"))));
		AssertionError fatal = new AssertionError("operation error");
		assertSame(fatal, assertThrows(AssertionError.class, () -> breaker.execute(() -> { throw fatal; })));
		assertEquals(0, breaker.snapshot().countedCalls());
	}

	@Test
	void shouldFreeProbeWhenClassifierFails() {
		ManualTime clock = new ManualTime();
		var config = new CircuitBreaker.Config(1, 1, 100, OPEN_FOR, 1,
				failure -> true, failure -> false, value -> { throw new IllegalStateException("classifier"); });
		CircuitBreaker breaker = CircuitBreaker.of(config, clock, PolicyListener.noop());
		fail(breaker);
		clock.advance(OPEN_FOR);
		assertThrows(IllegalStateException.class, () -> succeed(breaker));
		assertEquals(0, breaker.snapshot().activeProbes());
		CompletionException error = assertThrows(CompletionException.class,
				() -> breaker.executeAsync(() -> CompletableFuture.completedFuture("ok")).toCompletableFuture().join());
		assertInstanceOf(IllegalStateException.class, error.getCause());
		assertEquals(0, breaker.snapshot().activeProbes());
	}

	private static void fail(CircuitBreaker breaker) {
		assertThrows(IOException.class, () -> breaker.execute(() -> { throw new IOException("dependency failure"); }));
	}

	private static void succeed(CircuitBreaker breaker) throws Exception {
		assertEquals("ok", breaker.execute(() -> "ok"));
	}
}
