package com.example.resilient;

import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

/**
 * A per-instance bound on in-flight operations with fail-fast admission and no FIFO guarantee.
 *
 * <p>Observer cancellation and library timeouts preserve capacity until the tracked
 * underlying work finishes. A caller-supplied stage represents actual completion.
 * A stage that supports neither callback registration nor conversion is treated as an
 * invalid operation and releases its slot
 */
public final class Bulkhead implements Policy {
	private final Object lock = new Object();
	private final int limit;
	private final Ticker ticker;
	private final Observations events;

	private int inFlight;
	private long rejected;

	private Bulkhead(Config config, Ticker ticker, PolicyListener listener) {
		this.limit = Objects.requireNonNull(config, "config").maxConcurrentCalls();
		this.ticker = Objects.requireNonNull(ticker, "ticker");
		this.events = new Observations(listener);
	}

	/**
	 * Creates a bulkhead with no listener
	 *
	 * @param config the configuration
	 * @return an empty bulkhead
	 */
	public static Bulkhead of(Config config) {
		return of(config, Ticker.system(), PolicyListener.noop());
	}

	/**
	 * Creates a bulkhead with an explicit clock and listener
	 *
	 * @param config the configuration
	 * @param ticker the clock used for elapsed time observations
	 * @param listener the event listener
	 * @return an empty bulkhead
	 */
	public static Bulkhead of(Config config, Ticker ticker, PolicyListener listener) {
		return new Bulkhead(config, ticker, listener);
	}

	/**
	 * Returns a consistent view of capacity and rejections
	 *
	 * @return immutable accounting data
	 */
	public Snapshot snapshot() {
		synchronized (lock) {
			return new Snapshot(inFlight, limit, rejected);
		}
	}

	@Override
	public <T> T execute(CheckedSupplier<T> operation) throws Exception {
		Objects.requireNonNull(operation, "operation");
		if (!acquire()) {
			throw rejected();
		}

		SyncLease lease = new SyncLease(this::release);
		long start = ticker.read();
		Throwable failure = null;

		try {
			return SyncLease.run(lease, operation);
		} catch (InterruptedException interrupted) {
			failure = interrupted;
			Thread.currentThread().interrupt();
			throw interrupted;
		} catch (Exception | Error thrown) {
			failure = thrown;
			throw thrown;
		} finally {
			SyncLease.release(lease);
			events.duration(Times.elapsed(start, ticker.read()), failure);
		}
	}

	@Override
	public <T> CompletionStage<T> executeAsync(Supplier<? extends CompletionStage<T>> operation) {
		Objects.requireNonNull(operation, "operation");
		if (!acquire()) {
			return CallFuture.failed(rejected());
		}

		long start = ticker.read();
		CallFuture<T> source = CallFuture.start(operation);
		CallFuture<T> result = new CallFuture<>(interrupt -> {
			events.duration(Times.elapsed(start, ticker.read()), new CancellationException());
			source.cancel(interrupt);
		});

		source.stopped.whenComplete((unused, failure) -> {
			release();
			result.stopped.complete(null);
		});
		source.whenComplete((value, failure) -> result.finish(value, failure,
				() -> events.duration(Times.elapsed(start, ticker.read()), failure)));

		return result;
	}

	private boolean acquire() {
		synchronized (lock) {
			if (inFlight == limit) {
				rejected++;
				return false;
			}

			inFlight++;
			return true;
		}
	}

	private void release() {
		synchronized (lock) {
			inFlight--;
		}
	}

	private BulkheadFullException rejected() {
		events.emit(new PolicyEvent.Rejection(PolicyEvent.RejectionReason.BULKHEAD));
		return new BulkheadFullException();
	}

	/**
	 * The per-instance capacity
	 *
	 * @param maxConcurrentCalls the positive number of in-flight operations permitted
	 */
	public record Config(int maxConcurrentCalls) {
		/** Validates the capacity */
		public Config {
			if (maxConcurrentCalls < 1) {
				throw new IllegalArgumentException("maxConcurrentCalls must be positive");
			}
		}

		/**
		 * Returns a capacity of 16
		 *
		 * @return the default configuration
		 */
		public static Config defaults() {
			return new Config(16);
		}
	}

	/**
	 * Bulkhead usage at the time of observation
	 *
	 * @param inFlight held permits, including detached work
	 * @param maxConcurrentCalls the configured capacity
	 * @param rejectedCalls cumulative rejected admissions
	 */
	public record Snapshot(int inFlight, int maxConcurrentCalls, long rejectedCalls) {
	}
}
