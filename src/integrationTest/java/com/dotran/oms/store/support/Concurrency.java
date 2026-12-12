package com.dotran.oms.store.support;

import org.springframework.jdbc.core.JdbcTemplate;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Helpers for the lock tests: wait until some session waits on a lock, sleep without checked exceptions. */
public final class Concurrency {

    private Concurrency() {
    }

    /** Polls {@code pg_locks} every 20 ms until a lock request is waiting (not granted); fails after {@code ms}. */
    public static void awaitLockWait(JdbcTemplate jdbc, long ms) {
        long deadline = System.currentTimeMillis() + ms;
        while (System.currentTimeMillis() < deadline) {
            Integer waiting = jdbc.queryForObject("SELECT count(*) FROM pg_locks WHERE NOT granted", Integer.class);
            if (waiting != null && waiting > 0) {
                return;
            }
            sleep(20);
        }
        throw new AssertionError("no session waited on a lock within " + ms + " ms");
    }

    public static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new AssertionError("latch not released");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    public static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
