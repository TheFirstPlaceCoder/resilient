package com.example.resilient;

/** Indicates that the token bucket has insufficient credit */
public final class RateLimitExceededException extends RejectedCallException {
	private static final long serialVersionUID = 1L;

	RateLimitExceededException() {
		super("Rate limiter has insufficient tokens");
	}
}
