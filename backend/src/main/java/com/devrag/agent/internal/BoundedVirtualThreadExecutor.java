package com.devrag.agent.internal;

import java.util.List;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Virtual-thread executor that caps the number of <em>concurrently running</em> tasks via a
 * semaphore (ADR-014, bulkhead). Submission stays unbounded and cheap — each task gets its own
 * virtual thread — but only {@code maxConcurrency} run their body at once; the rest park on the
 * permit. This bounds the in-flight LLM/vector calls produced by the fan-out sites (router +
 * decomposer classify, sub-query retrieval) so a request spike cannot create thousands of
 * simultaneous external calls (rate-limit storms / OOM).
 *
 * <p>The permit is acquired <em>inside</em> the task (on the virtual thread), never on the caller's
 * thread, so {@code execute()} returns immediately and the submitting request thread never blocks.
 */
final class BoundedVirtualThreadExecutor extends AbstractExecutorService {

    private final ExecutorService delegate = Executors.newVirtualThreadPerTaskExecutor();
    private final Semaphore permits;

    BoundedVirtualThreadExecutor(int maxConcurrency) {
        if (maxConcurrency < 1) {
            throw new IllegalArgumentException(
                    "maxConcurrency must be >= 1, was " + maxConcurrency);
        }
        this.permits = new Semaphore(maxConcurrency);
    }

    @Override
    public void execute(Runnable command) {
        delegate.execute(
                () -> {
                    permits.acquireUninterruptibly();
                    try {
                        command.run();
                    } finally {
                        permits.release();
                    }
                });
    }

    @Override
    public void shutdown() {
        delegate.shutdown();
    }

    @Override
    public List<Runnable> shutdownNow() {
        return delegate.shutdownNow();
    }

    @Override
    public boolean isShutdown() {
        return delegate.isShutdown();
    }

    @Override
    public boolean isTerminated() {
        return delegate.isTerminated();
    }

    @Override
    public boolean awaitTermination(long timeout, TimeUnit unit) throws InterruptedException {
        return delegate.awaitTermination(timeout, unit);
    }
}
