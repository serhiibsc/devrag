package com.devrag.agent.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class BoundedVirtualThreadExecutorTest {

    @Test
    void capsConcurrentlyRunningTasks() throws InterruptedException {
        int cap = 2;
        var running = new AtomicInteger();
        var maxObserved = new AtomicInteger();
        var done = new CountDownLatch(12);

        // try-with-resources: ExecutorService is AutoCloseable, so the pool is shut down even
        // when an assertion fails mid-test.
        try (var exec = new BoundedVirtualThreadExecutor(cap)) {
            for (int i = 0; i < 12; i++) {
                exec.execute(
                        () -> {
                            int now = running.incrementAndGet();
                            maxObserved.accumulateAndGet(now, Math::max);
                            try {
                                Thread.sleep(20); // hold the permit so overlap is forced
                            } catch (InterruptedException _) {
                                Thread.currentThread().interrupt();
                            } finally {
                                running.decrementAndGet();
                                done.countDown();
                            }
                        });
            }

            assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(maxObserved.get()).isLessThanOrEqualTo(cap);
            exec.shutdown();
            assertThat(exec.awaitTermination(2, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void rejectsNonPositiveConcurrency() {
        assertThatThrownBy(() -> new BoundedVirtualThreadExecutor(0))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
