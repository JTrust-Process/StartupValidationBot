package com.startupvalidationbot.radar.source;

import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

/**
 * Runs work on untrusted pages for at most a fixed time, whatever it is waiting for.
 * HTTP request timeouts only cover the wait for headers, so a slow body could otherwise be read for days.
 */
public final class TimeLimit {
    public static final class Exceeded extends IllegalStateException {
        Exceeded(Duration limit) {
            super("Page reading stopped after " + limit.toSeconds() + " seconds");
        }
    }

    private TimeLimit() { }

    public static <T> T call(Duration limit, Supplier<T> work) {
        FutureTask<T> task = new FutureTask<>(work::get);
        Thread thread = new Thread(task, "page-reader");
        thread.setDaemon(true);
        thread.start();
        try {
            return task.get(limit.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException error) {
            task.cancel(true);
            throw new Exceeded(limit);
        } catch (InterruptedException error) {
            task.cancel(true);
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Page reading interrupted", error);
        } catch (ExecutionException error) {
            if (error.getCause() instanceof RuntimeException cause) throw cause;
            // A StackOverflowError here belongs to one page, not to the caller.
            throw new IllegalStateException("Page could not be read", error.getCause());
        }
    }
}
