package example;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import com.example.resilient.Bulkhead;
import com.example.resilient.CircuitBreaker;
import com.example.resilient.PolicyChain;
import com.example.resilient.Retry;
import com.example.resilient.Timeout;

public final class CoreConsumer {
	private CoreConsumer() {
	}

	public static void main(String[] args) throws Exception {
		try (var scheduler = Executors.newSingleThreadScheduledExecutor();
				var workers = Executors.newVirtualThreadPerTaskExecutor()) {
			var breaker = CircuitBreaker.of(CircuitBreaker.Config.defaults());
			var retry = Retry.of(Retry.Config.fixed(3, Duration.ZERO, Duration.ofSeconds(1)), scheduler);
			var timeout = Timeout.of(new Timeout.Config(Duration.ofSeconds(1)), scheduler, workers);

			var client = PolicyChain.builder()
					.add(retry)
					.add(breaker)
					.add(Bulkhead.of(new Bulkhead.Config(4)))
					.add(timeout)
					.build();

			var attempts = new AtomicInteger();
			String sync = client.execute(() -> {
				if (!Thread.currentThread().isVirtual()) {
					throw new AssertionError("Expected a virtual thread");
				}
				if (attempts.incrementAndGet() < 3) {
					throw new IOException("temporary failure");
				}
				return "sync healthy";
			});

			var async = client.executeAsync(() -> CompletableFuture.completedFuture("async healthy"));

			if (attempts.get() != 3
					|| !"sync healthy".equals(sync)
					|| !"async healthy".equals(async.toCompletableFuture().join())) {
				throw new AssertionError("Unexpected consumer result");
			}

			System.out.println(sync + " on attempt " + attempts.get());
			System.out.println(async.toCompletableFuture().join());
		}
	}
}
