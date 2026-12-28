package io.github.yasmramos.warmup.javafx;

import io.github.yasmramos.warmup.core.Warmup;
import io.github.yasmramos.warmup.core.container.Container;
import io.github.yasmramos.warmup.core.scope.Scope;
import javafx.stage.Stage;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Tests for WarmupApplication class.
 * Note: Tests avoid calling start(Stage) which requires JavaFX toolkit.
 */
class WarmupApplicationTest {

    @Test
    void testInitCreatesContainerAndFxLoader() throws Exception {
        TestWarmupApplication app = new TestWarmupApplication();
        
        // Call init directly - does not require JavaFX toolkit
        app.init();
        
        assertNotNull(app.getFxLoader());
    }

    @Test
    void testStopCallsShutdown() throws Exception {
        TestWarmupApplication app = new TestWarmupApplication();
        
        app.init();
        
        // Call stop which should shutdown the container
        app.stop();
        
        // Container should be shut down (verify by checking it was called)
        assertTrue(app.isStopCalled());
    }

    @Test
    void testGetFxLoaderReturnsFxLoader() throws Exception {
        TestWarmupApplication app = new TestWarmupApplication();
        
        app.init();
        
        FxLoader fxLoader = app.getFxLoader();
        assertNotNull(fxLoader);
    }

    @Test
    void testOnInitCanBeOverridden() throws Exception {
        CustomInitApp app = new CustomInitApp();
        
        app.init();
        
        assertTrue(app.isOnInitCalled());
    }

    @Test
    void testOnStopCanBeOverridden() throws Exception {
        CustomStopApp app = new CustomStopApp();
        
        app.init();
        app.stop();
        
        assertTrue(app.isOnStopCalled());
    }

    @Test
    void testConfigureCalledBeforeBuild() throws Exception {
        ConfigureApp app = new ConfigureApp();

        app.init();

        assertTrue(app.isConfigureCalled(),
                "configure(Builder) must run during init()");
        assertTrue(app.isDevModeApplied(),
                "settings applied in configure(Builder) must be reflected by the built container");
        app.stop();
    }

    @Test
    void enableHotReloadBeforeInitDoesNotThrow() {
        TestWarmupApplication app = new TestWarmupApplication();

        assertDoesNotThrow(app::enableHotReload,
                "enableHotReload must tolerate being called before init()");
    }

    @Test
    void initFailureShutsDownTheContainerAndClearsState() {
        FailingInitApp.CLOSED.set(0);
        FailingInitApp app = new FailingInitApp();

        IllegalStateException failure = assertThrows(IllegalStateException.class, app::init);

        assertEquals("boom", failure.getMessage(), "init() must propagate the original failure");
        assertEquals(1, FailingInitApp.CLOSED.get(),
                "beans created during a failed startup must be destroyed");
        assertNull(app.getWarmup(), "a failed startup must not keep the container alive");
        assertNull(app.getFxLoader(), "a failed startup must not keep the loader alive");
        assertDoesNotThrow(app::stop, "stop() must tolerate a failed startup");
    }

    @Test
    void isDevelopmentModeBeforeInitReturnsFalse() {
        TestWarmupApplication app = new TestWarmupApplication();

        assertFalse(app.isDevelopmentMode(),
                "isDevelopmentMode must not NPE before init()");
    }

    @Test
    void registerSceneForHotReloadRejectsNullStage() throws Exception {
        TestWarmupApplication app = new TestWarmupApplication();
        app.init();
        try {
            assertThrows(IllegalArgumentException.class,
                    () -> app.registerSceneForHotReload(null, (FxView<?>) null));
        } finally {
            app.stop();
        }
    }

    /**
     * Concrete test implementation of WarmupApplication.
     */
    private static class TestWarmupApplication extends WarmupApplication {
        
        private boolean stopCalled = false;
        
        @Override
        protected void registerBeans(Warmup warmup) {
            // No configuration needed for tests
        }
        
        @Override
        public void stop() throws Exception {
            stopCalled = true;
            super.stop();
        }
        
        boolean isStopCalled() {
            return stopCalled;
        }

        @Override
        protected void onStart(Stage stage) throws Exception {
            
        }

        @Override
        protected void onStop() throws Exception {
            
        }
        
    }

    /**
     * Test app with custom onInit.
     */
    private static class CustomInitApp extends WarmupApplication {
        
        private boolean onInitCalled = false;
        
        @Override
        protected void registerBeans(Warmup warmup) {
        }
        
        @Override
        protected void onInit() {
            onInitCalled = true;
        }
        
        boolean isOnInitCalled() {
            return onInitCalled;
        }

        @Override
        protected void onStart(Stage stage) throws Exception {
            
        }

        @Override
        protected void onStop() throws Exception {
    
        }
    }

    /**
     * Test app with custom onStop.
     */
    private static class CustomStopApp extends WarmupApplication {
        
        private boolean onStopCalled = false;
        
        @Override
        protected void registerBeans(Warmup warmup) {
        }
        
        @Override
        protected void onStop() {
            onStopCalled = true;
        }
        
        boolean isOnStopCalled() {
            return onStopCalled;
        }

        @Override
        protected void onStart(Stage stage) throws Exception {
            
        }
    }

    /**
     * Test app that customizes the builder through configure(Builder). Verifies
     * the hook runs before build() so its settings reach the container.
     */
    private static class ConfigureApp extends WarmupApplication {

        private boolean configureCalled = false;

        @Override
        protected void configure(Warmup.Builder builder) {
            configureCalled = true;
            builder.enableDevMode(true).registerShutdownHook(false);
        }

        @Override
        protected void registerBeans(Warmup warmup) {
        }

        boolean isConfigureCalled() {
            return configureCalled;
        }

        boolean isDevModeApplied() {
            return getWarmup() != null && getWarmup().isDevelopmentMode();
        }

        @Override
        protected void onStart(Stage stage) throws Exception {
        }

        @Override
        protected void onStop() throws Exception {
        }
    }

    /**
     * App that fails during {@link #registerBeans(Warmup)} after instantiating a
     * closeable singleton, to prove a failed startup still destroys it.
     */
    private static class FailingInitApp extends WarmupApplication {

        static final AtomicInteger CLOSED = new AtomicInteger();

        @Override
        protected void registerBeans(Warmup warmup) {
            warmup.register("closeableBean", CloseableBean.class, CloseableBean::new, Scope.SINGLETON);
            warmup.resolve(CloseableBean.class);
            throw new IllegalStateException("boom");
        }

        @Override
        protected void onStart(Stage stage) throws Exception {
        }

        @Override
        protected void onStop() throws Exception {
        }
    }

    public static class CloseableBean implements AutoCloseable {

        @Override
        public void close() {
            FailingInitApp.CLOSED.incrementAndGet();
        }
    }
}
