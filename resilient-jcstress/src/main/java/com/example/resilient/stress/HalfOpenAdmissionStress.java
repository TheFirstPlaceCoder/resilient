package com.example.resilient.stress;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;

import com.example.resilient.CircuitBreaker;
import com.example.resilient.PolicyListener;
import org.openjdk.jcstress.annotations.Actor;
import org.openjdk.jcstress.annotations.Arbiter;
import org.openjdk.jcstress.annotations.Expect;
import org.openjdk.jcstress.annotations.JCStressTest;
import org.openjdk.jcstress.annotations.Outcome;
import org.openjdk.jcstress.annotations.State;
import org.openjdk.jcstress.infra.results.III_Result;

@JCStressTest
@Outcome(id = {"1, 0, 1", "0, 1, 1"}, expect = Expect.ACCEPTABLE, desc = "One probe closes the circuit")
@Outcome(expect = Expect.FORBIDDEN, desc = "Invalid probe admission or state")
@State
public class HalfOpenAdmissionStress {
	private long time;
	private final CompletableFuture<String> source = new CompletableFuture<>();
	private final CircuitBreaker breaker = CircuitBreaker.of(
			CircuitBreaker.Config.counting(1, 1, 100, Duration.ofNanos(1), 1),
			() -> time, PolicyListener.noop());

	public HalfOpenAdmissionStress() {
		breaker.executeAsync(() -> CompletableFuture.failedFuture(new IOException()));
		time = 1;
	}

	@Actor
	public void first(III_Result result) {
		result.r1 = probe();
	}

	@Actor
	public void second(III_Result result) {
		result.r2 = probe();
	}

	@Arbiter
	public void verify(III_Result result) {
		source.complete("ok");
		var state = breaker.snapshot();
		result.r3 = state.state() == CircuitBreaker.State.CLOSED && state.activeProbes() == 0 ? 1 : 0;
	}

	private int probe() {
		return breaker.executeAsync(() -> source).toCompletableFuture().isDone() ? 0 : 1;
	}
}
