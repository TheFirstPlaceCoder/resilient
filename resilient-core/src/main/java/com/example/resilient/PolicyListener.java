package com.example.resilient;

/**
 * Observes policy events on the thread that produces them.
 *
 * <p>Callbacks run outside policy locks. They may run concurrently or reenter a policy.
 * Keep callbacks short to avoid delaying the caller or scheduler
 */
@FunctionalInterface
public interface PolicyListener {
	/**
	 * Receives a policy event
	 *
	 * @param event the event to observe
	 */
	void onEvent(PolicyEvent event);

	/**
	 * Returns a listener that discards events
	 *
	 * @return a no-op listener
	 */
	static PolicyListener noop() {
		return Observations.NOOP;
	}
}
