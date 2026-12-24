package com.example.resilient;

import java.lang.System.Logger.Level;
import java.util.Objects;
import java.util.concurrent.CancellationException;

final class Observations {
	static final PolicyListener NOOP = event -> { };
	private static final System.Logger LOGGER = System.getLogger(Observations.class.getName());

	private final PolicyListener listener;

	Observations(PolicyListener listener) {
		this.listener = Objects.requireNonNull(listener, "listener");
	}

	void emit(PolicyEvent event) {
		if (listener == NOOP) {
			return;
		}

		try {
			listener.onEvent(event);
		} catch (RuntimeException | Error failure) {
			LOGGER.log(Level.WARNING, "Resilient policy listener failed", failure);
		}
	}

	void duration(long elapsedNanos, Throwable failure) {
		if (listener != NOOP) {
			emit(new PolicyEvent.Duration(elapsedNanos, outcome(failure)));
		}
	}

	private static PolicyEvent.Outcome outcome(Throwable failure) {
		return switch (failure) {
			case null -> PolicyEvent.Outcome.SUCCESS;
			case CancellationException ignored -> PolicyEvent.Outcome.CANCELLED;
			case InterruptedException ignored -> PolicyEvent.Outcome.CANCELLED;
			case TimeoutExceededException ignored -> PolicyEvent.Outcome.TIMEOUT;
			default -> PolicyEvent.Outcome.FAILURE;
		};
	}
}
