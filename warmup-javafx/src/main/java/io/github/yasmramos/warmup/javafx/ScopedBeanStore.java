package io.github.yasmramos.warmup.javafx;

import io.github.yasmramos.warmup.annotations.PreDestroy;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Holds the bean instances of one UI scope (one view or one window).
 *
 * <p>Instances are cached by bean name, so repeated resolutions inside the
 * same scope return the same object. On {@link #close()} every instance is
 * destroyed in reverse creation order: {@code @PreDestroy} methods are invoked
 * first; if the class declares none, {@link AutoCloseable#close()} is used.</p>
 */
final class ScopedBeanStore implements AutoCloseable {

    private static final System.Logger LOG = System.getLogger(ScopedBeanStore.class.getName());
    private static final ClassValue<List<PreDestroyInvoker>> PRE_DESTROY_METHODS = new ClassValue<>() {
        @Override
        protected List<PreDestroyInvoker> computeValue(Class<?> type) {
            return findPreDestroyMethods(type);
        }
    };

    /**
     * A {@code @PreDestroy} method resolved once per class.
     *
     * <p>The handle is what gets invoked; the reflective {@link Method} is kept
     * only for classes whose module does not open their package to Warmup, in
     * which case {@code privateLookupIn} fails and the old path runs.</p>
     */
    private record PreDestroyInvoker(MethodHandle handle, Method method) {

        void invoke(Object bean) throws Throwable {
            if (handle != null) {
                handle.invoke(bean);
            } else {
                method.invoke(bean);
            }
        }
    }

    private final Map<String, Object> beans = new LinkedHashMap<>();
    private final AtomicBoolean destroyed = new AtomicBoolean();

    /**
     * Returns the bean with the given name, creating it on first use.
     *
     * <p>The store is synchronized because a factory may recursively resolve
     * its own dependencies. Java's intrinsic locks are reentrant, so nested
     * resolutions on the same thread work as expected.</p>
     */
    @SuppressWarnings("unchecked")
    synchronized <T> T get(String beanName, java.util.function.Supplier<T> factory) {
        if (destroyed.get()) {
            throw new IllegalStateException(
                    "Cannot resolve '" + beanName + "': this UI scope has already been closed");
        }
        if (beans.containsKey(beanName)) {
            return (T) beans.get(beanName);
        }
        T created = factory.get();
        if (created == null) {
            throw new IllegalStateException(
                    "Factory for bean '" + beanName + "' returned null; UI-scoped beans must not be null");
        }
        beans.put(beanName, created);
        return created;
    }

    synchronized void remove(String beanName) {
        beans.remove(beanName);
    }

    synchronized boolean isEmpty() {
        return beans.isEmpty();
    }

    @Override
    public void close() {
        if (!destroyed.compareAndSet(false, true)) {
            return;
        }

        List<Object> snapshot;
        synchronized (this) {
            snapshot = new ArrayList<>(beans.values());
            beans.clear();
        }

        // Reverse creation order: dependents are destroyed before their dependencies.
        for (int i = snapshot.size() - 1; i >= 0; i--) {
            destroyBean(snapshot.get(i));
        }
    }

    private static void destroyBean(Object bean) {
        if (bean == null) {
            return;
        }

        List<PreDestroyInvoker> methods = PRE_DESTROY_METHODS.get(bean.getClass());

        if (methods.isEmpty()) {
            if (bean instanceof AutoCloseable closeable) {
                try {
                    closeable.close();
                } catch (Exception e) {
                    LOG.log(System.Logger.Level.WARNING,
                            "Exception while closing scoped bean " + bean.getClass().getName(), e);
                }
            }
            return;
        }

        for (PreDestroyInvoker invoker : methods) {
            try {
                invoker.invoke(bean);
            } catch (RuntimeException | ReflectiveOperationException e) {
                LOG.log(System.Logger.Level.WARNING,
                        "Exception while invoking @PreDestroy on " + bean.getClass().getName(), e);
            } catch (Error e) {
                throw e;
            } catch (Throwable checked) {
                LOG.log(System.Logger.Level.WARNING,
                        "Exception while invoking @PreDestroy on " + bean.getClass().getName(), checked);
            }
        }
    }

    private static List<PreDestroyInvoker> findPreDestroyMethods(Class<?> type) {
        List<PreDestroyInvoker> methods = new ArrayList<>();
        Set<String> seenSignatures = new HashSet<>();
        for (Class<?> current = type; current != null && current != Object.class; current = current.getSuperclass()) {
            List<Method> declared = new ArrayList<>();
            for (Method method : current.getDeclaredMethods()) {
                if (!method.isAnnotationPresent(PreDestroy.class)
                        || method.getParameterCount() != 0
                        || Modifier.isStatic(method.getModifiers())
                        || method.isSynthetic()
                        || method.isBridge()) {
                    continue;
                }
                // A subclass override is the most-derived implementation. Invoking
                // the superclass Method would dispatch virtually to the override
                // and run it twice, so keep only the first (most-derived) one.
                if (!seenSignatures.add(method.getName())) {
                    continue;
                }
                declared.add(method);
            }
            declared.sort(Comparator.comparing(Method::getName));
            for (Method method : declared) {
                try {
                    MethodHandle handle = preDestroyHandle(method);
                    if (handle == null && !method.trySetAccessible()) {
                        LOG.log(System.Logger.Level.WARNING,
                                "Cannot access @PreDestroy method " + method + "; skipping");
                        continue;
                    }
                    methods.add(new PreDestroyInvoker(handle, method));
                } catch (SecurityException e) {
                    LOG.log(System.Logger.Level.WARNING,
                            "Cannot access @PreDestroy method " + method + "; skipping", e);
                }
            }
        }
        return Collections.unmodifiableList(methods);
    }

    private static MethodHandle preDestroyHandle(Method method) {
        try {
            MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(
                    method.getDeclaringClass(), MethodHandles.lookup());
            return lookup.findVirtual(method.getDeclaringClass(), method.getName(),
                    MethodType.methodType(void.class));
        } catch (IllegalAccessException | NoSuchMethodException notAvailable) {
            return null;
        }
    }
}
