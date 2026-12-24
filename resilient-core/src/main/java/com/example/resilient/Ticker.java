package com.example.resilient;

/**
 * Supplies readings from a monotonic clock. Only differences between readings are meaningful
 */
@FunctionalInterface
public interface Ticker {
	/**
	 * Reads the current tick
	 *
	 * @return a reading in nanoseconds, which may be negative
	 */
	long read();

	/**
	 * Returns the system monotonic clock
	 *
	 * @return a ticker backed by {@link System#nanoTime()}
	 */
	static Ticker system() {
		return System::nanoTime;
	}
}
