package com.example.resilient;

import java.util.Objects;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

/**
 * A non-blocking, per-instance token bucket without a waiting queue or FIFO guarantee.
 *
 * <p>Acquisition and refill are atomic. Credit is represented in billionths of a token
 * with an integer tokens-per-second refill rate. Fractional credit carries over until
 * the bucket fills. Readings behind the last accepted tick earn no credit
 */
public final class RateLimiter implements Policy {
	private static final long UNITS_PER_TOKEN = 1_000_000_000L;

	private final Object lock = new Object();
	private final Config config;
	private final Ticker ticker;
	private final Observations events;
	private final long capacity;

	private long lastTick;
	private long credit;
	private long rejected;

	private RateLimiter(Config config, Ticker ticker, PolicyListener listener) {
		this.config = Objects.requireNonNull(config, "config");
		this.ticker = Objects.requireNonNull(ticker, "ticker");
		this.events = new Observations(listener);
		this.capacity = config.capacity() * UNITS_PER_TOKEN;
		this.credit = config.initialTokens() * UNITS_PER_TOKEN;
		this.lastTick = ticker.read();
	}

	/**
	 * Creates a token bucket using system time
	 *
	 * @param config the configuration
	 * @return the limiter initialized with the configured tokens
	 */
	public static RateLimiter of(Config config) {
		return of(config, Ticker.system(), PolicyListener.noop());
	}

	/**
	 * Creates a token bucket with an explicit clock and listener
	 *
	 * @param config the configuration
	 * @param ticker the monotonic clock
	 * @param listener the event listener
	 * @return the limiter initialized with the configured tokens
	 */
	public static RateLimiter of(Config config, Ticker ticker, PolicyListener listener) {
		return new RateLimiter(config, ticker, listener);
	}

	/**
	 * Attempts to spend a single token
	 *
	 * @return whether admission succeeded
	 */
	public boolean tryAcquire() {
		return tryAcquire(1);
	}

	/**
	 * Attempts to spend the requested tokens atomically
	 *
	 * @param permits the token cost, between one and the capacity
	 * @return whether admission succeeded
	 * @throws IllegalArgumentException if the cost is outside the supported range
	 */
	public boolean tryAcquire(int permits) {
		if (permits < 1 || permits > config.capacity()) {
			throw new IllegalArgumentException("permits must be between 1 and capacity");
		}

		long cost = permits * UNITS_PER_TOKEN;
		synchronized (lock) {
			refill();
			if (credit >= cost) {
				credit -= cost;
				return true;
			}
			rejected++;
		}

		events.emit(new PolicyEvent.Rejection(PolicyEvent.RejectionReason.RATE));
		return false;
	}

	/**
	 * Refills through the current reading and returns a consistent view of the bucket
	 *
	 * @return immutable accounting data
	 */
	public Snapshot snapshot() {
		synchronized (lock) {
			refill();
			return new Snapshot((int) (credit / UNITS_PER_TOKEN),
					(int) (credit % UNITS_PER_TOKEN), config.capacity(), rejected);
		}
	}

	@Override
	public <T> T execute(CheckedSupplier<T> operation) throws Exception {
		Objects.requireNonNull(operation, "operation");
		if (!tryAcquire()) {
			throw new RateLimitExceededException();
		}

		long start = ticker.read();
		Throwable failure = null;

		try {
			return operation.get();
		} catch (InterruptedException interrupted) {
			failure = interrupted;
			Thread.currentThread().interrupt();
			throw interrupted;
		} catch (Exception | Error thrown) {
			failure = thrown;
			throw thrown;
		} finally {
			events.duration(Times.elapsed(start, ticker.read()), failure);
		}
	}

	@Override
	public <T> CompletionStage<T> executeAsync(Supplier<? extends CompletionStage<T>> operation) {
		Objects.requireNonNull(operation, "operation");
		if (!tryAcquire()) {
			return CallFuture.failed(new RateLimitExceededException());
		}

		long start = ticker.read();
		CallFuture<T> source = CallFuture.start(operation);
		source.whenComplete((value, failure) -> events.duration(Times.elapsed(start, ticker.read()), failure));
		return source;
	}

	private void refill() {
		long now = ticker.read();
		long elapsed = now - lastTick;
		if (elapsed <= 0) {
			return;
		}

		lastTick = now;
		long room = capacity - credit;
		int rate = config.refillTokensPerSecond();
		credit += elapsed > room / rate ? room : elapsed * rate;
	}

	/**
	 * The token bucket configuration
	 *
	 * @param capacity positive maximum whole tokens
	 * @param initialTokens starting whole tokens between zero and capacity
	 * @param refillTokensPerSecond positive refill rate in whole tokens per second
	 */
	public record Config(int capacity, int initialTokens, int refillTokensPerSecond) {
		/** Validates the bucket bounds and refill rate */
		public Config {
			if (capacity < 1 || initialTokens < 0 || initialTokens > capacity || refillTokensPerSecond < 1) {
				throw new IllegalArgumentException("Invalid token bucket capacity, initial tokens or refill rate");
			}
		}
	}

	/**
	 * Token bucket credit and rejected acquisitions at a single tick
	 *
	 * @param availableTokens spendable whole tokens
	 * @param fractionalBillionths fractional token credit
	 * @param capacity maximum whole tokens
	 * @param rejectedCalls cumulative rejected acquisitions
	 */
	public record Snapshot(int availableTokens, int fractionalBillionths, int capacity, long rejectedCalls) {
	}
}
