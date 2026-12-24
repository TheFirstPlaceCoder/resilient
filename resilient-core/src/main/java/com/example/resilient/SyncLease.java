package com.example.resilient;

import java.util.concurrent.atomic.AtomicInteger;

final class SyncLease {
	private static final ThreadLocal<SyncLease> CURRENT = new ThreadLocal<>();

	private final SyncLease parent;
	private final Runnable release;
	private final AtomicInteger references = new AtomicInteger(1);

	SyncLease(Runnable release) {
		this.parent = capture();
		this.release = release;
	}

	static SyncLease capture() {
		SyncLease lease = CURRENT.get();
		if (lease != null) {
			lease.references.incrementAndGet();
		}
		return lease;
	}

	static <T> T run(SyncLease lease, CheckedSupplier<T> operation) throws Exception {
		SyncLease previous = CURRENT.get();
		bind(lease);

		try {
			return operation.get();
		} finally {
			bind(previous);
		}
	}

	static void release(SyncLease lease) {
		if (lease != null && lease.references.decrementAndGet() == 0) {
			lease.release.run();
			release(lease.parent);
		}
	}

	private static void bind(SyncLease lease) {
		if (lease == null) {
			CURRENT.remove();
		} else {
			CURRENT.set(lease);
		}
	}
}
