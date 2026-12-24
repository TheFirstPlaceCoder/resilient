package com.example.resilient;

/**
 * Supplies a value and may throw a checked exception
 *
 * @param <T> the value type
 */
@FunctionalInterface
public interface CheckedSupplier<T> {
	/**
	 * Invokes the operation
	 *
	 * @return the operation result
	 * @throws Exception if the operation fails
	 */
	T get() throws Exception;
}
