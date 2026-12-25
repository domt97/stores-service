package com.dotran.oms.store.application.service.orderquote;

import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Read-only transactions of which only so many run at once on this instance. The permit is taken <b>before</b> the
 * transaction, and so before a database connection: a flood of reads cannot use up the pool. The use case around it must
 * not be {@code @Transactional}.
 */
public final class LimitedReads {

    /** Bounds the queries once a read has its connection; not the wait for that connection. */
    private static final int TIMEOUT_SECONDS = 2;

    private final TransactionTemplate readOnly;
    private final Semaphore permits;
    private final long waitMillis;
    private final Supplier<? extends RuntimeException> busy;

    /** @param busy what a read throws that gets no permit within {@code wait} */
    public LimitedReads(PlatformTransactionManager transactionManager, int permits, Duration wait,
                        Supplier<? extends RuntimeException> busy) {
        this.readOnly = new TransactionTemplate(transactionManager);
        this.readOnly.setReadOnly(true);
        this.readOnly.setTimeout(TIMEOUT_SECONDS);
        // Fair: a waiting read is not overtaken until its wait is over.
        this.permits = new Semaphore(permits, true);
        this.waitMillis = wait.toMillis();
        this.busy = busy;
    }

    public <T> T run(Supplier<T> read) {
        takePermit();
        try {
            return readOnly.execute(status -> read.get());
        } finally {
            permits.release();
        }
    }

    private void takePermit() {
        try {
            if (!permits.tryAcquire(waitMillis, TimeUnit.MILLISECONDS)) {
                throw busy.get();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw busy.get();
        }
    }
}
