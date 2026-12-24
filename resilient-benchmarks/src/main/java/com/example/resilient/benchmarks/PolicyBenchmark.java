package com.example.resilient.benchmarks;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import com.example.resilient.Bulkhead;
import com.example.resilient.BulkheadFullException;
import com.example.resilient.CheckedSupplier;
import com.example.resilient.CircuitBreaker;
import com.example.resilient.CircuitOpenException;
import com.example.resilient.PolicyChain;
import com.example.resilient.RateLimiter;
import com.example.resilient.Retry;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;

@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(2)
public class PolicyBenchmark {
	@Benchmark
	public int callable(Input input) throws Exception {
		return input.operation.get();
	}

	@Benchmark
	public int breakerAccepted(Policies policies, Input input) throws Exception {
		return policies.closed.execute(input.operation);
	}

	@Benchmark
	public boolean breakerRejected(Policies policies, Input input) throws Exception {
		try {
			policies.open.execute(input.operation);
			return false;
		} catch (CircuitOpenException expected) {
			return true;
		}
	}

	@Benchmark
	public boolean tokenAcquisition(Policies policies) {
		return policies.limiter.tryAcquire();
	}

	@Benchmark
	public int bulkheadAccepted(Policies policies, Input input) throws Exception {
		return policies.bulkhead.execute(input.operation);
	}

	@Benchmark
	public boolean bulkheadRejected(Policies policies, Input input) throws Exception {
		try {
			policies.occupied.execute(input.operation);
			return false;
		} catch (BulkheadFullException expected) {
			return true;
		}
	}

	@Benchmark
	public int retryNoFailure(Policies policies, Input input) throws Exception {
		return policies.retry.execute(input.operation);
	}

	@Benchmark
	public int composition(Policies policies, Input input) throws Exception {
		return policies.chain.execute(input.operation);
	}

	@State(Scope.Thread)
	public static class Input {
		private int runningValue;
		private final CheckedSupplier<Integer> operation = () -> ++runningValue;
	}

	@State(Scope.Benchmark)
	public static class Policies {
		private ScheduledThreadPoolExecutor timer;
		private CompletableFuture<Integer> pending;
		private CircuitBreaker closed;
		private CircuitBreaker open;
		private RateLimiter limiter;
		private Bulkhead bulkhead;
		private Bulkhead occupied;
		private Retry retry;
		private PolicyChain chain;

		@Setup(Level.Trial)
		public void setup() throws Exception {
			timer = new ScheduledThreadPoolExecutor(1);
			closed = CircuitBreaker.of(CircuitBreaker.Config.defaults());
			open = CircuitBreaker.of(CircuitBreaker.Config.counting(1, 1, 100, Duration.ofHours(12), 1));
			try {
				open.execute(() -> { throw new IOException("open benchmark fixture"); });
			} catch (IOException expected) {
				if (open.snapshot().state() != CircuitBreaker.State.OPEN) {
					throw expected;
				}
			}
			limiter = RateLimiter.of(new RateLimiter.Config(Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE));
			bulkhead = Bulkhead.of(new Bulkhead.Config(128));
			occupied = Bulkhead.of(new Bulkhead.Config(1));
			pending = new CompletableFuture<>();
			occupied.executeAsync(() -> pending);
			retry = Retry.of(Retry.Config.defaults(), timer);
			chain = PolicyChain.builder().add(retry).add(closed).add(limiter).add(bulkhead).build();
		}

		@TearDown(Level.Trial)
		public void tearDown() {
			pending.complete(1);
			timer.close();
		}
	}
}
