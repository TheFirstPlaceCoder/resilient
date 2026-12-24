package com.example.resilient;

/** Indicates that the bulkhead is at its concurrency limit */
public final class BulkheadFullException extends RejectedCallException {
	private static final long serialVersionUID = 1L;

	BulkheadFullException() {
		super("Bulkhead has no available permits");
	}
}
