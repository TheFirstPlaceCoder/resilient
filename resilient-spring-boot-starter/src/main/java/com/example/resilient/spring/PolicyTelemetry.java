package com.example.resilient.spring;

import com.example.resilient.Policy;
import com.example.resilient.PolicyListener;

/**
 * Supplies listeners and optional state binding for named policies
 */
@FunctionalInterface
public interface PolicyTelemetry {
	/**
	 * Selects the listener for a policy before it is constructed
	 *
	 * @param name the configured policy name
	 * @param type the policy implementation class
	 * @return the policy listener
	 */
	PolicyListener listener(String name, Class<? extends Policy> type);

	/**
	 * Observes the fully constructed policy once during registry creation
	 *
	 * @param name the configured policy name
	 * @param policy the new policy
	 */
	default void bind(String name, Policy policy) {
	}
}
