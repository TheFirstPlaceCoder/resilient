package com.example.resilient;

/**
 * An immutable policy observation with bounded event and outcome values
 */
public sealed interface PolicyEvent {
	/**
	 * A successful breaker state transition. Delivery can interleave across threads
	 *
	 * @param previous the state before the transition
	 * @param current the state after the transition
	 * @param generation the generation assigned by the breaker
	 */
	record Transition(CircuitBreaker.State previous, CircuitBreaker.State current, long generation)
			implements PolicyEvent {
	}

	/**
	 * A retry lifecycle observation
	 *
	 * @param phase the phase of the attempt
	 * @param attempt the one-based attempt number
	 * @param delayNanos the selected delay before retry, or zero for other phases
	 */
	record RetryProgress(RetryPhase phase, int attempt, long delayNanos) implements PolicyEvent {
	}

	/** The observable phases of a retry sequence */
	enum RetryPhase {
		/** An attempt was admitted */
		ATTEMPT,

		/** A subsequent attempt was planned */
		RETRY,

		/** An attempt limit or budget ended the sequence */
		EXHAUSTED
	}

	/**
	 * An invocation rejected before running the operation
	 *
	 * @param reason the admission resource that refused the call
	 */
	record Rejection(RejectionReason reason) implements PolicyEvent {
	}

	/** The policy that refused admission */
	enum RejectionReason {
		/** The breaker is open or has no probe slots */
		CIRCUIT,

		/** The token bucket has insufficient credit */
		RATE,

		/** The bulkhead has no available capacity */
		BULKHEAD
	}

	/**
	 * An expired timeout
	 *
	 * @param timeoutNanos the configured deadline relative to admission
	 */
	record Expiry(long timeoutNanos) implements PolicyEvent {
	}

	/**
	 * An observation of elapsed execution time
	 *
	 * @param elapsedNanos monotonic elapsed time before observation
	 * @param outcome the outcome seen by the policy
	 */
	record Duration(long elapsedNanos, Outcome outcome) implements PolicyEvent {
	}

	/** The observed outcomes of admitted executions */
	enum Outcome {
		/** Value completion */
		SUCCESS,

		/** Exceptional completion */
		FAILURE,

		/** Cancellation or interruption */
		CANCELLED,

		/** Expiry of a timeout */
		TIMEOUT
	}
}
