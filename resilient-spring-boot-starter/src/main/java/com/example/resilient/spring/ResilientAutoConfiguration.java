package com.example.resilient.spring;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BiFunction;

import com.example.resilient.Bulkhead;
import com.example.resilient.CircuitBreaker;
import com.example.resilient.Policy;
import com.example.resilient.PolicyListener;
import com.example.resilient.RateLimiter;
import com.example.resilient.Retry;
import com.example.resilient.Ticker;
import com.example.resilient.Timeout;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

/**
 * Creates a named policy registry when the application supplies no registry of its own
 */
@AutoConfiguration(after = ResilientMetricsAutoConfiguration.class)
@ConditionalOnMissingBean(PolicyRegistry.class)
@EnableConfigurationProperties(ResilientProperties.class)
public class ResilientAutoConfiguration {
	/** Creates the Spring Boot configuration class */
	public ResilientAutoConfiguration() {
	}

	@Bean
	@ConditionalOnMissingBean
	ResilientResources resilientResources() {
		return ResilientResources.managed();
	}

	@Bean
	PolicyRegistry resilientRegistry(ResilientProperties properties, ResilientResources resources,
			ObjectProvider<PolicyTelemetry> telemetryProvider) {
		PolicyTelemetry telemetry = telemetryProvider.getIfAvailable(() -> (name, type) -> PolicyListener.noop());
		Ticker ticker = Ticker.system();

		return new PolicyRegistry(
				create(properties.circuitBreakers(), CircuitBreaker.class, telemetry,
						(settings, listener) -> CircuitBreaker.of(settings.config(), ticker, listener)),
				create(properties.retries(), Retry.class, telemetry,
						(settings, listener) -> Retry.of(settings.config(), resources.scheduler(), ticker,
								() -> ThreadLocalRandom.current().nextDouble(), listener)),
				create(properties.rateLimiters(), RateLimiter.class, telemetry,
						(settings, listener) -> RateLimiter.of(settings.config(), ticker, listener)),
				create(properties.bulkheads(), Bulkhead.class, telemetry,
						(settings, listener) -> Bulkhead.of(settings.config(), ticker, listener)),
				create(properties.timeouts(), Timeout.class, telemetry,
						(settings, listener) -> Timeout.of(settings.config(), resources.scheduler(), resources.executor(),
								ticker, listener)));
	}

	private static <C, P extends Policy> Map<String, P> create(Map<String, C> settings, Class<P> type,
			PolicyTelemetry telemetry, BiFunction<C, PolicyListener, P> factory) {
		Map<String, P> result = new HashMap<>();

		settings.forEach((name, configuration) -> {
			P policy = factory.apply(configuration, telemetry.listener(name, type));
			telemetry.bind(name, policy);
			result.put(name, policy);
		});

		return result;
	}
}
