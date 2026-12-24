package com.example.resilient;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Supplier;

final class CallFuture<T> extends CompletableFuture<T> {
	final CompletableFuture<Void> stopped = new CompletableFuture<>();
	private final AtomicBoolean settled = new AtomicBoolean();
	private final Consumer<Boolean> onCancel;

	CallFuture(Consumer<Boolean> onCancel) {
		this.onCancel = onCancel;
	}

	static <T> CallFuture<T> start(Supplier<? extends CompletionStage<T>> operation) {
		CompletionStage<T> stage;
		try {
			stage = Objects.requireNonNull(operation.get(), "operation stage");
		} catch (RuntimeException | Error failure) {
			return failed(failure);
		}

		if (stage instanceof CallFuture<T> call) {
			return call;
		}

		CallFuture<T> result = new CallFuture<>(interrupt -> { });
		BiConsumer<T, Throwable> completed = (value, failure) -> {
			result.stopped.complete(null);
			result.finish(value, failure);
		};

		try {
			stage.whenComplete(completed);
		} catch (RuntimeException | Error registrationFailure) {
			if (!result.isSettled()) {
				try {
					stage.toCompletableFuture().whenComplete(completed);
				} catch (RuntimeException | Error conversionFailure) {
					if (conversionFailure != registrationFailure) {
						registrationFailure.addSuppressed(conversionFailure);
					}
					completed.accept(null, registrationFailure);
				}
			}
		}

		return result;
	}

	static <T> CallFuture<T> failed(Throwable failure) {
		CallFuture<T> result = new CallFuture<>(interrupt -> { });
		result.stopped.complete(null);
		result.finish(null, failure);
		return result;
	}

	static Throwable cause(Throwable failure) {
		if (!(failure instanceof CompletionException || failure instanceof ExecutionException)) {
			return failure;
		}

		Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
		while (failure instanceof CompletionException || failure instanceof ExecutionException) {
			Throwable nested = failure.getCause();
			if (nested == null || !visited.add(failure)) {
				return failure;
			}
			failure = nested;
		}

		return failure;
	}

	boolean isSettled() {
		return settled.get();
	}

	void finish(T value, Throwable failure) {
		finish(value, failure, () -> { });
	}

	boolean finish(T value, Throwable failure, Runnable beforeCompletion) {
		if (!settled.compareAndSet(false, true)) {
			return false;
		}

		try {
			beforeCompletion.run();
		} finally {
			if (failure == null) {
				super.complete(value);
			} else {
				super.completeExceptionally(cause(failure));
			}
		}

		return true;
	}

	@Override
	public boolean cancel(boolean mayInterruptIfRunning) {
		if (!settled.compareAndSet(false, true)) {
			return isCancelled();
		}

		try {
			onCancel.accept(mayInterruptIfRunning);
		} finally {
			super.cancel(mayInterruptIfRunning);
		}

		return true;
	}
}
