package com.trueledger.support;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Runs tasks on separate threads that all start at the same instant (a CountDownLatch
 * "start gate"), to make races as likely as possible. Collects each task's outcome
 * (value or exception) instead of failing on the first exception.
 */
public final class ConcurrentRunner {

    /** Outcome of one task: exactly one of value/error is set. */
    public record Outcome<T>(T value, Throwable error) {
        public boolean succeeded() {
            return error == null;
        }
    }

    private ConcurrentRunner() {
    }

    public static <T> List<Outcome<T>> runAtOnce(List<Callable<T>> tasks) throws InterruptedException {
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        CountDownLatch ready = new CountDownLatch(tasks.size());
        CountDownLatch startGate = new CountDownLatch(1);
        try {
            List<Future<T>> futures = new ArrayList<>();
            for (Callable<T> task : tasks) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    startGate.await();      // everyone waits here...
                    return task.call();
                }));
            }
            ready.await(10, TimeUnit.SECONDS);
            startGate.countDown();          // ...and is released at the same moment

            List<Outcome<T>> outcomes = new ArrayList<>();
            for (Future<T> f : futures) {
                try {
                    outcomes.add(new Outcome<>(f.get(60, TimeUnit.SECONDS), null));
                } catch (ExecutionException e) {
                    outcomes.add(new Outcome<>(null, e.getCause()));
                } catch (java.util.concurrent.TimeoutException e) {
                    outcomes.add(new Outcome<>(null, e)); // a hung task (e.g. deadlock without detection)
                }
            }
            return outcomes;
        } finally {
            pool.shutdownNow();
        }
    }
}
