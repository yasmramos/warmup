package io.github.yasmramos.warmup.javafx;

import io.github.yasmramos.warmup.core.scope.ScopeHandler;
import javafx.stage.Window;
import javafx.stage.WindowEvent;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Scope handler for beans bound to a JavaFX {@link Window} ({@link WindowScoped}).
 *
 * <p>Each window owns one context. The {@link FxLoader} makes the context of
 * the window current while its views are loaded and while
 * {@link FxLoader#withWindow(Window, Runnable)} runs. Contexts are destroyed
 * when the window is closed or hidden, so windows created outside
 * {@code WarmupApplication} do not leak their window-scoped beans.</p>
 */
public final class WindowScopeHandler implements ScopeHandler {

    private final Map<Window, ScopedBeanStore> scopes = new ConcurrentHashMap<>();
    private final ThreadLocal<Deque<ScopedBeanStore>> activeScopes = new ThreadLocal<>();

    /**
     * Returns the context for the given window, creating it on first use and
     * binding its lifetime to the window: hiding the window destroys the
     * context, so window-scoped beans are released even for windows that
     * {@code WarmupApplication} does not track (secondary stages, dialogs).
     */
    ScopedBeanStore scopeFor(Window window) {
        if (window == null) {
            throw new IllegalArgumentException("window cannot be null");
        }
        return scopes.computeIfAbsent(window, key -> {
            key.addEventHandler(WindowEvent.WINDOW_HIDDEN, event -> close(key));
            return new ScopedBeanStore();
        });
    }

    void activate(ScopedBeanStore scope) {
        if (scope == null) {
            return;
        }
        Deque<ScopedBeanStore> stack = activeScopes.get();
        if (stack == null) {
            stack = new ArrayDeque<>();
            activeScopes.set(stack);
        }
        stack.push(scope);
    }

    void deactivate(ScopedBeanStore scope) {
        Deque<ScopedBeanStore> stack = activeScopes.get();
        if (stack == null) {
            return;
        }
        if (!stack.isEmpty() && stack.peek() == scope) {
            stack.pop();
        } else {
            stack.remove(scope);
        }
        if (stack.isEmpty()) {
            activeScopes.remove();
        }
    }

    boolean isActive(ScopedBeanStore scope) {
        Deque<ScopedBeanStore> stack = activeScopes.get();
        return stack != null && stack.contains(scope);
    }

    ScopedBeanStore currentScope() {
        Deque<ScopedBeanStore> stack = activeScopes.get();
        return (stack == null || stack.isEmpty()) ? null : stack.peek();
    }

    /**
     * Destroys the context of a window. Called when the window is hidden.
     */
    void close(Window window) {
        if (window == null) {
            return;
        }
        ScopedBeanStore scope = scopes.remove(window);
        if (scope != null) {
            deactivate(scope);
            scope.close();
        }
    }

    /**
     * Removes a window context that was created but never populated, for
     * example when a view load fails before resolving any window-scoped bean.
     */
    void removeIfEmpty(Window window) {
        if (window == null) {
            return;
        }
        ScopedBeanStore scope = scopes.get(window);
        if (scope != null && scope.isEmpty() && scopes.remove(window, scope)) {
            deactivate(scope);
            scope.close();
        }
    }

    /**
     * Destroys every window context created by this handler.
     */
    void closeAll() {
        Deque<ScopedBeanStore> stack = activeScopes.get();
        if (stack != null) {
            stack.clear();
            activeScopes.remove();
        }
        for (Window window : scopes.keySet()) {
            close(window);
        }
        scopes.clear();
    }

    int scopeCount() {
        return scopes.size();
    }

    @Override
    public <T> T get(String beanName, Supplier<T> factory) {
        ScopedBeanStore scope = currentScope();
        if (scope == null) {
            throw new IllegalStateException(
                    "No active WINDOW scope while resolving '" + beanName + "'. "
                    + "Load the view inside WarmupApplication#onStart, or wrap the resolution "
                    + "in FxLoader#withWindow(window, ...).");
        }
        return scope.get(beanName, factory);
    }

    @Override
    public void remove(String beanName) {
        ScopedBeanStore scope = currentScope();
        if (scope != null) {
            scope.remove(beanName);
        }
    }

    @Override
    public void destroy() {
        ScopedBeanStore scope = currentScope();
        if (scope != null) {
            deactivate(scope);
            scope.close();
            scopes.values().remove(scope);
        }
    }
}
