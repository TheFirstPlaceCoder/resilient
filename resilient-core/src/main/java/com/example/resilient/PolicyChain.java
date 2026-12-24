package com.example.resilient;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

/**
 * An immutable chain of policies in outer-to-inner order.
 *
 * <p>The chain shares the supplied policy instances and their state across calls
 */
public final class PolicyChain implements Policy {
	private final List<Policy> policies;

	private PolicyChain(List<Policy> policies) {
		this.policies = List.copyOf(policies);
	}

	/**
	 * Starts constructing a chain
	 *
	 * @return a mutable builder for use by a single thread
	 */
	public static Builder builder() {
		return new Builder();
	}

	@Override
	public <T> T execute(CheckedSupplier<T> operation) throws Exception {
		CheckedSupplier<T> decorated = Objects.requireNonNull(operation, "operation");

		for (int index = policies.size() - 1; index >= 0; index--) {
			Policy policy = policies.get(index);
			CheckedSupplier<T> next = decorated;
			decorated = () -> policy.execute(next);
		}

		return decorated.get();
	}

	@Override
	public <T> CompletionStage<T> executeAsync(Supplier<? extends CompletionStage<T>> operation) {
		Supplier<? extends CompletionStage<T>> decorated = Objects.requireNonNull(operation, "operation");

		for (int index = policies.size() - 1; index >= 0; index--) {
			Policy policy = policies.get(index);
			Supplier<? extends CompletionStage<T>> next = decorated;
			decorated = () -> policy.executeAsync(next);
		}

		return CallFuture.start(decorated);
	}

	/** Collects policy instances in outer-to-inner order */
	public static final class Builder {
		private final List<Policy> policies = new ArrayList<>();

		private Builder() {
		}

		/**
		 * Appends a policy inside every previously added policy
		 *
		 * @param policy the policy instance
		 * @return this builder
		 */
		public Builder add(Policy policy) {
			policies.add(Objects.requireNonNull(policy, "policy"));
			return this;
		}

		/**
		 * Copies the current policy order
		 *
		 * @return the chain, which may be empty
		 */
		public PolicyChain build() {
			return new PolicyChain(policies);
		}
	}
}
