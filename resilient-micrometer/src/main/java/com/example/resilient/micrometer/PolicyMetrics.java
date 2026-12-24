package com.example.resilient.micrometer;

import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import com.example.resilient.Bulkhead;
import com.example.resilient.CircuitBreaker;
import com.example.resilient.PolicyEvent;
import com.example.resilient.PolicyListener;
import com.example.resilient.RateLimiter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tags;

/**
 * Publishes policy events and optional state gauges to a caller-owned meter registry.
 *
 * <p>Use one static name per policy instance and kind in a registry. Meter lifetime follows the
 * registry. Names must come from application configuration and should have bounded cardinality
 */
public final class PolicyMetrics implements PolicyListener {
	private static final Pattern POLICY_NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_.-]{0,63}");

	private final MeterRegistry registry;
	private final Tags tags;

	private PolicyMetrics(MeterRegistry registry, String name, Kind kind) {
		this.registry = Objects.requireNonNull(registry, "registry");
		if (!POLICY_NAME.matcher(Objects.requireNonNull(name, "name")).matches()) {
			throw new IllegalArgumentException("Invalid metric policy name");
		}
		this.tags = Tags.of("policy", name, "kind", label(Objects.requireNonNull(kind, "kind")));
	}

	/**
	 * Creates a listener with stable policy tags
	 *
	 * @param registry the caller-owned meter registry
	 * @param name a configured policy name of up to 64 characters
	 * @param kind the policy kind
	 * @return the listener
	 */
	public static PolicyMetrics of(MeterRegistry registry, String name, Kind kind) {
		return new PolicyMetrics(registry, name, kind);
	}

	@Override
	public void onEvent(PolicyEvent event) {
		switch (event) {
			case PolicyEvent.Transition transition -> registry.counter("resilient.circuit.transitions",
					tags.and("from", label(transition.previous()), "to", label(transition.current()))).increment();
			case PolicyEvent.RetryProgress retry -> registry.counter("resilient.retry.events",
					tags.and("phase", label(retry.phase()))).increment();
			case PolicyEvent.Rejection ignored -> registry.counter("resilient.calls.rejected", tags).increment();
			case PolicyEvent.Expiry ignored -> registry.counter("resilient.calls.timeout", tags).increment();
			case PolicyEvent.Duration duration -> registry.timer("resilient.calls.duration",
					tags.and("outcome", label(duration.outcome()))).record(duration.elapsedNanos(), TimeUnit.NANOSECONDS);
		}
	}

	/**
	 * Registers circuit state and sample gauges
	 *
	 * @param policy the circuit breaker to retain for the lifetime of its gauges
	 */
	public void bind(CircuitBreaker policy) {
		Gauge.builder("resilient.circuit.state", policy, breaker -> switch (breaker.snapshot().state()) {
			case CLOSED -> 0;
			case OPEN -> 1;
			case HALF_OPEN -> 2;
		}).tags(tags).strongReference(true).register(registry);
		Gauge.builder("resilient.circuit.samples", policy, breaker -> breaker.snapshot().countedCalls())
				.tags(tags).strongReference(true).register(registry);
	}

	/**
	 * Registers bulkhead usage and capacity gauges
	 *
	 * @param policy the bulkhead to retain for the lifetime of its gauges
	 */
	public void bind(Bulkhead policy) {
		Gauge.builder("resilient.bulkhead.inflight", policy, bulkhead -> bulkhead.snapshot().inFlight())
				.tags(tags).strongReference(true).register(registry);
		Gauge.builder("resilient.bulkhead.capacity", policy, bulkhead -> bulkhead.snapshot().maxConcurrentCalls())
				.tags(tags).strongReference(true).register(registry);
	}

	/**
	 * Registers a gauge of spendable whole tokens
	 *
	 * @param policy the limiter to retain for the lifetime of its gauge
	 */
	public void bind(RateLimiter policy) {
		Gauge.builder("resilient.rate.tokens", policy, limiter -> limiter.snapshot().availableTokens())
				.tags(tags).strongReference(true).register(registry);
	}

	private static String label(Enum<?> value) {
		return value.name().toLowerCase(Locale.ROOT);
	}

	/** The stable values of the metric kind tag */
	public enum Kind {
		/** Circuit breaker metrics */
		CIRCUIT_BREAKER,
		/** Retry metrics */
		RETRY,
		/** Rate limiter metrics */
		RATE_LIMITER,
		/** Bulkhead metrics */
		BULKHEAD,
		/** Timeout metrics */
		TIMEOUT
	}
}
