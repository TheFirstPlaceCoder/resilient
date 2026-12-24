package com.example.resilient;

/** Indicates that the circuit breaker rejected an invocation */
public final class CircuitOpenException extends RejectedCallException {
	private static final long serialVersionUID = 1L;
	/** The admission state */
	private final CircuitBreaker.State state;

	CircuitOpenException(CircuitBreaker.State state) {
		super("Circuit breaker rejected the call in " + state);
		this.state = state;
	}

	/**
	 * Returns the breaker state at admission
	 *
	 * @return open or half-open
	 */
	public CircuitBreaker.State state() {
		return state;
	}
}
