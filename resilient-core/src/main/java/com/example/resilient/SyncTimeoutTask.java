package com.example.resilient;

import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicBoolean;

final class SyncTimeoutTask<T> extends FutureTask<T> {
	private final SyncLease lease;
	private final AtomicBoolean claimed = new AtomicBoolean();

	SyncTimeoutTask(SyncLease lease, CheckedSupplier<T> operation) {
		super(() -> SyncLease.run(lease, operation));
		this.lease = lease;
	}

	@Override
	public void run() {
		if (claimed.compareAndSet(false, true)) {
			try {
				super.run();
			} finally {
				SyncLease.release(lease);
			}
		}
	}

	@Override
	protected void done() {
		// При отмене Future считается завершённым сразу, но работающий вызов ещё держит permit
		if (claimed.compareAndSet(false, true)) {
			SyncLease.release(lease);
		}
	}
}
