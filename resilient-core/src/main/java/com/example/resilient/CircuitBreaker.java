package com.example.resilient;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionStage;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * A count-window circuit breaker with bounded half-open probes.
 *
 * <p>Admission, accounting and state changes are serialized per instance. User code and
 * listeners run outside the lock. Open time is evaluated on admission. A state change
 * discards the accounting rights of previous in-flight calls without cancelling them
 */
public final class CircuitBreaker implements Policy {
	private static final int MAX_WINDOW_SIZE = 1_000_000;

	private final Object lock = new Object();
	private final Config config;
	private final Ticker ticker;
	private final Observations events;
	private final boolean[] window;
	private final long openNanos;

	private State state = State.CLOSED;
	private long generation;
	private long openedAt;
	private long rejected;
	private int counted;
	private int failures;
	private int cursor;
	private int activeProbes;

	private CircuitBreaker(Config config, Ticker ticker, PolicyListener listener) {
		this.config = Objects.requireNonNull(config, "config");
		this.ticker = Objects.requireNonNull(ticker, "ticker");
		this.events = new Observations(listener);

		this.window = new boolean[config.windowSize()];
		this.openNanos = config.openDuration().toNanos();
	}

	/**
	 * Creates a breaker with system time and no listener
	 *
	 * @param config the configuration
	 * @return an initially closed breaker
	 */
	public static CircuitBreaker of(Config config) {
		return of(config, Ticker.system(), PolicyListener.noop());
	}

	/**
	 * Creates a breaker with an explicit clock and listener
	 *
	 * @param config the configuration
	 * @param ticker the monotonic clock
	 * @param listener the event listener
	 * @return an initially closed breaker
	 */
	public static CircuitBreaker of(Config config, Ticker ticker, PolicyListener listener) {
		return new CircuitBreaker(config, ticker, listener);
	}

	/**
	 * Returns a consistent snapshot of the last admission or completion
	 *
	 * @return immutable accounting data
	 */
	public Snapshot snapshot() {
		synchronized (lock) {
			return new Snapshot(state, generation, counted, failures, activeProbes, rejected);
		}
	}

	@Override
	public <T> T execute(CheckedSupplier<T> operation) throws Exception {
		Objects.requireNonNull(operation, "operation");

		Ticket ticket = admit();
		long start = ticker.read();
		T value = null;
		Throwable failure = null;

		try {
			value = operation.get();
			return value;
		} catch (Exception thrown) {
			failure = CallFuture.cause(thrown);

			if (failure instanceof InterruptedException) {
				Thread.currentThread().interrupt();
			}
			if (failure instanceof Error error) {
				throw error;
			}

			throw failure instanceof Exception exception ? exception : thrown;
		} catch (Error thrown) {
			failure = thrown;
			throw thrown;
		} finally {
			Sample sample = Sample.IGNORED;
			try {
				sample = classify(value, failure);
			} finally {
				account(ticket, sample);
				events.duration(Times.elapsed(start, ticker.read()), failure);
			}
		}
	}

	@Override
	public <T> CompletionStage<T> executeAsync(Supplier<? extends CompletionStage<T>> operation) {
		Objects.requireNonNull(operation, "operation");

		Ticket ticket;
		try {
			ticket = admit();
		} catch (CircuitOpenException rejection) {
			return CallFuture.failed(rejection);
		}

		long start = ticker.read();
		CallFuture<T> source = CallFuture.start(operation);
		CallFuture<T> result = new CallFuture<>(interrupt -> {
			account(ticket, Sample.IGNORED);
			events.duration(Times.elapsed(start, ticker.read()), new CancellationException());
			source.cancel(interrupt);
		});

		source.stopped.whenComplete((unused, failure) -> result.stopped.complete(null));
		source.whenComplete((value, failure) -> {
			Sample sample;
			try {
				sample = classify(value, failure);
			} catch (RuntimeException | Error classificationFailure) {
				result.finish(null, classificationFailure, () -> account(ticket, Sample.IGNORED));
				return;
			}

			result.finish(value, failure, () -> {
				account(ticket, sample);
				events.duration(Times.elapsed(start, ticker.read()), failure);
			});
		});

		return result;
	}

	private Ticket admit() {
		Ticket ticket;
		PolicyEvent.Transition transition = null;

		synchronized (lock) {
			if (state == State.OPEN && Times.elapsed(openedAt, ticker.read()) >= openNanos) {
				transition = transitionTo(State.HALF_OPEN);
			}

			boolean canProbe = state == State.HALF_OPEN
					&& activeProbes < config.halfOpenCalls() - counted;
			ticket = new Ticket(state, generation, state == State.CLOSED || canProbe);

			if (canProbe) {
				activeProbes++;
			}
			if (!ticket.allowed()) {
				rejected++;
			}
		}

		publish(transition);
		if (!ticket.allowed()) {
			events.emit(new PolicyEvent.Rejection(PolicyEvent.RejectionReason.CIRCUIT));
			throw new CircuitOpenException(ticket.state());
		}

		return ticket;
	}

	private Sample classify(Object value, Throwable failure) {
		if (failure == null) {
			return config.ignoreResult().test(value) ? Sample.IGNORED : Sample.SUCCESS;
		}

		if (failure instanceof InterruptedException || failure instanceof CancellationException
				|| failure instanceof Error || config.ignoreFailure().test(failure)) {
			return Sample.IGNORED;
		}

		return config.recordFailure().test(failure) ? Sample.FAILURE : Sample.SUCCESS;
	}

	private void account(Ticket ticket, Sample sample) {
		PolicyEvent.Transition transition = null;

		synchronized (lock) {
			// Позднее завершение не вправе менять окно или возвращать probe-слот новой эпохи
			if (generation != ticket.generation()) {
				return;
			}

			if (state == State.HALF_OPEN) {
				activeProbes--;
				if (sample != Sample.IGNORED) {
					counted++;
					failures += sample == Sample.FAILURE ? 1 : 0;

					if (counted == config.halfOpenCalls()) {
						transition = transitionTo(thresholdReached() ? State.OPEN : State.CLOSED);
					}
				}
			} else if (sample != Sample.IGNORED) {
				recordInWindow(sample == Sample.FAILURE);
				if (counted >= config.minimumCalls() && thresholdReached()) {
					transition = transitionTo(State.OPEN);
				}
			}
		}

		publish(transition);
	}

	private void recordInWindow(boolean failure) {
		if (counted < window.length) {
			counted++;
		} else if (window[cursor]) {
			failures--;
		}

		window[cursor] = failure;
		if (failure) {
			failures++;
		}
		cursor = (cursor + 1) % window.length;
	}

	private boolean thresholdReached() {
		return 100.0 * failures / counted >= config.failureRateThreshold();
	}

	private PolicyEvent.Transition transitionTo(State next) {
		State previous = state;
		state = next;
		generation++;

		if (next == State.OPEN) {
			openedAt = ticker.read();
		} else {
			counted = 0;
			failures = 0;
			cursor = 0;
			activeProbes = 0;
		}

		return new PolicyEvent.Transition(previous, next, generation);
	}

	private void publish(PolicyEvent.Transition transition) {
		if (transition != null) {
			events.emit(transition);
		}
	}

	/** The admission states of the breaker */
	public enum State {
		/** Calls enter and counted completions update the rolling window */
		CLOSED,

		/** Calls are rejected until the open interval elapses */
		OPEN,

		/** A limited set of counted probes determines the next state */
		HALF_OPEN
	}

	/**
	 * Configuration of the rolling window and failure classification.
	 *
	 * <p>Ignored outcomes use no window space and free their probe slot. An exception
	 * that neither predicate selects counts as a success and still reaches the caller.
	 * Interruption, cancellation and errors are always ignored. Predicates must be thread-safe
	 *
	 * @param windowSize maximum counted closed calls, from 1 through 1,000,000
	 * @param minimumCalls minimum closed samples required to evaluate the threshold
	 * @param failureRateThreshold percentage at or above which the breaker opens
	 * @param openDuration positive delay before probe admission
	 * @param halfOpenCalls number of counted probes used for a half-open decision
	 * @param recordFailure predicate for counting a non-ignored exception as a failure
	 * @param ignoreFailure predicate for exceptions excluded from statistics
	 * @param ignoreResult predicate for returned values excluded from statistics
	 */
	public record Config(int windowSize, int minimumCalls, double failureRateThreshold,
			Duration openDuration, int halfOpenCalls, Predicate<? super Throwable> recordFailure,
			Predicate<? super Throwable> ignoreFailure, Predicate<Object> ignoreResult) {
		/** Validates a configuration before creating any breaker state */
		public Config {
			if (windowSize < 1 || windowSize > MAX_WINDOW_SIZE || minimumCalls < 1 || minimumCalls > windowSize
					|| halfOpenCalls < 1) {
				throw new IllegalArgumentException("Invalid circuit breaker sample counts");
			}
			if (!Double.isFinite(failureRateThreshold) || failureRateThreshold <= 0 || failureRateThreshold > 100) {
				throw new IllegalArgumentException("failureRateThreshold must be in (0, 100]");
			}

			Times.positiveNanos(openDuration, "openDuration");
			Objects.requireNonNull(recordFailure, "recordFailure");
			Objects.requireNonNull(ignoreFailure, "ignoreFailure");
			Objects.requireNonNull(ignoreResult, "ignoreResult");
		}

		/**
		 * Creates a configuration that ignores policy rejections and counts ordinary exceptions
		 *
		 * @param windowSize the closed window capacity
		 * @param minimumCalls minimum closed samples
		 * @param threshold failure-rate threshold in percent
		 * @param openDuration delay before probe admission
		 * @param halfOpenCalls number of counted probes
		 * @return the configured thresholds and default classification
		 */
		public static Config counting(int windowSize, int minimumCalls, double threshold, Duration openDuration,
				int halfOpenCalls) {
			return new Config(windowSize, minimumCalls, threshold, openDuration, halfOpenCalls,
					failure -> true, failure -> failure instanceof RejectedCallException, value -> false);
		}

		/**
		 * Returns a count window of 100, a minimum of 20 calls, a 50 percent threshold,
		 * a 30-second open interval and five probes
		 *
		 * @return the default configuration
		 */
		public static Config defaults() {
			return counting(100, 20, 50, Duration.ofSeconds(30), 5);
		}
	}

	/**
	 * Immutable breaker state and counts. Open snapshots retain the samples that opened the breaker
	 *
	 * @param state the admission state
	 * @param generation the state transition sequence
	 * @param countedCalls the current sample count
	 * @param failedCalls the current failure count
	 * @param activeProbes the number of admitted probes yet to be accounted
	 * @param rejectedCalls cumulative rejected admissions
	 */
	public record Snapshot(State state, long generation, int countedCalls, int failedCalls, int activeProbes,
			long rejectedCalls) {
	}

	private record Ticket(State state, long generation, boolean allowed) {
	}

	private enum Sample {
		SUCCESS, FAILURE, IGNORED
	}
}
