package com.example.resilient;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.PriorityQueue;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.Callable;
import java.util.concurrent.Delayed;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

final class ManualTime extends AbstractExecutorService implements ScheduledExecutorService, Ticker {
	private final PriorityQueue<Task<?>> tasks = new PriorityQueue<>();
	private volatile long now;
	private long sequence;
	private boolean shutdown;

	@Override
	public long read() {
		return now;
	}

	void jump(Duration duration) {
		now += duration.toNanos();
	}

	void advance(Duration duration) {
		long target = now + duration.toNanos();
		for (int processed = 0; !tasks.isEmpty() && tasks.element().due <= target; processed++) {
			if (processed == 20_000) {
				throw new AssertionError("Scheduler did not become idle");
			}
			Task<?> job = tasks.remove();
			now = Math.max(now, job.due);
			job.run();
		}
		now = Math.max(now, target);
	}

	long pending() {
		return tasks.stream().filter(task -> !task.isCancelled()).count();
	}

	@Override
	public ScheduledFuture<?> schedule(Runnable action, long delay, TimeUnit unit) {
		return schedule(Executors.callable(action), delay, unit);
	}

	@Override
	public <V> ScheduledFuture<V> schedule(Callable<V> action, long delay, TimeUnit unit) {
		if (shutdown) {
			throw new RejectedExecutionException("Manual scheduler is closed");
		}
		Task<V> task = new Task<>(action, now + unit.toNanos(delay), sequence++);
		tasks.add(task);
		return task;
	}

	@Override
	public ScheduledFuture<?> scheduleAtFixedRate(Runnable action, long initial, long period, TimeUnit unit) {
		throw new UnsupportedOperationException();
	}

	@Override
	public ScheduledFuture<?> scheduleWithFixedDelay(Runnable action, long initial, long delay, TimeUnit unit) {
		throw new UnsupportedOperationException();
	}

	@Override
	public void shutdown() {
		shutdown = true;
	}

	@Override
	public List<Runnable> shutdownNow() {
		shutdown();
		List<Runnable> remaining = new ArrayList<>(tasks);
		tasks.forEach(task -> task.cancel(false));
		tasks.clear();
		return remaining;
	}

	@Override
	public boolean isShutdown() {
		return shutdown;
	}

	@Override
	public boolean isTerminated() {
		return shutdown && pending() == 0;
	}

	@Override
	public boolean awaitTermination(long duration, TimeUnit unit) {
		return isTerminated();
	}

	@Override
	public void execute(Runnable command) {
		schedule(command, 0, TimeUnit.NANOSECONDS);
	}

	private final class Task<V> extends FutureTask<V> implements ScheduledFuture<V> {
		private final long due;
		private final long order;

		Task(Callable<V> action, long due, long order) {
			super(action);
			this.due = due;
			this.order = order;
		}

		@Override
		public long getDelay(TimeUnit unit) {
			return unit.convert(due - now, TimeUnit.NANOSECONDS);
		}

		@Override
		public int compareTo(Delayed other) {
			Task<?> task = (Task<?>) other;
			int orderByTime = Long.compare(due, task.due);
			return orderByTime == 0 ? Long.compare(order, task.order) : orderByTime;
		}
	}
}
