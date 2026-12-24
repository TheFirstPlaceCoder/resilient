package com.example.resilient.spring;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import java.util.NoSuchElementException;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import com.example.resilient.Bulkhead;
import com.example.resilient.PolicyEvent;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.NestedExceptionUtils;

class ResilientAutoConfigurationTest {
	private final ApplicationContextRunner runner = new ApplicationContextRunner().withConfiguration(
			AutoConfigurations.of(ResilientAutoConfiguration.class, ResilientMetricsAutoConfiguration.class));

	@Test
	void shouldBindNamedPoliciesAndCloseOwnedResources() {
		AtomicReference<ResilientResources> resources = new AtomicReference<>();
		runner.withPropertyValues(
				"resilient.circuit-breakers.api.minimum-calls=2",
				"resilient.retries.api.max-attempts=2",
				"resilient.rate-limiters.api.capacity=2",
				"resilient.rate-limiters.api.initial-tokens=1",
				"resilient.bulkheads.api.max-concurrent-calls=2",
				"resilient.timeouts.api.duration=2s")
				.run(context -> {
					var registry = context.getBean(PolicyRegistry.class);
					assertEquals(2, registry.bulkhead("api").snapshot().maxConcurrentCalls());
					assertTrue(registry.rateLimiter("api").tryAcquire());
					assertSame(registry.circuitBreakers().get("api"), registry.circuitBreaker("api"));
					assertNotNull(registry.retry("api"));
					assertTrue(registry.timeout("api").execute(() -> Thread.currentThread().isVirtual()));
					assertThrows(NoSuchElementException.class, () -> registry.timeout("missing"));
					assertThrows(UnsupportedOperationException.class, () -> registry.bulkheads().clear());
					resources.set(context.getBean(ResilientResources.class));
					assertFalse(resources.get().executor().isShutdown());
					assertFalse(resources.get().scheduler().isShutdown());
				});
		assertTrue(resources.get().executor().isShutdown());
		assertTrue(resources.get().scheduler().isShutdown());
	}

	@Test
	void shouldBackOffForApplicationRegistry() {
		var bulkhead = Bulkhead.of(new Bulkhead.Config(7));
		var override = new PolicyRegistry(Map.of(), Map.of(), Map.of(), Map.of("custom", bulkhead), Map.of());
		runner.withBean(PolicyRegistry.class, () -> override)
				.withPropertyValues("resilient.bulkheads.default.max-concurrent-calls=0")
				.run(context -> {
					assertSame(override, context.getBean(PolicyRegistry.class));
					assertSame(bulkhead, context.getBean(PolicyRegistry.class).bulkhead("custom"));
					assertTrue(context.getBeansOfType(ResilientResources.class).isEmpty());
				});
	}

	@Test
	void shouldUseCustomTelemetryAndLeaveBorrowedResourcesOpen() {
		AtomicInteger events = new AtomicInteger();
		var timer = Executors.newSingleThreadScheduledExecutor();
		var executor = Executors.newVirtualThreadPerTaskExecutor();
		try (timer; executor) {
			var resources = new ResilientResources(timer, executor);
			runner.withBean(ResilientResources.class, () -> resources)
					.withBean(MeterRegistry.class, SimpleMeterRegistry::new)
					.withBean(PolicyTelemetry.class, () -> (name, type) -> event -> {
						if (event instanceof PolicyEvent.Duration) {
							events.incrementAndGet();
						}
					})
					.withPropertyValues("resilient.bulkheads.api.max-concurrent-calls=2")
					.run(context -> {
						assertSame(resources, context.getBean(ResilientResources.class));
						assertEquals("ok", context.getBean(PolicyRegistry.class).bulkhead("api").execute(() -> "ok"));
						assertEquals(1, events.get());
						assertEquals(1, context.getBeansOfType(PolicyTelemetry.class).size());
					});
			assertFalse(timer.isShutdown());
			assertFalse(executor.isShutdown());
		}
	}

	@Test
	void shouldBindMetersWhenRegistryIsPresentAndWorkWithoutTheAdapter() {
		runner.withBean(MeterRegistry.class, SimpleMeterRegistry::new)
				.withPropertyValues("resilient.bulkheads.api.max-concurrent-calls=2")
				.run(context -> {
					MeterRegistry registry = context.getBean(MeterRegistry.class);
					assertEquals(2, registry.get("resilient.bulkhead.capacity").tag("policy", "api").gauge().value());
					context.getBean(PolicyRegistry.class).bulkhead("api").execute(() -> "ok");
					assertEquals(1, registry.get("resilient.calls.duration").tag("policy", "api").timer().count());
				});
		runner.withClassLoader(new FilteredClassLoader("com.example.resilient.micrometer", "io.micrometer"))
				.withPropertyValues("resilient.bulkheads.api.max-concurrent-calls=2")
				.run(context -> {
					assertTrue(context.getBeansOfType(PolicyTelemetry.class).isEmpty());
					assertEquals(2, context.getBean(PolicyRegistry.class).bulkhead("api").snapshot().maxConcurrentCalls());
				});
	}

	@ParameterizedTest
	@ValueSource(strings = {
			"resilient.bulkheads.api.max-concurrent-calls=0",
			"resilient.timeouts.api.duration=-2s",
			"resilient.rate-limiters.api.capacity=2",
			"resilient.circuit-breakers.[bad/name].window-size=10"
	})
	void shouldRejectInvalidNamedPolicySettings(String property) {
		runner.withPropertyValues(property).run(context -> {
			assertNotNull(context.getStartupFailure());
			assertInstanceOf(IllegalArgumentException.class,
					NestedExceptionUtils.getMostSpecificCause(context.getStartupFailure()));
		});
	}
}
