package io.github.yasmramos.warmup.core.event;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;

/**
 * Simple implementation of {@link ApplicationEventPublisher}.
 *
 * <p>Maintains a map of event type to list of listeners and dispatches events
 * either synchronously (default) or asynchronously when configured with an executor.</p>
 *
 * <p>Listener registration and publication are safe to call from multiple threads.
 * Listener failures are logged and never propagated to the publisher's caller.</p>
 *
 * @since 1.0.0
 */
public class SimpleApplicationEventPublisher implements ApplicationEventPublisher {

    private static final System.Logger LOG =
            System.getLogger(SimpleApplicationEventPublisher.class.getName());

    /**
     * Map of event type to list of listeners for that event type.
     * Uses ConcurrentHashMap for thread-safe access during registration and publishing,
     * and CopyOnWriteArrayList so a publish can iterate while another thread registers.
     */
    private final Map<Class<?>, List<Consumer<Object>>> listenersByType = new ConcurrentHashMap<>();

    /**
     * Optional executor for asynchronous event dispatching.
     * If null, events are dispatched synchronously.
     */
    private final ExecutorService executor;

    /**
     * Creates a new publisher with synchronous event dispatching.
     */
    public SimpleApplicationEventPublisher() {
        this.executor = null;
    }

    /**
     * Creates a new publisher with optional asynchronous event dispatching.
     * 
     * @param executor the executor for async dispatching, or null for synchronous
     */
    public SimpleApplicationEventPublisher(ExecutorService executor) {
        this.executor = executor;
    }

    /**
     * Registers a listener for a specific event type.
     * 
     * @param eventType the type of event to listen for
     * @param listener the listener to invoke when events of this type are published
     * @throws NullPointerException if eventType or listener is null
     */
    @SuppressWarnings("unchecked")
    public <T> void addListener(Class<T> eventType, Consumer<T> listener) {
        Objects.requireNonNull(eventType, "eventType must not be null");
        Objects.requireNonNull(listener, "listener must not be null");

        listenersByType.computeIfAbsent(eventType, k -> new CopyOnWriteArrayList<>())
            .add((Consumer<Object>) listener);
    }

    /**
     * Removes a listener for a specific event type.
     * 
     * @param eventType the type of event
     * @param listener the listener to remove
     * @return true if the listener was registered and removed, false otherwise
     */
    @SuppressWarnings("unchecked")
    public <T> boolean removeListener(Class<T> eventType, Consumer<T> listener) {
        Objects.requireNonNull(eventType, "eventType must not be null");
        Objects.requireNonNull(listener, "listener must not be null");
        
        List<Consumer<Object>> listeners = listenersByType.get(eventType);
        if (listeners == null) {
            return false;
        }
        return listeners.remove((Consumer<Object>) listener);
    }

    @Override
    public void publishEvent(Object event) {
        Objects.requireNonNull(event, "event must not be null");
        
        Class<?> eventType = event.getClass();
        List<Consumer<Object>> listeners = listenersByType.get(eventType);
        
        if (listeners == null || listeners.isEmpty()) {
            return;
        }

        if (executor != null) {
            for (Consumer<Object> listener : listeners) {
                try {
                    executor.submit(() -> invokeListener(listener, event, eventType));
                } catch (RejectedExecutionException e) {
                    LOG.log(System.Logger.Level.WARNING,
                            "Event listener executor rejected event of type " + eventType.getName(), e);
                }
            }
        } else {
            for (Consumer<Object> listener : listeners) {
                invokeListener(listener, event, eventType);
            }
        }
    }

    private static void invokeListener(Consumer<Object> listener, Object event, Class<?> eventType) {
        try {
            listener.accept(event);
        } catch (Exception e) {
            LOG.log(System.Logger.Level.WARNING,
                    "Event listener failed for event of type " + eventType.getName(), e);
        }
    }

    /**
     * Returns the number of listeners registered for a specific event type.
     * 
     * @param eventType the event type
     * @return the number of listeners for this type
     */
    public int getListenerCount(Class<?> eventType) {
        List<Consumer<Object>> listeners = listenersByType.get(eventType);
        return listeners != null ? listeners.size() : 0;
    }

    /**
     * Returns the total number of registered listeners across all event types.
     * 
     * @return total listener count
     */
    public int getTotalListenerCount() {
        return listenersByType.values().stream()
            .mapToInt(List::size)
            .sum();
    }
}
