package com.example.resilient;

import java.time.Duration;
import java.util.Objects;

final class Times {
	private Times() {
	}

	static long nonNegativeNanos(Duration value, String field) {
		Objects.requireNonNull(value, field);
		if (value.isNegative()) {
			throw new IllegalArgumentException(field + " must be non-negative");
		}

		try {
			return value.toNanos();
		} catch (ArithmeticException overflow) {
			throw new IllegalArgumentException(field + " exceeds the nanosecond range", overflow);
		}
	}

	static long positiveNanos(Duration value, String field) {
		long nanos = nonNegativeNanos(value, field);
		if (nanos == 0) {
			throw new IllegalArgumentException(field + " must be positive");
		}
		return nanos;
	}

	static long elapsed(long start, long now) {
		return Math.max(0, now - start);
	}
}
