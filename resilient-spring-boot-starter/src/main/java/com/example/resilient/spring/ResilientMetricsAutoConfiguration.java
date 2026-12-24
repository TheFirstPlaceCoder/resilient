package com.example.resilient.spring;

import java.util.Map;

import com.example.resilient.Bulkhead;
import com.example.resilient.CircuitBreaker;
import com.example.resilient.Policy;
import com.example.resilient.PolicyListener;
import com.example.resilient.RateLimiter;
import com.example.resilient.Retry;
import com.example.resilient.Timeout;
import com.example.resilient.micrometer.PolicyMetrics;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

/** Enables Micrometer observations when the optional adapter and a meter registry are present */
@AutoConfiguration(afterName = "org.springframework.boot.micrometer.metrics.autoconfigure.MetricsAutoConfiguration")
@ConditionalOnClass({MeterRegistry.class, PolicyMetrics.class})
public class ResilientMetricsAutoConfiguration {
	private static final Map<Class<? extends Policy>, PolicyMetrics.Kind> KINDS = Map.of(
			CircuitBreaker.class, PolicyMetrics.Kind.CIRCUIT_BREAKER,
			Retry.class, PolicyMetrics.Kind.RETRY,
			RateLimiter.class, PolicyMetrics.Kind.RATE_LIMITER,
			Bulkhead.class, PolicyMetrics.Kind.BULKHEAD,
			Timeout.class, PolicyMetrics.Kind.TIMEOUT);

	/** Creates the optional metrics configuration class */
	public ResilientMetricsAutoConfiguration() {
	}

	@Bean
	@ConditionalOnMissingBean
	PolicyTelemetry resilientMicrometerTelemetry(ObjectProvider<MeterRegistry> registries) {
		MeterRegistry registry = registries.getIfUnique();
		if (registry == null) {
			return (name, type) -> PolicyListener.noop();
		}
		return new PolicyTelemetry() {
			@Override
			public PolicyListener listener(String name, Class<? extends Policy> type) {
				return PolicyMetrics.of(registry, name, KINDS.get(type));
			}

			@Override
			public void bind(String name, Policy policy) {
				PolicyMetrics metrics = PolicyMetrics.of(registry, name, KINDS.get(policy.getClass()));
				switch (policy) {
					case CircuitBreaker breaker -> metrics.bind(breaker);
					case RateLimiter limiter -> metrics.bind(limiter);
					case Bulkhead bulkhead -> metrics.bind(bulkhead);
					default -> { }
				}
			}
		};
	}
}
