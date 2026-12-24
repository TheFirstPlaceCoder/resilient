package com.example.resilient;

import java.util.concurrent.CompletionStage;
import java.util.function.Supplier;

/**
 * Applies an execution policy to synchronous and asynchronous calls.
 *
 * <p>Asynchronous suppliers should start work promptly and return a stage. Cancel the observer
 * through {@code toCompletableFuture().cancel(...)}. Policy-owned work may be cancelled cooperatively
 */
public interface Policy {
	/**
	 * Executes an operation, preserving checked failures unless the policy changes the outcome
	 *
	 * @param <T> the result type
	 * @param operation the operation to invoke
	 * @return the observed result
	 * @throws Exception if execution fails
	 */
	<T> T execute(CheckedSupplier<T> operation) throws Exception;

	/**
	 * Starts an operation and observes its result asynchronously
	 *
	 * @param <T> the result type
	 * @param operation a supplier of a non-null completion stage
	 * @return the observable result
	 */
	<T> CompletionStage<T> executeAsync(Supplier<? extends CompletionStage<T>> operation);
}
