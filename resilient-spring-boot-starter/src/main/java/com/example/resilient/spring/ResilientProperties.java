package com.example.resilient.spring;

import java.time.Duration;
import java.util.Map;

import com.example.resilient.Bulkhead;
import com.example.resilient.CircuitBreaker;
import com.example.resilient.RateLimiter;
import com.example.resilient.Retry;
import com.example.resilient.Timeout;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * External configuration for the default policy registry
 *
 * @param circuitBreakers named circuit breaker settings
 * @param retries named retry settings
 * @param rateLimiters named token bucket settings
 * @param bulkheads named bulkhead settings
 * @param timeouts named timeout settings
 */
@ConfigurationProperties(prefix = "resilient", ignoreUnknownFields = false)
public record ResilientProperties(Map<String, Circuit> circuitBreakers,
		Map<String, Retries> retries,
		Map<String, Rate> rateLimiters,
		Map<String, Isolation> bulkheads,
		Map<String, Deadline> timeouts) {
	/** Copies named settings into immutable maps */
	public ResilientProperties {
		circuitBreakers = circuitBreakers == null ? Map.of() : PolicyRegistry.validated(circuitBreakers);
		retries = retries == null ? Map.of() : PolicyRegistry.validated(retries);
		rateLimiters = rateLimiters == null ? Map.of() : PolicyRegistry.validated(rateLimiters);
		bulkheads = bulkheads == null ? Map.of() : PolicyRegistry.validated(bulkheads);
		timeouts = timeouts == null ? Map.of() : PolicyRegistry.validated(timeouts);
	}

	/**
	 * Circuit breaker settings with local application defaults
	 *
	 * @param windowSize closed window capacity
	 * @param minimumCalls minimum closed samples
	 * @param threshold failure percentage threshold
	 * @param openDuration open interval
	 * @param halfOpenCalls counted probes
	 */
	public record Circuit(@DefaultValue("100") int windowSize,
			@DefaultValue("20") int minimumCalls,
			@DefaultValue("50") double threshold,
			@DefaultValue("30s") Duration openDuration,
			@DefaultValue("5") int halfOpenCalls) {
		CircuitBreaker.Config config() {
			return CircuitBreaker.Config.counting(windowSize, minimumCalls, threshold, openDuration, halfOpenCalls);
		}
	}

	/**
	 * Retry settings with local application defaults
	 *
	 * @param maxAttempts maximum attempts including the first
	 * @param initialDelay initial backoff delay
	 * @param maxDelay backoff cap
	 * @param multiplier exponential multiplier
	 * @param jitter jitter fraction
	 * @param budget launch budget
	 */
	public record Retries(@DefaultValue("3") int maxAttempts,
			@DefaultValue("100ms") Duration initialDelay,
			@DefaultValue("1s") Duration maxDelay,
			@DefaultValue("2") double multiplier,
			@DefaultValue("0.2") double jitter,
			@DefaultValue("30s") Duration budget) {
		Retry.Config config() {
			return new Retry.Config(maxAttempts, initialDelay, maxDelay, multiplier, jitter,
					budget, Retry.Config.defaults().retryFailure(), value -> false);
		}
	}

	/**
	 * Token bucket settings with local application defaults
	 *
	 * @param capacity whole-token capacity
	 * @param initialTokens starting tokens
	 * @param refillTokensPerSecond refill rate per second
	 */
	public record Rate(@DefaultValue("10") int capacity,
			@DefaultValue("10") int initialTokens,
			@DefaultValue("10") int refillTokensPerSecond) {
		RateLimiter.Config config() {
			return new RateLimiter.Config(capacity, initialTokens, refillTokensPerSecond);
		}
	}

	/**
	 * Bulkhead settings with local application defaults
	 *
	 * @param maxConcurrentCalls maximum in-flight work
	 */
	public record Isolation(@DefaultValue("16") int maxConcurrentCalls) {
		Bulkhead.Config config() {
			return new Bulkhead.Config(maxConcurrentCalls);
		}
	}

	/**
	 * Timeout settings with local application defaults
	 *
	 * @param duration per-call deadline
	 */
	public record Deadline(@DefaultValue("1s") Duration duration) {
		Timeout.Config config() {
			return new Timeout.Config(duration);
		}
	}
}
