package com.example.resilient;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * A per-invocation deadline with cooperative cancellation of work owned by this library.
 *
 * <p>The scheduler and executor are caller-owned. Use an executor that dispatches on a separate
 * thread and reports submission errors. Work may continue after the deadline. Complete a caller-
 * supplied stage when its underlying operation finishes. That stage will not be cancelled by
 * this policy, since cancelling an arbitrary stage can hide work that is still in progress
 */
public final class Timeout implements Policy {
	private final Config config;
	private final ScheduledExecutorService scheduler;
	private final ExecutorService executor;
	private final Ticker ticker;
	private final Observations events;
	private final long nanos;

	private Timeout(Config config, ScheduledExecutorService scheduler, ExecutorService executor,
			Ticker ticker, PolicyListener listener) {
		this.config = Objects.requireNonNull(config, "config");
		this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
		this.executor = Objects.requireNonNull(executor, "executor");
		this.ticker = Objects.requireNonNull(ticker, "ticker");
		this.events = new Observations(listener);
		this.nanos = config.duration().toNanos();
	}

	/**
	 * Creates a timeout with caller-owned execution resources
	 *
	 * @param config the deadline configuration
	 * @param scheduler the async timer scheduler
	 * @param executor the synchronous operation executor
	 * @return the timeout policy
	 */
	public static Timeout of(Config config, ScheduledExecutorService scheduler, ExecutorService executor) {
		return of(config, scheduler, executor, Ticker.system(), PolicyListener.noop());
	}

	/**
	 * Creates a timeout with explicit execution resources, clock and listener
	 *
	 * @param config the deadline configuration
	 * @param scheduler the async timer scheduler
	 * @param executor the synchronous operation executor
	 * @param ticker the monotonic clock, advancing consistently with the scheduler
	 * @param listener the event listener
	 * @return the timeout policy
	 */
	public static Timeout of(Config config, ScheduledExecutorService scheduler, ExecutorService executor,
			Ticker ticker, PolicyListener listener) {
		return new Timeout(config, scheduler, executor, ticker, listener);
	}

	@Override
	public <T> T execute(CheckedSupplier<T> operation) throws Exception {
		Objects.requireNonNull(operation, "operation");
		if (Thread.currentThread().isInterrupted()) {
			throw new InterruptedException("Timeout caller was interrupted before dispatch");
		}

		long start = ticker.read();
		SyncTimeoutTask<T> task = new SyncTimeoutTask<>(SyncLease.capture(), () -> {
			try {
				return operation.get();
			} finally {
				if (Times.elapsed(start, ticker.read()) >= nanos) {
					throw new LocalExpiry();
				}
			}
		});

		Throwable failure = null;
		try {
			executor.execute(task);
			return task.get(Math.max(0, nanos - Times.elapsed(start, ticker.read())), TimeUnit.NANOSECONDS);
		} catch (InterruptedException interrupted) {
			failure = interrupted;
			task.cancel(true);
			Thread.currentThread().interrupt();
			throw interrupted;
		} catch (TimeoutException expired) {
			failure = expiration();
			task.cancel(true);
			throw (TimeoutExceededException) failure;
		} catch (ExecutionException wrapped) {
			failure = CallFuture.cause(wrapped);
			if (failure instanceof LocalExpiry) {
				failure = expiration();
			}
			return rethrow(failure);
		} catch (RuntimeException | Error submissionFailure) {
			failure = submissionFailure;
			task.cancel(true);
			throw submissionFailure;
		} finally {
			events.duration(Times.elapsed(start, ticker.read()), failure);
		}
	}

	@Override
	public <T> CompletionStage<T> executeAsync(Supplier<? extends CompletionStage<T>> operation) {
		Objects.requireNonNull(operation, "operation");
		return new AsyncTimeout<T>(ticker.read()).start(operation);
	}

	private TimeoutExceededException expiration() {
		events.emit(new PolicyEvent.Expiry(nanos));
		return new TimeoutExceededException(config.duration());
	}

	private static <T> T rethrow(Throwable failure) throws Exception {
		if (failure instanceof Error error) {
			throw error;
		}
		if (failure instanceof Exception exception) {
			throw exception;
		}

		throw new ExecutionException(failure);
	}

	/**
	 * A relative per-invocation deadline
	 *
	 * @param duration a positive delay representable in nanoseconds
	 */
	public record Config(Duration duration) {
		/** Validates the deadline */
		public Config {
			Times.positiveNanos(duration, "duration");
		}
	}

	private final class AsyncTimeout<T> {
		private final long start;
		private final CallFuture<T> result;

		private volatile ScheduledFuture<?> timer;
		private volatile CallFuture<T> source;

		AsyncTimeout(long start) {
			this.start = start;
			this.result = new CallFuture<>(interrupt -> {
				cancelWork(interrupt);
				events.duration(Times.elapsed(start, ticker.read()), new CancellationException());
			});
		}

		CompletionStage<T> start(Supplier<? extends CompletionStage<T>> operation) {
			try {
				timer = scheduler.schedule(this::expire, Math.max(0, nanos - Times.elapsed(start, ticker.read())),
						TimeUnit.NANOSECONDS);
			} catch (RuntimeException failure) {
				result.stopped.complete(null);
				result.finish(null, failure);
				return result;
			}

			if (result.isSettled()) {
				timer.cancel(false);
				result.stopped.complete(null);
				return result;
			}

			source = CallFuture.start(operation);
			source.stopped.whenComplete((unused, failure) -> result.stopped.complete(null));
			if (result.isSettled()) {
				source.cancel(true);
			}

			source.whenComplete((value, failure) -> {
				long elapsed = Times.elapsed(start, ticker.read());
				if (elapsed >= nanos) {
					expire();
				} else {
					result.finish(value, failure, () -> {
						timer.cancel(false);
						events.duration(elapsed, failure);
					});
				}
			});

			return result;
		}

		private void expire() {
			TimeoutExceededException failure = new TimeoutExceededException(config.duration());

			result.finish(null, failure, () -> {
				cancelWork(true);
				events.emit(new PolicyEvent.Expiry(nanos));
				events.duration(Times.elapsed(start, ticker.read()), failure);
			});
		}

		private void cancelWork(boolean interrupt) {
			ScheduledFuture<?> pending = timer;
			if (pending != null) {
				pending.cancel(false);
			}

			CallFuture<T> current = source;
			if (current != null) {
				current.cancel(interrupt);
			}
		}
	}

	private static final class LocalExpiry extends Exception {
		private static final long serialVersionUID = 1L;
	}
}
