package com.example.resilient.spring;

import java.util.Map;
import java.util.NoSuchElementException;
import java.util.regex.Pattern;

import com.example.resilient.Bulkhead;
import com.example.resilient.CircuitBreaker;
import com.example.resilient.RateLimiter;
import com.example.resilient.Retry;
import com.example.resilient.Timeout;

/**
 * Immutable index of shared named policies. Policy instances retain their own mutable state
 *
 * @param circuitBreakers named circuit breaker policies
 * @param retries named retry policies
 * @param rateLimiters named token bucket policies
 * @param bulkheads named bulkhead policies
 * @param timeouts named timeout policies
 */
public record PolicyRegistry(Map<String, CircuitBreaker> circuitBreakers,
		Map<String, Retry> retries,
		Map<String, RateLimiter> rateLimiters,
		Map<String, Bulkhead> bulkheads,
		Map<String, Timeout> timeouts) {
	private static final Pattern NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_.-]{0,63}");

	/** Validates names and copies the maps */
	public PolicyRegistry {
		circuitBreakers = validated(circuitBreakers);
		retries = validated(retries);
		rateLimiters = validated(rateLimiters);
		bulkheads = validated(bulkheads);
		timeouts = validated(timeouts);
	}

	/**
	 * Looks up a configured circuit breaker
	 *
	 * @param name the policy name
	 * @return the shared policy instance
	 * @throws NoSuchElementException if the policy is absent
	 */
	public CircuitBreaker circuitBreaker(String name) {
		return require(circuitBreakers, name);
	}

	/**
	 * Looks up a configured retry
	 *
	 * @param name the policy name
	 * @return the shared policy instance
	 * @throws NoSuchElementException if the policy is absent
	 */
	public Retry retry(String name) {
		return require(retries, name);
	}

	/**
	 * Looks up a configured rate limiter
	 *
	 * @param name the policy name
	 * @return the shared policy instance
	 * @throws NoSuchElementException if the policy is absent
	 */
	public RateLimiter rateLimiter(String name) {
		return require(rateLimiters, name);
	}

	/**
	 * Looks up a configured bulkhead
	 *
	 * @param name the policy name
	 * @return the shared policy instance
	 * @throws NoSuchElementException if the policy is absent
	 */
	public Bulkhead bulkhead(String name) {
		return require(bulkheads, name);
	}

	/**
	 * Looks up a configured timeout
	 *
	 * @param name the policy name
	 * @return the shared policy instance
	 * @throws NoSuchElementException if the policy is absent
	 */
	public Timeout timeout(String name) {
		return require(timeouts, name);
	}

	static <T> Map<String, T> validated(Map<String, T> values) {
		Map<String, T> copy = Map.copyOf(values);
		for (String name : copy.keySet()) {
			if (!NAME.matcher(name).matches()) {
				throw new IllegalArgumentException("Invalid Resilient policy name: " + name);
			}
		}
		return copy;
	}

	private static <T> T require(Map<String, T> values, String name) {
		T policy = values.get(name);
		if (policy == null) {
			throw new NoSuchElementException("No policy named " + name);
		}
		return policy;
	}
}
