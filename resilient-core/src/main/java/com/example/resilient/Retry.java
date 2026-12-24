package com.example.resilient;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.DoubleSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Retries selected outcomes with bounded backoff and a budget for launching attempts.
 *
 * <p>Attempt state is local to each invocation. Async retries use the supplied scheduler.
 * They run suppliers on its threads, so suppliers should start work promptly. A cancellation
 * prevents new attempts from being admitted. An already admitted attempt may have started
 */
public final class Retry implements Policy {
	private final Config config;
	private final ScheduledExecutorService scheduler;
	private final Ticker ticker;
	private final DoubleSupplier random;
	private final Observations events;
	private final long initialNanos;
	private final long maximumNanos;
	private final long budgetNanos;

	private Retry(Config config, ScheduledExecutorService scheduler, Ticker ticker,
			DoubleSupplier random, PolicyListener listener) {
		this.config = Objects.requireNonNull(config, "config");
		this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
		this.ticker = Objects.requireNonNull(ticker, "ticker");
		this.random = Objects.requireNonNull(random, "random");
		this.events = new Observations(listener);

		this.initialNanos = config.initialDelay().toNanos();
		this.maximumNanos = config.maxDelay().toNanos();
		this.budgetNanos = config.budget().toNanos();
	}

	/**
	 * Creates a retry policy using system time and thread-local randomness
	 *
	 * @param config the attempt limits and classification
	 * @param scheduler the caller-owned scheduler for async delays
	 * @return the retry policy
	 */
	public static Retry of(Config config, ScheduledExecutorService scheduler) {
		return of(config, scheduler, Ticker.system(), () -> ThreadLocalRandom.current().nextDouble(),
				PolicyListener.noop());
	}

	/**
	 * Creates a retry policy with explicit time, randomness and observations
	 *
	 * @param config the attempt limits and classification
	 * @param scheduler the caller-owned scheduler for async delays
	 * @param ticker the monotonic clock
	 * @param random a thread-safe source of values in [0, 1)
	 * @param listener the event listener
	 * @return the retry policy
	 */
	public static Retry of(Config config, ScheduledExecutorService scheduler, Ticker ticker,
			DoubleSupplier random, PolicyListener listener) {
		return new Retry(config, scheduler, ticker, random, listener);
	}

	@Override
	public <T> T execute(CheckedSupplier<T> operation) throws Exception {
		Objects.requireNonNull(operation, "operation");
		long start = ticker.read();
		Throwable outcome = null;

		try {
			return executeAttempts(operation, start);
		} catch (InterruptedException interrupted) {
			outcome = interrupted;
			Thread.currentThread().interrupt();
			throw interrupted;
		} catch (Exception | Error failure) {
			outcome = failure;
			throw failure;
		} finally {
			events.duration(Times.elapsed(start, ticker.read()), outcome);
		}
	}

	private <T> T executeAttempts(CheckedSupplier<T> operation, long start) throws Exception {
		Exception previous = null;

		for (int attempt = 1; ; attempt++) {
			if (Thread.currentThread().isInterrupted()) {
				throw new InterruptedException("Retry caller was interrupted");
			}
			if (attempt > 1 && remaining(start) <= 0) {
				throw exhausted(attempt - 1, previous, true);
			}

			progress(PolicyEvent.RetryPhase.ATTEMPT, attempt, 0);
			T value = null;
			Exception failure = null;

			try {
				value = operation.get();
			} catch (Exception thrown) {
				Throwable cause = CallFuture.cause(thrown);
				if (cause instanceof Error error) {
					throw error;
				}
				failure = cause instanceof Exception exception ? exception : thrown;
			}

			if (!shouldRetry(value, failure)) {
				if (failure != null) {
					throw failure;
				}
				return value;
			}
			if (attempt == config.maxAttempts()) {
				throw exhausted(attempt, failure, false);
			}

			long delay = delay(attempt);
			if (delay >= remaining(start)) {
				throw exhausted(attempt, failure, true);
			}
			progress(PolicyEvent.RetryPhase.RETRY, attempt, delay);
			long remaining = remaining(start);
			if (delay >= remaining) {
				throw exhausted(attempt, failure, true);
			}

			TimeUnit.NANOSECONDS.sleep(delay);
			previous = failure;
		}
	}

	@Override
	public <T> CompletionStage<T> executeAsync(Supplier<? extends CompletionStage<T>> operation) {
		Objects.requireNonNull(operation, "operation");

		AsyncRetry<T> execution = new AsyncRetry<>(operation, ticker.read());
		execution.attempt(1, null);
		return execution.result;
	}

	private boolean shouldRetry(Object value, Throwable failure) {
		if (failure == null) {
			return config.retryResult().test(value);
		}

		return !(failure instanceof InterruptedException || failure instanceof CancellationException
				|| failure instanceof Error) && config.retryFailure().test(failure);
	}

	private long remaining(long start) {
		return budgetNanos - Times.elapsed(start, ticker.read());
	}

	private long delay(int attempt) {
		if (initialNanos == 0) {
			return 0;
		}

		double delay = Math.min(maximumNanos, initialNanos * Math.pow(config.multiplier(), attempt - 1.0));
		if (config.jitter() == 0) {
			return Math.min(maximumNanos, (long) delay);
		}

		double sample = random.getAsDouble();
		if (!(sample >= 0 && sample < 1)) {
			throw new IllegalArgumentException("Retry random source must return a value in [0, 1)");
		}

		return Math.min(maximumNanos, (long) (delay * (1 + (2 * sample - 1) * config.jitter())));
	}

	private RuntimeException exhausted(int attempt, Throwable failure, boolean budget) {
		progress(PolicyEvent.RetryPhase.EXHAUSTED, attempt, 0);
		return exhaustion(attempt, failure, budget);
	}

	private static RuntimeException exhaustion(int attempt, Throwable failure, boolean budget) {
		return budget ? new RetryBudgetExceededException(attempt, failure) : new RetryExhaustedException(attempt, failure);
	}

	private void progress(PolicyEvent.RetryPhase phase, int attempt, long delay) {
		events.emit(new PolicyEvent.RetryProgress(phase, attempt, delay));
	}

	/**
	 * Attempt limits, backoff and classification predicates.
	 *
	 * <p>The budget constrains the start of later attempts. An admitted attempt may finish after
	 * the budget. Eligible failures on the last attempt become {@link RetryExhaustedException}.
	 * For a result-predicate match the exhaustion exception has no cause. Predicates must be thread-safe
	 *
	 * @param maxAttempts maximum attempts including the first call
	 * @param initialDelay non-negative initial delay
	 * @param maxDelay non-negative cap at least as high as the initial delay
	 * @param multiplier finite exponential multiplier of at least one
	 * @param jitter fraction from zero through one applied to the bounded exponential delay
	 * @param budget positive elapsed limit for launching subsequent attempts
	 * @param retryFailure predicate for retryable exceptions
	 * @param retryResult predicate for retryable values
	 */
	public record Config(int maxAttempts, Duration initialDelay, Duration maxDelay, double multiplier, double jitter,
			Duration budget, Predicate<? super Throwable> retryFailure, Predicate<Object> retryResult) {
		/** Validates attempt counts, representable durations and backoff parameters */
		public Config {
			long initial = Times.nonNegativeNanos(initialDelay, "initialDelay");
			long maximum = Times.nonNegativeNanos(maxDelay, "maxDelay");
			Times.positiveNanos(budget, "budget");

			if (maxAttempts < 1 || maximum < initial || !Double.isFinite(multiplier) || multiplier < 1
					|| !Double.isFinite(jitter) || jitter < 0 || jitter > 1) {
				throw new IllegalArgumentException("Invalid retry attempts, backoff or jitter");
			}

			Objects.requireNonNull(retryFailure, "retryFailure");
			Objects.requireNonNull(retryResult, "retryResult");
		}

		/**
		 * Creates a fixed backoff with the default exception classification
		 *
		 * @param attempts maximum attempts including the first
		 * @param delay delay between attempts
		 * @param budget time budget for starting further attempts
		 * @return the configured fixed backoff
		 */
		public static Config fixed(int attempts, Duration delay, Duration budget) {
			return new Config(attempts, delay, delay, 1, 0, budget, Config::defaultFailure, value -> false);
		}

		/**
		 * Returns three attempts, a 100 ms initial delay, a one-second cap, multiplier two,
		 * 20 percent jitter, and a 30-second budget. Rejected calls are excluded by default
		 *
		 * @return the default retry policy configuration
		 */
		public static Config defaults() {
			return new Config(3, Duration.ofMillis(100), Duration.ofSeconds(1), 2, 0.2,
					Duration.ofSeconds(30), Config::defaultFailure, value -> false);
		}

		private static boolean defaultFailure(Throwable failure) {
			return failure instanceof Exception && !(failure instanceof RejectedCallException);
		}
	}

	private final class AsyncRetry<T> {
		private final Object dispatch = new Object();
		private final Supplier<? extends CompletionStage<T>> operation;
		private final long start;
		private final AtomicLong unsettledWork = new AtomicLong(1);
		private final CallFuture<T> result;

		private ScheduledFuture<?> pending;
		private volatile CallFuture<T> current;

		AsyncRetry(Supplier<? extends CompletionStage<T>> operation, long start) {
			this.operation = operation;
			this.start = start;
			this.result = new CallFuture<>(this::cancel);
		}

		void attempt(int number, Throwable previous) {
			boolean expired;

			synchronized (dispatch) {
				pending = null;
				if (result.isSettled()) {
					return;
				}

				expired = number > 1 && remaining(start) <= 0;
				if (!expired) {
					unsettledWork.incrementAndGet();
				}
			}

			if (expired) {
				finishExhausted(number - 1, previous, true);
				return;
			}

			progress(PolicyEvent.RetryPhase.ATTEMPT, number, 0);
			if (result.isSettled()) {
				workStopped();
				return;
			}

			CallFuture<T> call = CallFuture.start(operation);
			current = call;
			call.stopped.whenComplete((unused, failure) -> workStopped());

			if (result.isSettled()) {
				call.cancel(true);
			}
			call.whenComplete((value, failure) -> decide(number, value, failure));
		}

		private void decide(int attempt, T value, Throwable failure) {
			if (result.isSettled()) {
				return;
			}

			try {
				if (!shouldRetry(value, failure)) {
					finish(value, failure);
				} else if (attempt == config.maxAttempts()) {
					finishExhausted(attempt, failure, false);
				} else {
					schedule(attempt, failure);
				}
			} catch (RuntimeException | Error decisionFailure) {
				finish(null, decisionFailure);
			}
		}

		private void schedule(int attempt, Throwable failure) {
			long delay = delay(attempt);

			if (delay < remaining(start)) {
				progress(PolicyEvent.RetryPhase.RETRY, attempt, delay);

				synchronized (dispatch) {
					if (result.isSettled()) {
						return;
					}
					if (delay < remaining(start)) {
						pending = scheduler.schedule(() -> attempt(attempt + 1, failure), delay, TimeUnit.NANOSECONDS);
						return;
					}
				}
			}

			finishExhausted(attempt, failure, true);
		}

		private void finish(T value, Throwable failure) {
			result.finish(value, failure, () -> {
				workStopped();
				events.duration(Times.elapsed(start, ticker.read()), failure);
			});
		}

		private void finishExhausted(int attempt, Throwable cause, boolean budget) {
			RuntimeException failure = exhaustion(attempt, cause, budget);

			result.finish(null, failure, () -> {
				workStopped();
				progress(PolicyEvent.RetryPhase.EXHAUSTED, attempt, 0);
				events.duration(Times.elapsed(start, ticker.read()), failure);
			});
		}

		private void cancel(boolean interrupt) {
			ScheduledFuture<?> task;

			synchronized (dispatch) {
				task = pending;
				pending = null;
			}

			if (task != null) {
				task.cancel(false);
			}
			workStopped();

			CallFuture<T> call = current;
			if (call != null) {
				call.cancel(interrupt);
			}

			events.duration(Times.elapsed(start, ticker.read()), new CancellationException());
		}

		private void workStopped() {
			if (unsettledWork.decrementAndGet() == 0) {
				result.stopped.complete(null);
			}
		}
	}
}
