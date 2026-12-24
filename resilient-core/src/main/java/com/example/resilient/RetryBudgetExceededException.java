package com.example.resilient;

/** Indicates that the retry budget could not accommodate another attempt */
public final class RetryBudgetExceededException extends RuntimeException {
	private static final long serialVersionUID = 1L;
	/** The number of attempts made */
	private final int attempts;

	RetryBudgetExceededException(int attempts, Throwable cause) {
		super("Retry budget ended after " + attempts + " attempts", cause);
		this.attempts = attempts;
	}

	/**
	 * Returns the number of attempts started before the budget ended
	 *
	 * @return the attempt count
	 */
	public int attempts() {
		return attempts;
	}
}
