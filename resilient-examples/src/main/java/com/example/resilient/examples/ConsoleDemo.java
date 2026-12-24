package com.example.resilient.examples;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import com.example.resilient.Bulkhead;
import com.example.resilient.BulkheadFullException;
import com.example.resilient.CircuitBreaker;
import com.example.resilient.CircuitOpenException;
import com.example.resilient.PolicyChain;
import com.example.resilient.PolicyListener;
import com.example.resilient.RateLimiter;
import com.example.resilient.Retry;
import com.example.resilient.Timeout;
import com.example.resilient.TimeoutExceededException;

public final class ConsoleDemo {
	private ConsoleDemo() {
	}

	public static void main(String[] args) throws Exception {
		checkAdmission();

		var timer = new ScheduledThreadPoolExecutor(1);
		timer.setRemoveOnCancelPolicy(true);
		try (timer) {
			checkRetry(timer);
			checkTimeout(timer);
		}

		System.out.println("PASS console smoke");
	}

	private static void checkAdmission() throws Exception {
		AtomicLong time = new AtomicLong();
		var breaker = CircuitBreaker.of(CircuitBreaker.Config.counting(2, 2, 100, Duration.ofNanos(1), 1),
				time::get, event -> {
					if (event instanceof com.example.resilient.PolicyEvent.Transition transition) {
						System.out.println("breaker " + transition.previous() + " -> " + transition.current());
					}
				});

		for (int attempt = 0; attempt < 2; attempt++) {
			try {
				breaker.execute(() -> {
					throw new IOException("simulated upstream failure");
				});
			} catch (IOException expected) {
				System.out.println("breaker observed dependency failure");
			}
		}

		try {
			breaker.execute(() -> "rejected");
			throw new AssertionError("Expected circuit rejection");
		} catch (CircuitOpenException expected) {
			require(expected.state() == CircuitBreaker.State.OPEN, "Open circuit rejection");
		}

		time.incrementAndGet();
		require("healthy".equals(breaker.execute(() -> "healthy")), "Half-open probe");
		require(breaker.snapshot().state() == CircuitBreaker.State.CLOSED, "Circuit recovery");

		var limiter = RateLimiter.of(new RateLimiter.Config(2, 2, 2), time::get, PolicyListener.noop());
		require(limiter.tryAcquire(2) && !limiter.tryAcquire(), "Token exhaustion");
		time.addAndGet(Duration.ofMillis(500).toNanos());
		require(limiter.tryAcquire() && !limiter.tryAcquire(), "Token refill");
		System.out.println("rate limiter rejected at zero and refilled one token");
	}

	private static void checkRetry(ScheduledThreadPoolExecutor timer) throws Exception {
		var retry = Retry.of(Retry.Config.fixed(3, Duration.ofMillis(10), Duration.ofSeconds(2)), timer);
		AtomicInteger attempts = new AtomicInteger();

		String value = retry.execute(() -> {
			if (attempts.incrementAndGet() < 3) {
				throw new IOException("simulated transient failure");
			}
			return "healthy";
		});
		require("healthy".equals(value) && attempts.get() == 3, "Third-attempt success");
		System.out.println("retry returned healthy on attempt " + attempts.get());

		var delayed = Retry.of(Retry.Config.fixed(3, Duration.ofSeconds(5), Duration.ofSeconds(10)), timer);
		var observed = delayed.executeAsync(() -> {
			attempts.incrementAndGet();
			return CompletableFuture.failedFuture(new IOException("simulated async failure"));
		}).toCompletableFuture();
		require(observed.cancel(true) && timer.getQueue().isEmpty(), "Scheduled retry removed");
		require(attempts.get() == 4, "Cancelled retry had no subsequent attempt");
		System.out.println("async retry cancellation removed the next attempt");
	}

	private static void checkTimeout(ScheduledThreadPoolExecutor timer) throws Exception {
		try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
			var bulkhead = Bulkhead.of(new Bulkhead.Config(1));
			var timeout = Timeout.of(new Timeout.Config(Duration.ofMillis(500)), timer, workers);
			var chain = PolicyChain.builder().add(bulkhead).add(timeout).build();

			var entered = new CountDownLatch(1);
			var interrupted = new CountDownLatch(1);
			var release = new CountDownLatch(1);

			try {
				try {
					chain.execute(() -> {
						require(Thread.currentThread().isVirtual(), "Virtual worker");
						entered.countDown();

						try {
							require(release.await(5, TimeUnit.SECONDS), "Release on time");
						} catch (InterruptedException ignored) {
							interrupted.countDown();
							require(release.await(5, TimeUnit.SECONDS), "Release after interruption");
						}
						return "late";
					});
					throw new AssertionError("Expected a timeout");
				} catch (TimeoutExceededException expected) {
					require(entered.getCount() == 0 && interrupted.await(2, TimeUnit.SECONDS), "Worker started and interrupted");
					require(bulkhead.snapshot().inFlight() == 1, "Detached task still holds capacity");

					try {
						bulkhead.execute(() -> "no capacity");
						throw new AssertionError("Expected bulkhead rejection");
					} catch (BulkheadFullException rejected) {
						System.out.println("timeout returned while the virtual worker still held the bulkhead permit");
					}
				}
			} finally {
				release.countDown();
			}

			workers.shutdown();
			require(workers.awaitTermination(3, TimeUnit.SECONDS) && bulkhead.snapshot().inFlight() == 0,
					"Bulkhead capacity released");
			System.out.println("bulkhead permit released when the worker exited");
		}
	}

	private static void require(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}
}
