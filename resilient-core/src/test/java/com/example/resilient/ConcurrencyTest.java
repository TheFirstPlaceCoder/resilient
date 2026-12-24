package com.example.resilient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

@org.junit.jupiter.api.Timeout(15)
class ConcurrencyTest {
	@Test
	void shouldGrantExactlyConfiguredProbeSlotsToConcurrentCallers() throws Exception {
		int contenders = 12;
		AtomicLong time = new AtomicLong();
		var config = CircuitBreaker.Config.counting(1, 1, 100, Duration.ofNanos(1), 3);
		AtomicInteger transitions = new AtomicInteger();
		var breaker = CircuitBreaker.of(config, time::get, event -> {
			if (event instanceof PolicyEvent.Transition) {
				transitions.incrementAndGet();
			}
		});

		assertThrows(IOException.class, () -> breaker.execute(() -> { throw new IOException(); }));
		time.incrementAndGet();

		CyclicBarrier gate = new CyclicBarrier(contenders);
		var source = new CompletableFuture<String>();

		try (var threads = Executors.newFixedThreadPool(contenders)) {
			List<Future<CompletableFuture<String>>> submitted = new ArrayList<>();
			for (int index = 0; index < contenders; index++) {
				submitted.add(threads.submit(() -> {
					gate.await(3, TimeUnit.SECONDS);
					return breaker.executeAsync(() -> source).toCompletableFuture();
				}));
			}

			List<CompletableFuture<String>> observers = new ArrayList<>();
			for (var admission : submitted) {
				observers.add(admission.get(3, TimeUnit.SECONDS));
			}

			assertEquals(3, observers.stream().filter(observer -> !observer.isDone()).count());
			assertEquals(3, breaker.snapshot().activeProbes());

			source.complete("ok");
			assertEquals(9, observers.stream().filter(CompletableFuture::isCompletedExceptionally).count());
			assertEquals(CircuitBreaker.State.CLOSED, breaker.snapshot().state());
			assertEquals(3, transitions.get());
		}
	}

	@Test
	void shouldKeepNextGenerationCleanWhenCompletionsRaceOpening() throws Exception {
		try (var threads = Executors.newFixedThreadPool(2)) {
			for (int iteration = 0; iteration < 100; iteration++) {
				AtomicLong time = new AtomicLong();
				var config = CircuitBreaker.Config.counting(4, 1, 50, Duration.ofNanos(1), 1);
				var breaker = CircuitBreaker.of(config, time::get, PolicyListener.noop());
				var success = new CompletableFuture<String>();
				var failure = new CompletableFuture<String>();
				var oldSuccess = breaker.executeAsync(() -> success).toCompletableFuture();
				var oldFailure = breaker.executeAsync(() -> failure).toCompletableFuture();

				CyclicBarrier gate = new CyclicBarrier(2);
				var opening = threads.submit(() -> {
					gate.await(3, TimeUnit.SECONDS);
					failure.completeExceptionally(new IOException());
					time.incrementAndGet();
					return breaker.execute(() -> "probe");
				});
				var stale = threads.submit(() -> {
					gate.await(3, TimeUnit.SECONDS);
					return success.complete("previous");
				});

				assertEquals("probe", opening.get(3, TimeUnit.SECONDS));
				assertTrue(stale.get(3, TimeUnit.SECONDS));
				assertEquals("previous", oldSuccess.join());
				assertInstanceOf(IOException.class, assertThrows(CompletionException.class, oldFailure::join).getCause());
				var snapshot = breaker.snapshot();
				assertEquals(CircuitBreaker.State.CLOSED, snapshot.state());
				assertEquals(3, snapshot.generation());
				assertEquals(0, snapshot.countedCalls());
			}
		}
	}

	@Test
	void shouldNeverGrantMoreConcurrentTokensThanAvailable() throws Exception {
		int contenders = 12;
		var bucket = RateLimiter.of(new RateLimiter.Config(5, 5, 1), () -> 0, PolicyListener.noop());
		CyclicBarrier gate = new CyclicBarrier(contenders);

		try (var workers = Executors.newFixedThreadPool(contenders)) {
			List<Future<Boolean>> results = new ArrayList<>();
			for (int index = 0; index < contenders; index++) {
				results.add(workers.submit(() -> {
					gate.await(3, TimeUnit.SECONDS);
					return bucket.tryAcquire();
				}));
			}

			int granted = 0;
			for (var result : results) {
				if (result.get(3, TimeUnit.SECONDS)) {
					granted++;
				}
			}

			assertEquals(5, granted);
			assertEquals(new RateLimiter.Snapshot(0, 0, 5, 7), bucket.snapshot());
		}
	}

	@Test
	void shouldReleaseExactlyOnceWhenExpiryCompletionAndCancellationRace() throws Exception {
		try (var workers = Executors.newFixedThreadPool(3)) {
			for (int iteration = 0; iteration < 100; iteration++) {
				ManualTime time = new ManualTime();
				Bulkhead bulkhead = Bulkhead.of(new Bulkhead.Config(1));
				var timeout = Timeout.of(
						new Timeout.Config(Duration.ofNanos(1)),
						time, time, time, PolicyListener.noop());
				var chain = PolicyChain.builder().add(bulkhead).add(timeout).build();
				var source = new CompletableFuture<String>();
				var result = chain.executeAsync(() -> source).toCompletableFuture();

				CyclicBarrier gate = new CyclicBarrier(3);
				List<Future<?>> outcomes = List.of(
						workers.submit(() -> {
							gate.await(3, TimeUnit.SECONDS);
							return result.cancel(true);
						}),
						workers.submit(() -> {
							gate.await(3, TimeUnit.SECONDS);
							return source.complete("ok");
						}),
						workers.submit(() -> {
							gate.await(3, TimeUnit.SECONDS);
							time.advance(Duration.ofNanos(1));
							return null;
						}));
				for (Future<?> outcome : outcomes) {
					outcome.get(3, TimeUnit.SECONDS);
				}

				assertTrue(result.isDone());
				assertEquals(0, bulkhead.snapshot().inFlight());
				assertEquals(0, time.pending());

				var occupying = new CompletableFuture<String>();
				var next = bulkhead.executeAsync(() -> occupying).toCompletableFuture();
				assertEquals(1, bulkhead.snapshot().inFlight());
				assertInstanceOf(BulkheadFullException.class, assertThrows(CompletionException.class,
						() -> bulkhead.executeAsync(() -> CompletableFuture.completedFuture("too many"))
								.toCompletableFuture().join()).getCause());
				occupying.complete("ok");
				assertEquals("ok", next.join());
			}
		}
	}
}
