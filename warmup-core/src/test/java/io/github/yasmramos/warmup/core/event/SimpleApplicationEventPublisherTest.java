package io.github.yasmramos.warmup.core.event;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SimpleApplicationEventPublisherTest {

    static final class OrderPlaced {
        final String id;

        OrderPlaced(String id) {
            this.id = id;
        }
    }

    static final class OrderCancelled {
    }

    @Test
    void publishEvent_deliversOnlyToMatchingEventType() {
        SimpleApplicationEventPublisher publisher = new SimpleApplicationEventPublisher();
        AtomicInteger placed = new AtomicInteger();
        AtomicInteger cancelled = new AtomicInteger();

        publisher.addListener(OrderPlaced.class, event -> placed.incrementAndGet());
        publisher.addListener(OrderCancelled.class, event -> cancelled.incrementAndGet());

        publisher.publishEvent(new OrderPlaced("A1"));

        assertEquals(1, placed.get());
        assertEquals(0, cancelled.get());
    }

    @Test
    void removeListener_stopsFurtherDelivery() {
        SimpleApplicationEventPublisher publisher = new SimpleApplicationEventPublisher();
        AtomicInteger count = new AtomicInteger();
        Consumer<OrderPlaced> listener = event -> count.incrementAndGet();

        publisher.addListener(OrderPlaced.class, listener);
        assertTrue(publisher.removeListener(OrderPlaced.class, listener));

        publisher.publishEvent(new OrderPlaced("A1"));

        assertEquals(0, count.get());
        assertEquals(0, publisher.getListenerCount(OrderPlaced.class));
        assertFalse(publisher.removeListener(OrderPlaced.class, listener));
    }

    @Test
    void publishEvent_whenListenerThrows_stillInvokesRemainingListeners() {
        SimpleApplicationEventPublisher publisher = new SimpleApplicationEventPublisher();
        AtomicInteger invokedAfterFailure = new AtomicInteger();

        publisher.addListener(OrderPlaced.class, event -> {
            throw new IllegalStateException("boom");
        });
        publisher.addListener(OrderPlaced.class, event -> invokedAfterFailure.incrementAndGet());

        publisher.publishEvent(new OrderPlaced("A1"));

        assertEquals(1, invokedAfterFailure.get());
    }

    @Test
    void publishEvent_withExecutor_dispatchesAsynchronously() throws Exception {
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            SimpleApplicationEventPublisher publisher = new SimpleApplicationEventPublisher(executor);
            CountDownLatch delivered = new CountDownLatch(1);
            List<String> eventIds = new CopyOnWriteArrayList<>();

            publisher.addListener(OrderPlaced.class, event -> {
                eventIds.add(event.id);
                delivered.countDown();
            });

            publisher.publishEvent(new OrderPlaced("A1"));

            assertTrue(delivered.await(5, TimeUnit.SECONDS), "listener should run on the executor");
            assertEquals(List.of("A1"), eventIds);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    void concurrentRegistrationAndPublication_doesNotThrow() throws Exception {
        SimpleApplicationEventPublisher publisher = new SimpleApplicationEventPublisher();
        AtomicInteger delivered = new AtomicInteger();
        int threads = 8;
        int registrationsPerThread = 200;
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);

        try {
            for (int t = 0; t < threads; t++) {
                executor.submit(() -> {
                    try {
                        start.await();
                        for (int i = 0; i < registrationsPerThread; i++) {
                            publisher.addListener(OrderPlaced.class, event -> delivered.incrementAndGet());
                            publisher.publishEvent(new OrderPlaced("event"));
                        }
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } finally {
                        done.countDown();
                    }
                });
            }

            start.countDown();
            assertTrue(done.await(10, TimeUnit.SECONDS), "workers should finish");
        } finally {
            executor.shutdownNow();
        }

        assertEquals(threads * registrationsPerThread,
                publisher.getListenerCount(OrderPlaced.class));
        assertTrue(delivered.get() > 0);
    }

    @Test
    void nullArguments_areRejected() {
        SimpleApplicationEventPublisher publisher = new SimpleApplicationEventPublisher();

        assertThrows(NullPointerException.class,
                () -> publisher.addListener(null, event -> { }));
        assertThrows(NullPointerException.class,
                () -> publisher.addListener(OrderPlaced.class, null));
        assertThrows(NullPointerException.class,
                () -> publisher.publishEvent(null));
    }
}
