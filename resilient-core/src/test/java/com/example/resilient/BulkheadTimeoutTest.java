package com.example.resilient;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Test;

@org.junit.jupiter.api.Timeout(10)
class BulkheadTimeoutTest {
	@Test
	void shouldReleaseAfterSynchronousAndAsynchronousFailures() throws Exception {
		Bulkhead bulkhead = Bulkhead.of(new Bulkhead.Config(1));

		assertThrows(IOException.class, () -> bulkhead.execute(() -> { throw new IOException(); }));
		AssertionError fatal = new AssertionError();
		assertSame(fatal, assertThrows(AssertionError.class, () -> bulkhead.execute(() -> { throw fatal; })));

		assertThrows(CompletionException.class, () -> bulkhead.executeAsync(() -> { throw new IllegalStateException(); })
				.toCompletableFuture().join());
		var absent = assertThrows(CompletionException.class, () -> bulkhead.executeAsync(() -> null)
				.toCompletableFuture().join());
		assertInstanceOf(NullPointerException.class, absent.getCause());
		assertThrows(CompletionException.class, () -> bulkhead.executeAsync(() -> CompletableFuture.failedFuture(
				new CompletionException(new IOException()))).toCompletableFuture().join());

		assertEquals("available", bulkhead.execute(() -> "available"));
		assertEquals(0, bulkhead.snapshot().inFlight());
	}

	@Test
	void shouldFallBackToASupportedCompletionCallbackAndRejectBrokenStages() {
		Bulkhead bulkhead = Bulkhead.of(new Bulkhead.Config(1));
		var raw = new CompletableFuture<String>();
		var observed = bulkhead.executeAsync(() -> stageWithoutDirectCallback(raw)).toCompletableFuture();
		assertEquals(1, bulkhead.snapshot().inFlight());
		raw.complete("ok");
		assertEquals("ok", observed.join());

		var failure = assertThrows(CompletionException.class, () -> bulkhead
				.executeAsync(() -> stageWithoutDirectCallback(null)).toCompletableFuture().join());
		assertInstanceOf(UnsupportedOperationException.class, failure.getCause());
		assertEquals(1, failure.getCause().getSuppressed().length);
		assertEquals(0, bulkhead.snapshot().inFlight());
	}

	@Test
	void shouldHoldAsyncCapacityAfterObserverCancellationAndTimeout() {
		ManualTime time = new ManualTime();
		Bulkhead bulkhead = Bulkhead.of(new Bulkhead.Config(1));
		Timeout timeout = Timeout.of(new Timeout.Config(Duration.ofNanos(5)), time, time, time, PolicyListener.noop());
		PolicyChain chain = PolicyChain.builder().add(bulkhead).add(timeout).build();

		var raw = new CompletableFuture<String>();
		var observer = chain.executeAsync(() -> raw).toCompletableFuture();
		time.advance(Duration.ofNanos(5));
		var failure = assertInstanceOf(TimeoutExceededException.class,
				assertThrows(CompletionException.class, observer::join).getCause());
		assertEquals(Duration.ofNanos(5), failure.timeout());
		assertEquals(1, bulkhead.snapshot().inFlight());
		assertFalse(raw.isDone());

		assertInstanceOf(BulkheadFullException.class, assertThrows(CompletionException.class,
				() -> chain.executeAsync(() -> CompletableFuture.completedFuture("no")).toCompletableFuture().join()).getCause());
		raw.complete("late");
		assertEquals(0, bulkhead.snapshot().inFlight());

		var another = new CompletableFuture<String>();
		var cancelled = chain.executeAsync(() -> another).toCompletableFuture();
		assertTrue(cancelled.cancel(true));
		assertTrue(cancelled.cancel(true));
		assertEquals(0, time.pending());
		assertEquals(1, bulkhead.snapshot().inFlight());

		another.cancel(false);
		assertEquals(0, bulkhead.snapshot().inFlight());
	}

	@Test
	void shouldCleanUpTimersOnSuccessFailureAndLateCompletion() {
		ManualTime time = new ManualTime();
		Timeout timeout = Timeout.of(new Timeout.Config(Duration.ofNanos(5)), time, time, time, PolicyListener.noop());
		var complete = new CompletableFuture<String>();
		var observer = timeout.executeAsync(() -> complete).toCompletableFuture();
		complete.complete("ok");
		assertEquals("ok", observer.join());
		assertEquals(0, time.pending());

		var original = new IllegalArgumentException();
		var failed = timeout.executeAsync(() -> CompletableFuture.failedFuture(new CompletionException(original)))
				.toCompletableFuture();
		assertSame(original, assertThrows(CompletionException.class, failed::join).getCause());
		assertEquals(0, time.pending());

		var late = new CompletableFuture<String>();
		var lateResult = timeout.executeAsync(() -> late).toCompletableFuture();
		time.jump(Duration.ofNanos(5));
		late.complete("too late");
		assertInstanceOf(TimeoutExceededException.class,
				assertThrows(CompletionException.class, lateResult::join).getCause());
		assertEquals(0, time.pending());
		assertFalse(time.isShutdown());

		time.shutdown();
		assertInstanceOf(RejectedExecutionException.class, assertThrows(CompletionException.class,
				() -> timeout.executeAsync(() -> CompletableFuture.completedFuture("no")).toCompletableFuture().join()).getCause());
	}

	@Test
	void shouldCancelQueuedSynchronousWorkAndReleasePermit() {
		ManualTime executor = new ManualTime();
		Bulkhead bulkhead = Bulkhead.of(new Bulkhead.Config(1));
		Timeout timeout = Timeout.of(new Timeout.Config(Duration.ofNanos(1)), executor, executor,
				executor, PolicyListener.noop());
		var chain = PolicyChain.builder().add(bulkhead).add(timeout).build();
		AtomicBoolean invoked = new AtomicBoolean();
		assertThrows(TimeoutExceededException.class, () -> chain.execute(() -> invoked.getAndSet(true)));
		executor.advance(Duration.ZERO);
		assertFalse(invoked.get());
		assertEquals(0, bulkhead.snapshot().inFlight());
		executor.shutdown();
		assertThrows(RejectedExecutionException.class, () -> chain.execute(() -> "no"));
		assertEquals(0, bulkhead.snapshot().inFlight());
	}

	@Test
	void shouldKeepNestedBulkheadsUntilInterruptIgnoringVirtualThreadFinishes() throws Exception {
		try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor();
				ExecutorService callers = Executors.newVirtualThreadPerTaskExecutor()) {
			ManualTime timer = new ManualTime();
			Bulkhead outer = Bulkhead.of(new Bulkhead.Config(1));
			Bulkhead inner = Bulkhead.of(new Bulkhead.Config(1));
			Timeout timeout = Timeout.of(new Timeout.Config(Duration.ofMillis(700)), timer, workers);
			var chain = PolicyChain.builder().add(outer).add(inner).add(timeout).build();
			CountDownLatch entered = new CountDownLatch(1);
			CountDownLatch interrupted = new CountDownLatch(1);
			CountDownLatch release = new CountDownLatch(1);
			try {
				var caller = callers.submit(() -> chain.execute(() -> {
					assertTrue(Thread.currentThread().isVirtual());
					entered.countDown();
					try {
						await(release);
					} catch (InterruptedException ignored) {
						interrupted.countDown();
						await(release);
					}
					return "late";
				}));
				await(entered);
				var expiry = assertThrows(ExecutionException.class, () -> caller.get(3, TimeUnit.SECONDS));
				assertInstanceOf(TimeoutExceededException.class, expiry.getCause());
				await(interrupted);
				assertEquals(1, outer.snapshot().inFlight());
				assertEquals(1, inner.snapshot().inFlight());
				assertThrows(BulkheadFullException.class, () -> chain.execute(() -> "no"));
			} finally {
				release.countDown();
			}
			workers.shutdown();
			assertTrue(workers.awaitTermination(3, TimeUnit.SECONDS));
			assertEquals(0, outer.snapshot().inFlight());
			assertEquals(0, inner.snapshot().inFlight());
		}
	}

	@Test
	void shouldPreserveSynchronousWorkerFailureAndCallerInterrupt() throws Exception {
		try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor()) {
			Timeout timeout = Timeout.of(new Timeout.Config(Duration.ofSeconds(2)), new ManualTime(), workers);
			assertTrue(timeout.execute(() -> Thread.currentThread().isVirtual()));
			IOException original = new IOException("worker");
			assertSame(original, assertThrows(IOException.class, () -> timeout.execute(() -> { throw original; })));
			Thread.currentThread().interrupt();
			try {
				assertThrows(InterruptedException.class, () -> timeout.execute(() -> {
					throw new AssertionError("An interrupted caller should not dispatch work");
				}));
				assertTrue(Thread.currentThread().isInterrupted());
			} finally {
				Thread.interrupted();
			}
			assertFalse(workers.isShutdown());
		}
	}

	@Test
	void shouldInterruptActiveWorkerAndRestoreCallerInterrupt() throws Exception {
		try (ExecutorService workers = Executors.newVirtualThreadPerTaskExecutor()) {
			Timeout timeout = Timeout.of(new Timeout.Config(Duration.ofSeconds(5)), new ManualTime(), workers);
			CountDownLatch entered = new CountDownLatch(1);
			CountDownLatch workerInterrupted = new CountDownLatch(1);
			CountDownLatch release = new CountDownLatch(1);
			var preserved = new CompletableFuture<Boolean>();
			Thread caller = Thread.ofVirtual().start(() -> {
				try {
					timeout.execute(() -> {
						entered.countDown();
						try {
							await(release);
						} catch (InterruptedException interrupted) {
							workerInterrupted.countDown();
							throw interrupted;
						}
						return null;
					});
					preserved.complete(false);
				} catch (InterruptedException interrupted) {
					preserved.complete(Thread.currentThread().isInterrupted());
				} catch (Exception failure) {
					preserved.completeExceptionally(failure);
				}
			});
			try {
				await(entered);
				caller.interrupt();
				assertTrue(preserved.get(3, TimeUnit.SECONDS));
				await(workerInterrupted);
			} finally {
				release.countDown();
			}
			assertTrue(caller.join(Duration.ofSeconds(3)));
		}
	}

	private static void await(CountDownLatch latch) throws InterruptedException {
		assertTrue(latch.await(3, TimeUnit.SECONDS), "Timed out waiting for fixture");
	}

	@SuppressWarnings("unchecked")
	private static CompletionStage<String> stageWithoutDirectCallback(CompletableFuture<String> fallback) {
		return (CompletionStage<String>) Proxy.newProxyInstance(CompletionStage.class.getClassLoader(),
				new Class<?>[] {CompletionStage.class}, (proxy, method, args) -> {
					if (method.getName().equals("toCompletableFuture") && fallback != null) {
						return fallback;
					}
					throw new UnsupportedOperationException(method.getName());
				});
	}
}
