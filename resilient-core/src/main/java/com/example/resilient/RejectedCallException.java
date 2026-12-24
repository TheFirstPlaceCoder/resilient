package com.example.resilient;

/**
 * Indicates that a policy refused to start an invocation
 */
public sealed abstract class RejectedCallException extends RuntimeException
		permits CircuitOpenException, RateLimitExceededException, BulkheadFullException {
	private static final long serialVersionUID = 1L;

	RejectedCallException(String message) {
		super(message, null, false, false);
	}
}
