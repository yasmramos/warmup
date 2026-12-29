package io.github.yasmramos.warmup.javafx;

import io.github.yasmramos.warmup.annotations.Inject;
import io.github.yasmramos.warmup.core.Warmup;
import io.github.yasmramos.warmup.core.jit.CompiledFactory;
import io.github.yasmramos.warmup.core.jit.CompilationException;
import io.github.yasmramos.warmup.core.jit.CompilationStats;
import io.github.yasmramos.warmup.core.jit.JITCompiler;
import io.github.yasmramos.warmup.core.scope.Scope;
import javafx.application.Platform;
import javafx.scene.Parent;
import javafx.scene.Scene;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.ResourceBundle;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import org.testfx.framework.junit5.ApplicationTest;

class FxLoaderTest extends ApplicationTest {

    private static final String TEST_CSS = "/io/github/yasmramos/warmup/javafx/test.css";

    private FxLoader fxLoader;
    private Warmup warmup;

    @BeforeEach
    void setUp() {
        warmup = Warmup.builder().build();
        fxLoader = new FxLoader(warmup, false);
    }

    @Test
    void testFieldInjectionWithInject() throws Exception {
        // Register TestService as a bean
        warmup.register("testService", TestService.class, TestService::new, Scope.SINGLETON);

        // Register TestController with a factory that handles @Inject field injection
        // Since the processor doesn't run for test classes, we manually create a factory
        // that simulates what the annotation processor would generate
        warmup.register("testController", TestController.class, () -> {
            TestController controller = new TestController();
            // Manually inject the service (simulating what the generated factory would do)
            controller.service = warmup.resolve(TestService.class);
            return controller;
        }, Scope.PROTOTYPE);

        // CreateController returns the injected controller instance
        TestController controller = fxLoader.createController(TestController.class);

        // Verify that the field was injected via @Inject
        assertNotNull(controller.getService(), "Service should be injected via @Inject");
        assertEquals("TestService", controller.getService().getName());
    }

    @Test
    void testCreateControllerWithUnregisteredController_ThrowsException() {
        // UnregisteredController is NOT registered in the container
        // FxLoader should throw IllegalStateException since fallback was removed
        assertThrows(IllegalStateException.class, () -> {
            fxLoader.createController(UnregisteredController.class);
        }, "Should throw exception for unregistered controller");
    }

    @Test
    void testLoadControllerWithAnnotationAndFxml() throws Exception {
        // Register TestService as a bean
        warmup.register("testService", TestService.class, TestService::new, Scope.SINGLETON);

        // Register TestControllerWithFxml with a factory that handles @Inject field injection
        warmup.register("testControllerWithFxml", TestControllerWithFxml.class, () -> {
            TestControllerWithFxml controller = new TestControllerWithFxml();
            controller.service = warmup.resolve(TestService.class);
            return controller;
        }, Scope.PROTOTYPE);

        // Load FXML using auto-loading from @FxController annotation
        var root = fxLoader.loadController(TestControllerWithFxml.class);

        // Verify that the FXML was loaded
        assertNotNull(root, "FXML root should not be null");

        // Verify that the controller was created and injected by the container
        TestControllerWithFxml cachedController = (TestControllerWithFxml) fxLoader.getCachedController(TestControllerWithFxml.class);
        if (cachedController == null) {
            // Controller might not be cached if it's prototype, resolve directly
            cachedController = warmup.resolve(TestControllerWithFxml.class);
        }
        assertNotNull(cachedController.getService(), "Service should be injected via @Inject");
        assertEquals("TestService", cachedController.getService().getName());
    }

    @Test
    void testLoadViewReturnsControllerForPrototype() throws Exception {
        warmup.register("testService", TestService.class, TestService::new, Scope.SINGLETON);
        warmup.register("testControllerWithFxml", TestControllerWithFxml.class, () -> {
            TestControllerWithFxml controller = new TestControllerWithFxml();
            controller.service = warmup.resolve(TestService.class);
            return controller;
        }, Scope.PROTOTYPE);

        FxView<TestControllerWithFxml> view = fxLoader.loadView(TestControllerWithFxml.class);

        assertNotNull(view.root(), "View root should be loaded");
        assertNotNull(view.controller(), "Prototype controllers must be returned with the view");
        assertEquals("TestService", view.controller().getService().getName());
        assertEquals(TestControllerWithFxml.class, view.controllerClass());
        assertNotNull(view.resourceBundle(), "bundle() from @FxController should be loaded automatically");
        assertTrue(view.root().getStylesheets().stream().anyMatch(uri -> uri.endsWith("test.css")),
                "css() from @FxController should be applied to the root");
    }

    @Test
    void testLoadView_fromNonFxThread_timesOutInsteadOfHanging() throws Exception {
        // Occupy the FX thread with a task that blocks until we release it, so a
        // load dispatched from another thread can never run. Bound the wait so
        // loadView fails with an IOException instead of blocking the caller.
        CountDownLatch fxBusy = new CountDownLatch(1);
        CountDownLatch releaseFx = new CountDownLatch(1);
        Platform.runLater(() -> {
            fxBusy.countDown();
            try {
                releaseFx.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        assertTrue(fxBusy.await(10, TimeUnit.SECONDS), "FX thread should pick up the blocking task");

        fxLoader.setFxDispatchTimeoutSeconds(1);
        warmup.register("testService", TestService.class, TestService::new, Scope.SINGLETON);
        warmup.register("testControllerWithFxml", TestControllerWithFxml.class, () -> {
            TestControllerWithFxml controller = new TestControllerWithFxml();
            controller.service = warmup.resolve(TestService.class);
            return controller;
        }, Scope.PROTOTYPE);

        try {
            IOException timeout = assertThrows(IOException.class,
                    () -> fxLoader.loadView(TestControllerWithFxml.class),
                    "loadView from a non-FX thread must fail instead of hanging");
            assertTrue(timeout.getMessage().contains("Timed out"),
                    "Timeout message should explain the FX-thread wait: " + timeout.getMessage());
        } finally {
            releaseFx.countDown();
        }
    }

    @Test
    void testStopFileWatching_doesNotThrowNpe() throws Exception {
        Path watchDir = Files.createTempDirectory("warmup-fx-watch");
        try {
            FxLoader loader = new FxLoader(warmup, true);
            loader.startFileWatching(watchDir.toString());
            loader.stopFileWatching();

            // Race under test: stopFileWatching() nulls the watchService while
            // the background loop has already passed the `watching` check, so
            // its next `watchService.take()` would dereference null. Reproduce
            // that exact state and run the loop; it must exit instead of NPE.
            Field watchingField = FxLoader.class.getDeclaredField("watching");
            watchingField.setAccessible(true);
            watchingField.setBoolean(loader, true);

            Method watchLoop = FxLoader.class.getDeclaredMethod("watchLoop");
            watchLoop.setAccessible(true);

            assertDoesNotThrow(() -> watchLoop.invoke(loader),
                    "watchLoop must not NPE when the WatchService has been closed");
        } finally {
            Files.deleteIfExists(watchDir);
        }
    }

    @Test
    void testReloadController_preservesBundleAndClass() throws Exception {
        warmup.register("testService", TestService.class, TestService::new, Scope.SINGLETON);
        warmup.register("testControllerWithFxml", TestControllerWithFxml.class, () -> {
            TestControllerWithFxml controller = new TestControllerWithFxml();
            controller.service = warmup.resolve(TestService.class);
            return controller;
        }, Scope.PROTOTYPE);

        // Initial load tracks the FXML under the controller#path key, carrying
        // the controller class and the @FxController bundle.
        FxView<TestControllerWithFxml> initial = fxLoader.loadView(TestControllerWithFxml.class);
        ResourceBundle initialBundle = initial.resourceBundle();
        assertNotNull(initialBundle, "Initial load must resolve the @FxController bundle");

        // Reloading must reuse the tracked entry. Passing the tracking key as a
        // raw path would instead create a second entry with a null controller
        // class and no bundle, i.e. a reload against the wrong configuration.
        Parent reloaded = fxLoader.reloadController(TestControllerWithFxml.class);

        assertNotNull(reloaded, "reloadController must reload the tracked FXML");
        assertNotSame(initial.root(), reloaded, "Reload must produce a new root");

        Map<String, Object> tracked = trackedFxmlEntries();
        assertEquals(1, tracked.size(),
                "Reload must reuse the tracked entry instead of adding one keyed by path");

        Object entry = tracked.values().iterator().next();
        Field controllerField = entry.getClass().getDeclaredField("controllerClass");
        controllerField.setAccessible(true);
        assertEquals(TestControllerWithFxml.class, controllerField.get(entry),
                "Reload must preserve the tracked controller class");

        Field bundleField = entry.getClass().getDeclaredField("resourceBundle");
        bundleField.setAccessible(true);
        ResourceBundle reloadedBundle = (ResourceBundle) bundleField.get(entry);
        assertNotNull(reloadedBundle, "Reload must preserve the resource bundle");
        assertEquals(initialBundle.getBaseBundleName(), reloadedBundle.getBaseBundleName(),
                "Reload must reuse the same bundle as the initial load");
    }

    private void registerTestController() {
        warmup.register("testService", TestService.class, TestService::new, Scope.SINGLETON);
        warmup.register("testControllerWithFxml", TestControllerWithFxml.class, () -> {
            TestControllerWithFxml controller = new TestControllerWithFxml();
            controller.service = warmup.resolve(TestService.class);
            return controller;
        }, Scope.PROTOTYPE);
    }

    private static String onlyStylesheet(Parent root) {
        List<String> stylesheets = new ArrayList<>(root.getStylesheets());
        assertEquals(1, stylesheets.size(), "Expected exactly one stylesheet: " + stylesheets);
        return stylesheets.get(0);
    }

    private static void runOnFxAndWait(Runnable action) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Platform.runLater(() -> {
            try {
                action.run();
            } catch (Throwable t) {
                failure.set(t);
            } finally {
                done.countDown();
            }
        });
        assertTrue(done.await(10, TimeUnit.SECONDS), "The JavaFX thread did not run the task in time");
        if (failure.get() != null) {
            throw new AssertionError("Task failed on the JavaFX thread", failure.get());
        }
    }

    private Map<String, Object> trackedFxmlEntries() throws Exception {
        return trackedFxmlEntries(fxLoader);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> trackedFxmlEntries(FxLoader loader) throws Exception {
        Field field = FxLoader.class.getDeclaredField("loadedFxmlMap");
        field.setAccessible(true);
        return (Map<String, Object>) field.get(loader);
    }

    private static boolean isWatching(FxLoader loader) throws Exception {
        Field field = FxLoader.class.getDeclaredField("watching");
        field.setAccessible(true);
        return field.getBoolean(loader);
    }

    private static Object watchServiceOf(FxLoader loader) throws Exception {
        Field field = FxLoader.class.getDeclaredField("watchService");
        field.setAccessible(true);
        return field.get(loader);
    }

    private static Object watchExecutorOf(FxLoader loader) throws Exception {
        Field field = FxLoader.class.getDeclaredField("watchExecutor");
        field.setAccessible(true);
        return field.get(loader);
    }

    @Test
    void testRootReplacersAreScopedPerFxml() throws Exception {
        warmup.register("secondController", SecondController.class, SecondController::new, Scope.PROTOTYPE);
        warmup.register("testService", TestService.class, TestService::new, Scope.SINGLETON);
        warmup.register("testControllerWithFxml", TestControllerWithFxml.class, () -> {
            TestControllerWithFxml controller = new TestControllerWithFxml();
            controller.service = warmup.resolve(TestService.class);
            return controller;
        }, Scope.PROTOTYPE);

        assertNotNull(fxLoader.loadController(TestControllerWithFxml.class));
        assertNotNull(fxLoader.loadController(SecondController.class));

        AtomicInteger firstReloads = new AtomicInteger();
        AtomicInteger secondReloads = new AtomicInteger();
        fxLoader.registerRootReplacer(TestControllerWithFxml.class.getAnnotation(FxController.class).fxml(),
                root -> firstReloads.incrementAndGet());
        fxLoader.registerRootReplacer(SecondController.class.getAnnotation(FxController.class).fxml(),
                root -> secondReloads.incrementAndGet());

        fxLoader.reloadController(TestControllerWithFxml.class);

        assertEquals(1, firstReloads.get(), "Replacer for the reloaded FXML should fire");
        assertEquals(0, secondReloads.get(), "Replacer for a different FXML must not fire");
    }

    @Test
    void testReloadAllReloadsEveryTrackedView() throws Exception {
        warmup.register("secondController", SecondController.class, SecondController::new, Scope.PROTOTYPE);
        warmup.register("testService", TestService.class, TestService::new, Scope.SINGLETON);
        warmup.register("testControllerWithFxml", TestControllerWithFxml.class, () -> {
            TestControllerWithFxml controller = new TestControllerWithFxml();
            controller.service = warmup.resolve(TestService.class);
            return controller;
        }, Scope.PROTOTYPE);

        fxLoader.loadController(TestControllerWithFxml.class);
        fxLoader.loadController(SecondController.class);

        assertEquals(2, fxLoader.reloadAll().size(), "reloadAll() should reload each tracked view once");
    }

    @Test
    void reloadAll_sameFxmlByPathAndClass_reloadsBothViews() throws Exception {
        warmup.register("testControllerWithFxml", TestControllerWithFxml.class,
                TestControllerWithFxml::new, Scope.PROTOTYPE);
        String path = TestControllerWithFxml.class.getAnnotation(FxController.class).fxml();
        var byPath = fxLoader.loadView(path);
        var byClass = fxLoader.loadView(TestControllerWithFxml.class);
        Map<String, Object> originals = Map.copyOf(trackedFxmlEntries());
        assertNotSame(byPath.controller(), byClass.controller());
        assertNotSame(byPath.root(), byClass.root());

        List<Parent> replacements = new ArrayList<>();
        fxLoader.registerRootReplacer(path, replacements::add);

        List<Parent> roots = fxLoader.reloadAll();

        assertEquals(2, roots.size());
        assertEquals(roots, replacements);
        assertNotSame(roots.get(0), roots.get(1));
        assertFalse(roots.contains(byPath.root()));
        assertFalse(roots.contains(byClass.root()));

        Map<String, Object> reloaded = trackedFxmlEntries();
        assertEquals(originals.keySet(), reloaded.keySet());
        originals.forEach((key, entry) -> assertNotSame(entry, reloaded.get(key), key));
    }

    @Test
    void testLoadControllerWithoutAnnotation_ThrowsIllegalArgumentException() {
        // UnregisteredController is NOT annotated with @FxController
        assertThrows(IllegalArgumentException.class, () -> {
            fxLoader.loadController(UnregisteredController.class);
        }, "Should throw IllegalArgumentException for controller without @FxController");
    }

    @Test
    void testLoadControllerWithEmptyFxml_ThrowsIllegalArgumentException() {
        // TestControllerWithEmptyFxml has @FxController but empty fxml()
        assertThrows(IllegalArgumentException.class, () -> {
            fxLoader.loadController(TestControllerWithEmptyFxml.class);
        }, "Should throw IllegalArgumentException for controller with empty fxml()");
    }

    @Test
    void testLoadControllerWithFxmlNotFound_ThrowsIOException() {
        // Register the controller but the FXML file doesn't exist
        warmup.register("testControllerWithMissingFxml", TestControllerWithMissingFxml.class, () -> {
            TestControllerWithMissingFxml controller = new TestControllerWithMissingFxml();
            return controller;
        }, Scope.PROTOTYPE);

        assertThrows(IOException.class, () -> {
            fxLoader.loadController(TestControllerWithMissingFxml.class);
        }, "Should throw IOException when FXML file is not found");
    }

    @Test
    void testEnableHotReloadDoesNotThrowNPE() {
        // Simulate calling enableHotReload before fxLoader is initialized
        // This tests the null-check fix in WarmupApplication.enableHotReload()
        // We test directly by calling clearCache on a null scenario

        // Create a new FxLoader and immediately clear cache - should not throw
        assertDoesNotThrow(() -> fxLoader.clearCache());
    }

    @Test
    void testDevelopmentModeCanBeChangedAtRuntime() {
        // Initially development mode is false
        assertFalse(fxLoader.isDevelopmentMode());

        // Enable development mode at runtime
        fxLoader.setDevelopmentMode(true);
        assertTrue(fxLoader.isDevelopmentMode());

        // Disable development mode at runtime
        fxLoader.setDevelopmentMode(false);
        assertFalse(fxLoader.isDevelopmentMode());
    }

    @Test
    void testHotReloadReturnsNewControllerInstance() throws Exception {
        // Register TestService
        warmup.register("testService", TestService.class, TestService::new, Scope.SINGLETON);

        // Use an atomic counter to track controller creations
        AtomicInteger creationCount = new AtomicInteger(0);

        // Register TestController with a factory that tracks creations
        warmup.register("testController", TestController.class, () -> {
            TestController controller = new TestController();
            controller.service = warmup.resolve(TestService.class);
            controller.instanceId = creationCount.incrementAndGet();
            return controller;
        }, Scope.PROTOTYPE);

        // Enable development mode
        fxLoader.setDevelopmentMode(true);

        // First resolution
        TestController first = fxLoader.createController(TestController.class);
        assertNotNull(first);
        int firstId = first.instanceId;

        // Second resolution in dev mode should get a new instance (cache cleared)
        TestController second = fxLoader.createController(TestController.class);
        assertNotNull(second);
        int secondId = second.instanceId;

        // In development mode, each call should get a new instance due to cache clearing
        assertNotEquals(firstId, secondId, "In development mode, controllers should be recreated");
    }

    @Test
    void testHotReloadIntegrationWithContainer() throws Exception {
        // Register TestService
        warmup.register("testService", TestService.class, TestService::new, Scope.SINGLETON);

        AtomicInteger creationCount = new AtomicInteger(0);

        // Register TestControllerWithFxml with tracking
        warmup.register("testControllerWithFxml", TestControllerWithFxml.class, () -> {
            TestControllerWithFxml controller = new TestControllerWithFxml();
            controller.service = warmup.resolve(TestService.class);
            controller.instanceId = creationCount.incrementAndGet();
            return controller;
        }, Scope.PROTOTYPE);

        // Enable development mode
        fxLoader.setDevelopmentMode(true);

        // Load FXML first time
        Parent firstRoot = fxLoader.loadController(TestControllerWithFxml.class);
        assertNotNull(firstRoot);

        // Trigger reload on the controller bean
        boolean reloaded = warmup.hotReload().reload("testControllerWithFxml");
        assertTrue(reloaded, "Container should reload the bean");

        // Clear cache and load again - should get new controller
        fxLoader.clearCache();
        Parent secondRoot = fxLoader.loadController(TestControllerWithFxml.class);
        assertNotNull(secondRoot);

        // Roots should be different instances (new FXML load)
        assertNotSame(firstRoot, secondRoot, "Reloaded FXML should produce a new root");
    }

    @Test
    void testSceneRootReplacerCallback() throws Exception {
        // Register TestService
        warmup.register("testService", TestService.class, TestService::new, Scope.SINGLETON);

        // Register TestControllerWithFxml
        warmup.register("testControllerWithFxml", TestControllerWithFxml.class, () -> {
            TestControllerWithFxml controller = new TestControllerWithFxml();
            controller.service = warmup.resolve(TestService.class);
            return controller;
        }, Scope.PROTOTYPE);

        // Track callback invocations
        final Parent[] capturedRoots = new Parent[1];
        fxLoader.setSceneRootReplacer(root -> capturedRoots[0] = root);

        interact(() -> {
            try {
                // Load FXML
                Parent root = fxLoader.loadController(TestControllerWithFxml.class);
                assertNotNull(root);
            } catch (IOException ex) {
                System.getLogger(FxLoaderTest.class.getName()).log(System.Logger.Level.ERROR, (String) null, ex);
            }
        });

        // The callback is invoked during reload, not initial load
        // So capturedRoots[0] should be null after initial load
        assertNull(capturedRoots[0]);

        interact(() -> {
            try {
                // Now trigger reload
                Parent reloadedRoot = fxLoader.reloadController(TestControllerWithFxml.class);
                assertNotNull(reloadedRoot);
                // Callback should have been invoked with the reloaded root
                assertNotNull(capturedRoots[0]);
                assertSame(reloadedRoot, capturedRoots[0], "Callback should receive the reloaded root");
            } catch (IOException ex) {
                System.getLogger(FxLoaderTest.class.getName()).log(System.Logger.Level.ERROR, (String) null, ex);
            }
        });

    }

    @Test
    void testReloadFxmlTracksAndReloads() throws Exception {
        // Register TestService
        warmup.register("testService", TestService.class, TestService::new, Scope.SINGLETON);

        // Register TestControllerWithFxml
        warmup.register("testControllerWithFxml", TestControllerWithFxml.class, () -> {
            TestControllerWithFxml controller = new TestControllerWithFxml();
            controller.service = warmup.resolve(TestService.class);
            return controller;
        }, Scope.PROTOTYPE);

        // Initial load
        Parent firstRoot = fxLoader.loadController(TestControllerWithFxml.class);
        assertNotNull(firstRoot);

        // Reload the controller
        Parent secondRoot = fxLoader.reloadController(TestControllerWithFxml.class);
        assertNotNull(secondRoot);

        // Should get a different root instance
        assertNotSame(firstRoot, secondRoot, "Reloaded FXML should produce a new root instance");
    }

    @Test
    void testLoadControllerPropagatesControllerFactoryFailure() {
        // A failing controller factory must surface to the caller instead of
        // being swallowed (and must not leave a null root behind).
        warmup.register("testControllerWithFxml", TestControllerWithFxml.class, () -> {
            throw new IllegalStateException("controller creation failed");
        }, Scope.PROTOTYPE);

        // FXMLLoader wraps parsing/controller failures in LoadException (an IOException).
        IOException failure = assertThrows(IOException.class,
                () -> fxLoader.loadController(TestControllerWithFxml.class),
                "Controller factory failures should propagate");

        Throwable current = failure;
        boolean foundCause = false;
        while (current != null) {
            if (current instanceof IllegalStateException && "controller creation failed".equals(current.getMessage())) {
                foundCause = true;
                break;
            }
            current = current.getCause();
        }
        assertTrue(foundCause, "Expected the original IllegalStateException in the cause chain");
    }

    @Test
    void testCssLoadAndTracking() {
        // An existing stylesheet is resolved and tracked for hot-reload
        String cssUrl = fxLoader.loadCss("/io/github/yasmramos/warmup/javafx/test.css");
        assertNotNull(cssUrl, "Existing stylesheet should resolve to a URL");

        // A missing stylesheet resolves to null
        assertNull(fxLoader.loadCss("/io/github/yasmramos/warmup/javafx/missing.css"));
    }

    @Test
    void testRegisterAndUnregisterScene() {
        interact(() -> {
            javafx.scene.layout.StackPane root = new javafx.scene.layout.StackPane();
            javafx.scene.Scene scene = new javafx.scene.Scene(root);

            fxLoader.registerScene(scene);
            fxLoader.registerScene(scene); // duplicate registrations are ignored
            fxLoader.registerScene(null);  // nulls are ignored
            fxLoader.unregisterScene(scene);
        });
    }

    @Test
    void testLoadFxmlWithMissingResourceThrowsIOException() {
        assertThrows(IOException.class,
                () -> fxLoader.loadFxml("/io/github/yasmramos/warmup/javafx/missing.fxml"));
    }

    @Test
    void reloadCssAppliesAVersionedUrlToRegisteredScenes() throws Exception {
        String baseUrl = fxLoader.loadCss(TEST_CSS);
        assertNotNull(baseUrl, "The test stylesheet must resolve");
        assertFalse(baseUrl.contains("warmupReload="),
                "The first load must use the plain resource URL");

        Scene[] holder = new Scene[1];
        runOnFxAndWait(() -> {
            Scene scene = new Scene(new javafx.scene.layout.StackPane());
            scene.getStylesheets().add(baseUrl);
            fxLoader.registerScene(scene);
            holder[0] = scene;
        });

        fxLoader.reloadCss(TEST_CSS);
        runOnFxAndWait(() -> {
        });

        List<String> afterFirstReload = new ArrayList<>(holder[0].getStylesheets());
        assertEquals(1, afterFirstReload.size(),
                "The previous stylesheet URL must be replaced, not kept: " + afterFirstReload);
        assertTrue(afterFirstReload.get(0).contains("warmupReload=1"),
                "Reloaded stylesheets need a cache-busting version: " + afterFirstReload.get(0));

        fxLoader.reloadCss(TEST_CSS);
        runOnFxAndWait(() -> {
        });

        List<String> afterSecondReload = new ArrayList<>(holder[0].getStylesheets());
        assertEquals(1, afterSecondReload.size(),
                "Every reload must leave a single stylesheet URL: " + afterSecondReload);
        assertTrue(afterSecondReload.get(0).contains("warmupReload=2"),
                "Each reload must use a new version: " + afterSecondReload.get(0));
    }

    @Test
    void reloadCssRefreshesRootStylesheetsDeclaredOnTheController() throws Exception {
        registerTestController();

        FxView<TestControllerWithFxml> view = fxLoader.loadView(TestControllerWithFxml.class);
        String initialUrl = onlyStylesheet(view.root());
        assertTrue(initialUrl.endsWith("test.css"),
                "@FxController(css = ...) must be applied to the root: " + initialUrl);

        fxLoader.reloadCss(TEST_CSS);
        runOnFxAndWait(() -> {
        });

        String reloadedUrl = onlyStylesheet(view.root());
        assertNotEquals(initialUrl, reloadedUrl,
                "A CSS reload must refresh roots that received the stylesheet");
        assertTrue(reloadedUrl.contains("warmupReload="),
                "Reloaded root stylesheets need a cache-busting version: " + reloadedUrl);
        view.close();
    }

    @Test
    void closingAViewStopsRefreshingItsStylesheets() throws Exception {
        registerTestController();

        FxView<TestControllerWithFxml> view = fxLoader.loadView(TestControllerWithFxml.class);
        view.close();
        String beforeReload = onlyStylesheet(view.root());

        fxLoader.reloadCss(TEST_CSS);
        runOnFxAndWait(() -> {
        });

        assertEquals(beforeReload, onlyStylesheet(view.root()),
                "A closed view must not be touched by later CSS reloads");
    }

    @Test
    void rootReplacersRunOnTheFxThreadWhenReloadComesFromAnotherThread() throws Exception {
        assumeFalse(Platform.isFxApplicationThread(),
                "This test needs a non-FX test thread to exercise the dispatch path");

        registerTestController();
        fxLoader.loadView(TestControllerWithFxml.class);

        CountDownLatch notified = new CountDownLatch(1);
        AtomicBoolean onFxThread = new AtomicBoolean();
        fxLoader.setSceneRootReplacer(root -> {
            onFxThread.set(Platform.isFxApplicationThread());
            notified.countDown();
        });

        fxLoader.reloadController(TestControllerWithFxml.class);

        assertTrue(notified.await(10, TimeUnit.SECONDS),
                "Root replacers must be notified after a reload");
        assertTrue(onFxThread.get(),
                "Root replacers mutate the scene graph and must run on the FX thread");
    }

    @Test
    void startFileWatchingIsIgnoredOutsideDevelopmentMode() throws Exception {
        Path watchDir = Files.createTempDirectory("warmup-fx-nodev");
        try {
            FxLoader loader = new FxLoader(warmup, false);
            loader.startFileWatching(watchDir.toString());

            assertFalse(isWatching(loader), "Watching must stay off outside development mode");
            assertNull(watchServiceOf(loader), "No WatchService must be created outside development mode");
        } finally {
            Files.deleteIfExists(watchDir);
        }
    }

    @Test
    void testStylesheetReplacerCallback() throws Exception {
        // Track callback invocations
        final java.util.List<String>[] capturedUrls = new java.util.List[1];
        fxLoader.setStylesheetReplacer(urls -> capturedUrls[0] = new java.util.ArrayList<>(urls));

        // Load a CSS file (will return null since it doesn't exist)
        fxLoader.loadCss("/nonexistent.css");

        // Callback should not be invoked for non-existent CSS
        assertNull(capturedUrls[0]);
    }

    @Test
    void computeBeanNameUsesProcessorSimpleClassName() {
        assertEquals("TestControllerWithFxml", fxLoader.computeBeanName(TestControllerWithFxml.class));
    }

    @Test
    void reloadControllerLoadsUntrackedController() throws Exception {
        warmup.register("testService", TestService.class, TestService::new, Scope.SINGLETON);
        warmup.register("testControllerWithFxml", TestControllerWithFxml.class, () -> {
            TestControllerWithFxml controller = new TestControllerWithFxml();
            controller.service = warmup.resolve(TestService.class);
            return controller;
        }, Scope.PROTOTYPE);

        Parent root = fxLoader.reloadController(TestControllerWithFxml.class);

        assertNotNull(root, "reloadController must load a controller that was not loaded yet");
        assertEquals(1, trackedFxmlEntries().size(),
                "the newly loaded controller must be tracked for future reloads");
    }

    @Test
    void closingViewRemovesItsHotReloadTrackingEntry() throws Exception {
        warmup.register("testService", TestService.class, TestService::new, Scope.SINGLETON);
        warmup.register("testControllerWithFxml", TestControllerWithFxml.class, () -> {
            TestControllerWithFxml controller = new TestControllerWithFxml();
            controller.service = warmup.resolve(TestService.class);
            return controller;
        }, Scope.PROTOTYPE);

        FxView<TestControllerWithFxml> view = fxLoader.loadView(TestControllerWithFxml.class);
        assertEquals(1, trackedFxmlEntries().size());

        view.close();

        assertTrue(trackedFxmlEntries().isEmpty(),
                "Closing a view must stop tracking its FXML for hot reload");
    }

    @Test
    void closeAllClearsStateAndStopsFileWatching() throws Exception {
        Path watchDir = Files.createTempDirectory("warmup-fx-closeall");
        FxLoader loader = new FxLoader(warmup, true);
        try {
            warmup.register("testService", TestService.class, TestService::new, Scope.SINGLETON);
            warmup.register("testControllerWithFxml", TestControllerWithFxml.class, () -> {
                TestControllerWithFxml controller = new TestControllerWithFxml();
                controller.service = warmup.resolve(TestService.class);
                return controller;
            }, Scope.PROTOTYPE);

            loader.startFileWatching(watchDir.toString());
            assertTrue(isWatching(loader), "watching should start");

            loader.loadView(TestControllerWithFxml.class);
            assertFalse(trackedFxmlEntries(loader).isEmpty(), "view should be tracked");

            loader.closeAll();

            assertFalse(isWatching(loader), "closeAll must stop file watching");
            assertNull(watchServiceOf(loader), "WatchService should be closed");
            assertNull(watchExecutorOf(loader), "watch executor should be shut down");
            assertTrue(trackedFxmlEntries(loader).isEmpty(), "tracked FXML entries should be cleared");
        } finally {
            loader.closeAll();
            Files.deleteIfExists(watchDir);
        }
    }

    @Test
    void closeWindowNullIsNoOp() {
        assertDoesNotThrow(() -> fxLoader.closeWindow(null));
    }

    @Test
    void loadCssNullThrows() {
        assertThrows(NullPointerException.class, () -> fxLoader.loadCss(null));
    }

    @Test
    void loadViewNullPathThrows() {
        assertThrows(NullPointerException.class, () -> fxLoader.loadView((String) null));
    }

    @Test
    void reloadFxmlNullPathThrows() {
        assertThrows(NullPointerException.class, () -> fxLoader.reloadFxml(null));
    }

    @Test
    void constructorRejectsNullWarmup() {
        assertThrows(NullPointerException.class, () -> new FxLoader(null));
    }

    @Test
    void loadViewFallsBackToContextClassLoader() throws Exception {
        Path dir = Files.createTempDirectory("warmup-fx-context");
        Path fxml = dir.resolve("context-only.fxml");
        Files.writeString(fxml, """
                <?xml version="1.0" encoding="UTF-8"?>
                <?import javafx.scene.layout.VBox?>
                <VBox xmlns:fx="http://javafx.com/fxml/1"
                      fx:controller="io.github.yasmramos.warmup.javafx.FxLoaderTest$TestControllerWithFxml"/>
                """);
        warmup.register("testService", TestService.class, TestService::new, Scope.SINGLETON);
        warmup.register("testControllerWithFxml", TestControllerWithFxml.class, () -> {
            TestControllerWithFxml controller = new TestControllerWithFxml();
            controller.service = warmup.resolve(TestService.class);
            return controller;
        }, Scope.PROTOTYPE);

        ClassLoader original = Thread.currentThread().getContextClassLoader();
        try (URLClassLoader contextLoader = new URLClassLoader(
                new java.net.URL[]{dir.toUri().toURL()}, original)) {
            Thread.currentThread().setContextClassLoader(contextLoader);
            FxView<?> view = fxLoader.loadView("/context-only.fxml");
            assertNotNull(view.root());
            view.close();
        } finally {
            Thread.currentThread().setContextClassLoader(original);
            Files.deleteIfExists(fxml);
            Files.deleteIfExists(dir);
        }
    }

    @Test
    void reloadControllerReloadsProcessorNamedSingletonBean() throws Exception {
        SingletonController.CREATED.set(0);
        warmup.register("SingletonController", SingletonController.class,
                SingletonController::new, Scope.SINGLETON);

        FxView<SingletonController> initial = fxLoader.loadView(SingletonController.class);
        SingletonController first = initial.controller();
        assertEquals(1, SingletonController.CREATED.get());

        fxLoader.reloadController(SingletonController.class);

        SingletonController second = warmup.resolve(SingletonController.class);
        assertNotSame(first, second,
                "reloadController must evict the singleton registered under the processor bean name");
        assertEquals(2, SingletonController.CREATED.get());
        initial.close();
    }

    public static class TestService {

        public String getName() {
            return "TestService";
        }
    }

    public static class TestController {

        @Inject
        private TestService service;
        public int instanceId = 0;

        public TestService getService() {
            return service;
        }
    }

    public static class UnregisteredController {

        public UnregisteredController() {
            // No-arg constructor for fallback
        }
    }

    @FxController(
            fxml = "/io/github/yasmramos/warmup/javafx/test.fxml",
            bundle = "io.github.yasmramos.warmup.javafx.test-messages",
            css = "/io/github/yasmramos/warmup/javafx/test.css")
    public static class TestControllerWithFxml {

        @Inject
        private TestService service;
        public int instanceId = 0;

        public TestService getService() {
            return service;
        }
    }

    @FxController(fxml = "/io/github/yasmramos/warmup/javafx/test2.fxml")
    public static class SecondController {
        // Used to verify that hot-reload tracking is scoped per FXML
    }

    @FxController(fxml = "/io/github/yasmramos/warmup/javafx/singleton-controller.fxml",
            scope = Scope.SINGLETON)
    public static class SingletonController {

        static final AtomicInteger CREATED = new AtomicInteger();

        public final int instanceId;

        public SingletonController() {
            this.instanceId = CREATED.incrementAndGet();
        }
    }

    @FxController(fxml = "")
    public static class TestControllerWithEmptyFxml {
        // Empty fxml attribute - should throw IllegalArgumentException
    }

    @FxController(fxml = "/io/github/yasmramos/warmup/javafx/nonexistent.fxml")
    public static class TestControllerWithMissingFxml {
        // FXML file doesn't exist - should throw IOException
    }

    // Test JIT Compiler implementation
    private static class TestJITCompiler implements JITCompiler {

        @Override
        public <T> CompiledFactory<T> compile(Class<T> type, Class<?>... dependencies) throws CompilationException {
            return deps -> {
                try {
                    return type.getDeclaredConstructor().newInstance();
                } catch (IllegalAccessException | IllegalArgumentException | InstantiationException | NoSuchMethodException | InvocationTargetException e) {
                    throw new RuntimeException(e);
                }
            };
        }

        @Override
        public <T> CompletableFuture<CompiledFactory<T>> compileAsync(Class<T> type, Class<?>... dependencies) {
            return compileAsync(type, java.util.concurrent.ForkJoinPool.commonPool(), dependencies);
        }

        @Override
        public <T> CompletableFuture<CompiledFactory<T>> compileAsync(Class<T> type, java.util.concurrent.ExecutorService executor, Class<?>... dependencies) {
            return CompletableFuture.supplyAsync(() -> {
                try {
                    return (CompiledFactory<T>) (deps -> {
                        try {
                            return type.getDeclaredConstructor().newInstance();
                        } catch (IllegalAccessException | IllegalArgumentException | InstantiationException | NoSuchMethodException | InvocationTargetException e) {
                            throw new RuntimeException(e);
                        }
                    });
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }, executor);
        }

        @Override
        public boolean hasCompiledFactory(Class<?> beanClass) {
            return false;
        }

        @Override
        public <T> java.util.Optional<CompiledFactory<T>> getCachedFactory(Class<T> beanClass) {
            return java.util.Optional.empty();
        }

        @Override
        public boolean unloadFactory(Class<?> beanClass) {
            return true;
        }

        @Override
        public CompilationStats getStats() {
            return new CompilationStats(0, 0, 0, 0, 0);
        }

        @Override
        public void clear() {
        }
    }
}
