package com.example.resilient.spring;

import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledThreadPoolExecutor;

/**
 * Shared execution resources for a Spring-managed policy registry.
 *
 * <p>The starter shuts down the executors it creates on context close. Applications
 * supplying their own executors own their lifetime
 */
public final class ResilientResources implements AutoCloseable {
	private final ScheduledExecutorService scheduler;
	private final ExecutorService executor;
	private final boolean owned;

	/**
	 * Wraps externally managed execution resources
	 *
	 * @param scheduler the async timer scheduler
	 * @param executor the executor for synchronous timeouts
	 */
	public ResilientResources(ScheduledExecutorService scheduler, ExecutorService executor) {
		this(scheduler, executor, false);
	}

	private ResilientResources(ScheduledExecutorService scheduler, ExecutorService executor, boolean owned) {
		this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
		this.executor = Objects.requireNonNull(executor, "executor");
		this.owned = owned;
	}

	static ResilientResources managed() {
		ScheduledThreadPoolExecutor timer = new ScheduledThreadPoolExecutor(1,
				Thread.ofPlatform().daemon().name("resilient-timer-", 0).factory());
		timer.setRemoveOnCancelPolicy(true);
		return new ResilientResources(timer, Executors.newVirtualThreadPerTaskExecutor(), true);
	}

	/**
	 * Returns the shared timer scheduler
	 *
	 * @return the configured scheduler
	 */
	public ScheduledExecutorService scheduler() {
		return scheduler;
	}

	/**
	 * Returns the executor for synchronous timeouts
	 *
	 * @return the configured executor
	 */
	public ExecutorService executor() {
		return executor;
	}

	@Override
	public void close() {
		if (owned) {
			scheduler.shutdown();
			executor.shutdown();
		}
	}
}
