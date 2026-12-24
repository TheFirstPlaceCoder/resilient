package com.example.resilient.stress;

import java.util.concurrent.CompletableFuture;

import com.example.resilient.Bulkhead;
import org.openjdk.jcstress.annotations.Actor;
import org.openjdk.jcstress.annotations.Arbiter;
import org.openjdk.jcstress.annotations.Expect;
import org.openjdk.jcstress.annotations.JCStressTest;
import org.openjdk.jcstress.annotations.Outcome;
import org.openjdk.jcstress.annotations.State;
import org.openjdk.jcstress.infra.results.I_Result;

@JCStressTest
@Outcome(id = "1", expect = Expect.ACCEPTABLE, desc = "The single permit is reusable exactly once")
@Outcome(expect = Expect.FORBIDDEN, desc = "Capacity was leaked or over-released")
@State
public class BulkheadReleaseStress {
	private final Bulkhead bulkhead = Bulkhead.of(new Bulkhead.Config(1));
	private final CompletableFuture<String> source = new CompletableFuture<>();
	private final CompletableFuture<String> result = bulkhead.executeAsync(() -> source).toCompletableFuture();

	@Actor
	public void cancel() {
		result.cancel(true);
	}

	@Actor
	public void complete() {
		source.complete("ok");
	}

	@Arbiter
	public void verify(I_Result outcome) {
		var next = new CompletableFuture<String>();
		var first = bulkhead.executeAsync(() -> next).toCompletableFuture();
		var second = bulkhead.executeAsync(() -> next).toCompletableFuture();
		outcome.r1 = !first.isDone() && second.isCompletedExceptionally() && bulkhead.snapshot().inFlight() == 1 ? 1 : 0;
		next.complete("ok");
	}
}
