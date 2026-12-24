package com.example.resilient.stress;

import com.example.resilient.PolicyListener;
import com.example.resilient.RateLimiter;
import org.openjdk.jcstress.annotations.Actor;
import org.openjdk.jcstress.annotations.Expect;
import org.openjdk.jcstress.annotations.JCStressTest;
import org.openjdk.jcstress.annotations.Outcome;
import org.openjdk.jcstress.annotations.State;
import org.openjdk.jcstress.infra.results.II_Result;

@JCStressTest
@Outcome(id = {"1, 0", "0, 1"}, expect = Expect.ACCEPTABLE, desc = "Exactly one token is granted")
@Outcome(expect = Expect.FORBIDDEN, desc = "Token credit was lost or overspent")
@State
public class TokenBucketStress {
	private final RateLimiter rate = RateLimiter.of(new RateLimiter.Config(1, 1, 1),
			() -> 0, PolicyListener.noop());

	@Actor
	public void first(II_Result result) {
		result.r1 = rate.tryAcquire() ? 1 : 0;
	}

	@Actor
	public void second(II_Result result) {
		result.r2 = rate.tryAcquire() ? 1 : 0;
	}
}
