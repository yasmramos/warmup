package io.github.yasmramos.warmup.javafx;

import io.github.yasmramos.warmup.core.Warmup;
import io.github.yasmramos.warmup.core.scope.Scope;
import javafx.stage.Stage;
import org.junit.jupiter.api.Test;
import org.testfx.framework.junit5.ApplicationTest;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * Reproduces the lifecycle of {@link WarmupApplication#start(Stage)} on a real
 * JavaFX thread and verifies that the window scope is active while
 * {@code onStart} runs (the primary stage path).
 */
class WindowScopeLifecycleTest extends ApplicationTest {

    private static final AtomicReference<Thread> ON_START_THREAD = new AtomicReference<>();

    @Test
    void onStartRunsOnFxThreadAndSharesWindowScope() throws Exception {
        StartApp.CREATED.set(0);
        StartApp.CLOSED.set(0);
        StartApp app = new StartApp();
        app.init();

        Stage[] holder = new Stage[1];
        AtomicReference<Thread> fxThread = new AtomicReference<>();
        interact(() -> {
            try {
                fxThread.set(Thread.currentThread());
                holder[0] = new Stage();
                app.start(holder[0]);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });

        assertSame(fxThread.get(), ON_START_THREAD.get(),
                "WarmupApplication.start must run on the JavaFX Application Thread");
        assertEquals(1, StartApp.CREATED.get(), "window-scoped bean should be created once");
        assertSame(StartApp.FIRST.get(), StartApp.SECOND.get(),
                "both resolutions inside start() must share the window scope");

        interact(() -> {
            try {
                app.stop();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            holder[0].close();
        });
    }

    @Test
    void hidingStageDestroysWindowScopedBeans() throws Exception {
        StartApp.CREATED.set(0);
        StartApp.CLOSED.set(0);
        StartApp app = new StartApp();
        app.init();

        Stage[] holder = new Stage[1];
        interact(() -> {
            holder[0] = new Stage();
            try {
                app.start(holder[0]);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            holder[0].show();
        });
        Stage stage = holder[0];

        assertEquals(1, StartApp.CREATED.get());
        assertEquals(0, StartApp.CLOSED.get(), "hiding the stage must not run before hide()");

        interact(stage::hide);

        assertEquals(1, StartApp.CLOSED.get(),
                "hiding the primary stage must destroy its window-scoped beans");

        interact(() -> {
            try {
                app.stop();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            stage.close();
        });
    }

    @Test
    void hidingAnyTrackedWindowDestroysItsWindowScopedBeans() throws Exception {
        Warmup warmup = Warmup.builder().registerShutdownHook(false).build();
        FxLoader loader = new FxLoader(warmup, false);
        AtomicInteger created = new AtomicInteger();
        AtomicInteger closed = new AtomicInteger();
        warmup.register("secondaryWindowBean", SecondaryWindowBean.class, () -> {
            created.incrementAndGet();
            return new SecondaryWindowBean(closed);
        }, Scope.CUSTOM, UiScopes.WINDOW);

        Stage[] holder = new Stage[1];
        interact(() -> {
            Stage stage = new Stage();
            holder[0] = stage;
            loader.withWindow(stage, () -> warmup.resolve(SecondaryWindowBean.class));
            stage.show();
        });

        assertEquals(1, created.get(), "the window-scoped bean should be created once");
        assertEquals(0, closed.get(), "hiding the window must not run before hide()");

        interact(holder[0]::hide);

        assertEquals(1, closed.get(),
                "hiding a window tracked by the loader must destroy its window-scoped beans");

        interact(() -> {
            loader.closeAll();
            holder[0].close();
            warmup.shutdown();
        });
    }

    static class SecondaryWindowBean implements AutoCloseable {

        private final AtomicInteger closed;

        SecondaryWindowBean(AtomicInteger closed) {
            this.closed = closed;
        }

        @Override
        public void close() {
            closed.incrementAndGet();
        }
    }

    static class StartApp extends WarmupApplication {

        static final AtomicInteger CREATED = new AtomicInteger();
        static final AtomicInteger CLOSED = new AtomicInteger();
        static final AtomicReference<WindowScopedBean> FIRST = new AtomicReference<>();
        static final AtomicReference<WindowScopedBean> SECOND = new AtomicReference<>();

        @Override
        protected void registerBeans(Warmup warmup) {
            warmup.register("windowScopedBean", WindowScopedBean.class, () -> {
                CREATED.incrementAndGet();
                return new WindowScopedBean();
            }, Scope.CUSTOM, UiScopes.WINDOW);
        }

        @Override
        protected void onStart(Stage stage) {
            ON_START_THREAD.set(Thread.currentThread());
            FIRST.set(getWarmup().resolve(WindowScopedBean.class));
            SECOND.set(getWarmup().resolve(WindowScopedBean.class));
        }

        @Override
        protected void onStop() {
        }
    }

    public static class WindowScopedBean implements AutoCloseable {

        @Override
        public void close() {
            StartApp.CLOSED.incrementAndGet();
        }
    }
}
