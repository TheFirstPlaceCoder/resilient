package com.example.resilient;

import java.time.Duration;

/** Indicates expiration of an invocation deadline */
public final class TimeoutExceededException extends RuntimeException {
	private static final long serialVersionUID = 1L;
	/** The configured deadline */
	private final Duration timeout;

	TimeoutExceededException(Duration timeout) {
		super("Invocation exceeded " + timeout);
		this.timeout = timeout;
	}

	/**
	 * Returns the configured timeout
	 *
	 * @return the deadline relative to the beginning of the invocation
	 */
	public Duration timeout() {
		return timeout;
	}
}
