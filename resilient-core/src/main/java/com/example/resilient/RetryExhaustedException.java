package com.example.resilient;

/** Indicates that a retryable outcome used the last permitted attempt */
public final class RetryExhaustedException extends RuntimeException {
	private static final long serialVersionUID = 1L;
	/** The number of attempts made */
	private final int attempts;

	RetryExhaustedException(int attempts, Throwable cause) {
		super("Retry exhausted after " + attempts + " attempts", cause);
		this.attempts = attempts;
	}

	/**
	 * Returns the number of attempts used
	 *
	 * @return the attempt count
	 */
	public int attempts() {
		return attempts;
	}
}
