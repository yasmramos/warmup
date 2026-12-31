package io.github.yasmramos.warmup.javafx;

import io.github.yasmramos.warmup.core.Warmup;
import javafx.application.Platform;
import javafx.collections.ObservableList;
import javafx.fxml.FXMLLoader;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.stage.Window;

import java.io.IOException;
import java.net.URL;
import java.nio.file.ClosedWatchServiceException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.ResourceBundle;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * JavaFX integration for Warmup: loads FXML views with container-created
 * controllers, manages {@code @ViewScoped}/{@code @WindowScoped} beans and
 * provides development-time hot reload for FXML and CSS.
 *
 * <p>All FXML loading is marshalled to the JavaFX Application Thread. Calls from
 * other threads wait for the load to finish and fail with an {@link IOException}
 * if the FX thread does not respond within the configured timeout.</p>
 *
 * @since 1.0.0
 */
public class FxLoader implements AutoCloseable {

    private static final System.Logger LOG = System.getLogger(FxLoader.class.getName());

    // Upper bound for waiting on the JavaFX Application Thread to run a
    // dispatched load. Bounds the wait so a stalled or never-started FX thread
    // surfaces as an IOException instead of hanging the calling thread forever.
    private static final long DEFAULT_FX_DISPATCH_TIMEOUT_SECONDS = 30L;

    private final Warmup warmup;
    private final ConcurrentHashMap<String, Object> controllerCache;
    private volatile boolean developmentMode;

    // Bounds how long a non-FX thread waits for a dispatched load. Overridable
    // in tests so the timeout path can be exercised without a 30s wait.
    private volatile long fxDispatchTimeoutSeconds = DEFAULT_FX_DISPATCH_TIMEOUT_SECONDS;

    // Track loaded FXML paths for hot-reload
    private final ConcurrentHashMap<String, LoadedFxmlInfo> loadedFxmlMap;

    // Track loaded CSS stylesheets for hot-reload
    private final ConcurrentHashMap<String, LoadedCssInfo> loadedCssMap;

    // Roots that received a tracked stylesheet through @FxController(css = ...).
    // Scene#getStylesheets() is separate from Parent#getStylesheets(), so a CSS
    // reload has to refresh both.
    private final Map<Parent, Set<String>> stylesheetRoots = new ConcurrentHashMap<>();

    // Monotonic version appended to file: URLs on reload. JavaFX caches parsed
    // stylesheets per URL, so removing and re-adding the same URL keeps the old
    // rules; a versioned URL forces a re-parse.
    private final AtomicLong cssReloadVersion = new AtomicLong();

    // WatchService for monitoring FXML/CSS file changes
    private volatile WatchService watchService;
    private volatile ExecutorService watchExecutor;
    private volatile boolean watching = false;

    // Callback for scene root replacement during hot-reload
    private volatile Consumer<Parent> sceneRootReplacer;

    // Per-FXML root replacers so several scenes can track different views
    private final Map<String, List<Consumer<Parent>>> rootReplacers = new ConcurrentHashMap<>();

    // Callback for stylesheet reload during hot-reload
    private volatile Consumer<List<String>> stylesheetReplacer;

    // Registered scenes for CSS hot-reload
    private final CopyOnWriteArrayList<Scene> registeredScenes;
    private final Map<String, Long> lastReloadTime = new ConcurrentHashMap<>();
    private static final long DEBOUNCE_MS = 200;

    // UI scopes (VIEW / WINDOW)
    private final ViewScopeHandler viewScopeHandler = new ViewScopeHandler();
    private final WindowScopeHandler windowScopeHandler = new WindowScopeHandler();

    /**
     * Holds information about a loaded FXML for potential hot-reload.
     */
    private static class LoadedFxmlInfo {

        final String fxmlPath;
        final ResourceBundle resourceBundle;
        final Class<?> controllerClass;
        final Window window;
        ScopedBeanStore viewScope;

        LoadedFxmlInfo(String fxmlPath, ResourceBundle resourceBundle, Class<?> controllerClass, Window window) {
            this.fxmlPath = fxmlPath;
            this.resourceBundle = resourceBundle;
            this.controllerClass = controllerClass;
            this.window = window;
        }
    }

    /**
     * Holds information about a loaded CSS stylesheet for potential hot-reload.
     */
    private static class LoadedCssInfo {

        final String cssPath;
        /** Resource URL without any cache-busting parameter. */
        final String baseUrl;
        /** URL currently applied to scenes and roots (versioned after a reload). */
        final String appliedUrl;

        LoadedCssInfo(String cssPath, String baseUrl) {
            this(cssPath, baseUrl, baseUrl);
        }

        LoadedCssInfo(String cssPath, String baseUrl, String appliedUrl) {
            this.cssPath = cssPath;
            this.baseUrl = baseUrl;
            this.appliedUrl = appliedUrl;
        }
    }

    public FxLoader(Warmup warmup) {
        this(warmup, false);
    }

    public FxLoader(Warmup warmup, boolean developmentMode) {
        this.warmup = Objects.requireNonNull(warmup, "warmup");
        this.controllerCache = new ConcurrentHashMap<>();
        this.developmentMode = developmentMode;
        this.loadedFxmlMap = new ConcurrentHashMap<>();
        this.loadedCssMap = new ConcurrentHashMap<>();
        this.registeredScenes = new CopyOnWriteArrayList<>();

        // Register the UI scope handlers so @ViewScoped/@WindowScoped beans can
        // be created while views are loaded.
        warmup.registerScope(UiScopes.VIEW, viewScopeHandler);
        warmup.registerScope(UiScopes.WINDOW, windowScopeHandler);
    }

    /**
     * Overrides how long a non-FX thread waits for a dispatched load before
     * failing with an {@link IOException}. Package-private: intended for tests
     * that must exercise the timeout path quickly.
     *
     * @param seconds timeout in seconds
     */
    void setFxDispatchTimeoutSeconds(long seconds) {
        this.fxDispatchTimeoutSeconds = seconds;
    }

    private boolean shouldReload(String key) {
        long now = System.currentTimeMillis();
        Long last = lastReloadTime.put(key, now);
        return last == null || (now - last) > DEBOUNCE_MS;
    }

    /**
     * Set whether development mode is enabled. Can be changed at runtime to
     * enable/disable hot-reload behavior.
     *
     * @param developmentMode true to enable development mode
     */
    public void setDevelopmentMode(boolean developmentMode) {
        this.developmentMode = developmentMode;
        if (!developmentMode) {
            stopFileWatching();
        }
    }

    /**
     * Check if development mode is enabled.
     *
     * @return true if in development mode
     */
    public boolean isDevelopmentMode() {
        return developmentMode;
    }

    /**
     * Set a callback that will be invoked when hot-reload replaces the scene
     * root. This allows the application to update the displayed scene when FXML
     * is reloaded.
     *
     * @param replacer callback that receives the new root node
     */
    public void setSceneRootReplacer(Consumer<Parent> replacer) {
        this.sceneRootReplacer = replacer;
    }

    /**
     * Set a callback that will be invoked when CSS stylesheets are
     * hot-reloaded. The callback receives a list of CSS URLs to apply to the
     * scene.
     *
     * @param replacer callback that receives the list of CSS URLs
     */
    public void setStylesheetReplacer(Consumer<List<String>> replacer) {
        this.stylesheetReplacer = replacer;
    }

    /**
     * Register a Scene for CSS hot-reload support. When CSS files are reloaded,
     * the stylesheets will be refreshed on all registered scenes.
     *
     * @param scene the JavaFX Scene to register
     */
    public void registerScene(Scene scene) {
        if (scene != null) {
            registeredScenes.addIfAbsent(scene);
        }
    }

    /**
     * Unregister a Scene from CSS hot-reload support.
     *
     * @param scene the JavaFX Scene to unregister
     */
    public void unregisterScene(Scene scene) {
        registeredScenes.remove(scene);
    }

    /**
     * Load a CSS stylesheet and track it for hot-reload.
     *
     * <p>The returned URL is the one that should be applied to a scene or root;
     * after a {@link #reloadCss(String)} it carries a cache-busting version so
     * JavaFX re-parses the file instead of reusing the cached stylesheet.</p>
     *
     * @param cssPath path to CSS file
     * @return resolved URL of the CSS file, or null if not found
     */
    public String loadCss(String cssPath) {
        Objects.requireNonNull(cssPath, "cssPath");
        if (cssPath.isEmpty()) {
            return null;
        }
        URL cssUrl = resolveCssUrl(cssPath);
        if (cssUrl == null) {
            return null;
        }
        String resolvedUrl = cssUrl.toExternalForm();
        LoadedCssInfo info = loadedCssMap.compute(cssPath, (key, existing) ->
                existing != null && existing.baseUrl.equals(resolvedUrl)
                        ? existing
                        : new LoadedCssInfo(key, resolvedUrl));
        return info.appliedUrl;
    }

    private URL resolveCssUrl(String cssPath) {
        URL cssUrl = getClass().getResource(cssPath);
        if (cssUrl == null) {
            // Try as absolute path
            cssUrl = contextResource(cssPath);
        }
        return cssUrl;
    }

    /**
     * Load FXML with automatic controller injection.
     *
     * @param fxmlPath path to FXML file
     * @return loaded Parent node
     * @throws IOException if FXML loading fails
     */
    public Parent loadFxml(String fxmlPath) throws IOException {
        return loadView(fxmlPath).root();
    }

    /**
     * Load FXML with a resource bundle.
     *
     * @param fxmlPath path to FXML file
     * @param resourceBundle optional resource bundle for localization
     * @return loaded Parent node
     * @throws IOException if FXML loading fails
     */
    public Parent loadFxml(String fxmlPath, ResourceBundle resourceBundle) throws IOException {
        return loadView(fxmlPath, resourceBundle).root();
    }

    /**
     * Load an FXML file and return both its root and the controller that the
     * container created.
     *
     * <p>What a load costs, measured on JDK 21 on the JavaFX Application Thread
     * ({@code FxLoadProfile}, 300 iterations after 50 warmups): a five-node view
     * takes 193 us at p50 and a realistic sixty-node form 4.5 ms, while
     * {@code new FXMLLoader(url)} costs 0.85 us and a bean resolution costs 4 ns.
     * Essentially all of it is {@code FXMLLoader} parsing and control
     * construction; this class adds nothing measurable on top of a plain loader.
     * The lever for a slow screen is therefore the view itself - fewer heavy
     * controls, or loading it when it is about to be shown - not the container.</p>
     *
     * @param fxmlPath path to the FXML file
     * @return the loaded view
     * @throws IOException if FXML loading fails
     */
    public FxView<Object> loadView(String fxmlPath) throws IOException {
        return loadView(fxmlPath, (ResourceBundle) null, null);
    }

    /**
     * Load an FXML file with a resource bundle.
     *
     * @param fxmlPath path to the FXML file
     * @param resourceBundle optional resource bundle for localization
     * @return the loaded view
     * @throws IOException if FXML loading fails
     */
    public FxView<Object> loadView(String fxmlPath, ResourceBundle resourceBundle) throws IOException {
        return loadView(fxmlPath, resourceBundle, null);
    }

    /**
     * Load an FXML file associated with a window, so {@link WindowScoped} beans
     * can be resolved while the view is built.
     *
     * @param fxmlPath path to the FXML file
     * @param window the window that owns the view (may be {@code null})
     * @return the loaded view
     * @throws IOException if FXML loading fails
     */
    public FxView<Object> loadView(String fxmlPath, Window window) throws IOException {
        return loadView(fxmlPath, (ResourceBundle) null, window);
    }

    /**
     * Load an FXML file with a resource bundle and an owning window.
     *
     * @param fxmlPath path to the FXML file
     * @param resourceBundle optional resource bundle for localization
     * @param window the window that owns the view (may be {@code null})
     * @return the loaded view
     * @throws IOException if FXML loading fails
     */
    @SuppressWarnings("unchecked")
    public FxView<Object> loadView(String fxmlPath, ResourceBundle resourceBundle, Window window) throws IOException {
        return (FxView<Object>) loadViewInternal(null, fxmlPath, resourceBundle, window);
    }

    /**
     * Load FXML automatically from a {@link FxController} annotation. Reads the
     * {@code fxml()} attribute (and {@code bundle()}/{@code css()} when
     * present) and returns the root together with the container-created
     * controller.
     *
     * @param controllerClass the controller class annotated with {@link FxController}
     * @param <T> controller type
     * @return the loaded view
     * @throws IOException if FXML loading fails
     * @throws IllegalArgumentException if the controller is not annotated or
     * {@code fxml()} is empty
     */
    public <T> FxView<T> loadView(Class<T> controllerClass) throws IOException {
        return loadView(controllerClass, (ResourceBundle) null, null);
    }

    /**
     * Load FXML from a {@link FxController} annotation with an explicit bundle.
     *
     * @param controllerClass the controller class annotated with {@link FxController}
     * @param resourceBundle bundle to use instead of the annotation's
     * {@code bundle()}
     * @param <T> controller type
     * @return the loaded view
     * @throws IOException if FXML loading fails
     * @throws IllegalArgumentException if the controller is not annotated or
     * {@code fxml()} is empty
     */
    public <T> FxView<T> loadView(Class<T> controllerClass, ResourceBundle resourceBundle) throws IOException {
        return loadView(controllerClass, resourceBundle, null);
    }

    /**
     * Load FXML from a {@link FxController} annotation for a specific window,
     * so {@link WindowScoped} beans can be resolved while the view is built.
     *
     * @param controllerClass the controller class annotated with {@link FxController}
     * @param window the window that owns the view (may be {@code null})
     * @param <T> controller type
     * @return the loaded view
     * @throws IOException if FXML loading fails
     * @throws IllegalArgumentException if the controller is not annotated or
     * {@code fxml()} is empty
     */
    public <T> FxView<T> loadView(Class<T> controllerClass, Window window) throws IOException {
        return loadView(controllerClass, (ResourceBundle) null, window);
    }

    /**
     * Fully configurable view load: explicit bundle and owning window.
     *
     * @param controllerClass the controller class annotated with {@link FxController}
     * @param resourceBundle bundle to use instead of the annotation's
     * {@code bundle()}
     * @param window the window that owns the view (may be {@code null})
     * @param <T> controller type
     * @return the loaded view
     * @throws IOException if FXML loading fails
     * @throws IllegalArgumentException if the controller is not annotated or
     * {@code fxml()} is empty
     */
    @SuppressWarnings("unchecked")
    public <T> FxView<T> loadView(Class<T> controllerClass, ResourceBundle resourceBundle, Window window) throws IOException {
        FxController annotation = requireFxController(controllerClass);
        String fxmlPath = annotation.fxml();
        if (fxmlPath.isEmpty()) {
            throw new IllegalArgumentException(
                    "Controller class " + controllerClass.getName()
                    + " must declare a non-empty fxml() attribute in @FxController for auto-loading"
            );
        }

        ResourceBundle bundle = resourceBundle;
        if (bundle == null && !annotation.bundle().isEmpty()) {
            bundle = ResourceBundle.getBundle(annotation.bundle());
        }

        return (FxView<T>) loadViewInternal(controllerClass, fxmlPath, bundle, window);
    }

    /**
     * Load FXML automatically from a {@link FxController} annotation.
     *
     * @param controllerClass the controller class annotated with {@link FxController}
     * @param <T> controller type
     * @return loaded Parent node
     * @throws IOException if FXML loading fails
     * @throws IllegalArgumentException if the controller is not annotated or
     * {@code fxml()} is empty
     */
    public <T> Parent loadController(Class<T> controllerClass) throws IOException {
        return loadView(controllerClass).root();
    }

    /**
     * Load FXML automatically from a {@link FxController} annotation with a
     * ResourceBundle.
     *
     * @param controllerClass the controller class annotated with {@link FxController}
     * @param resourceBundle optional resource bundle for localization
     * @param <T> controller type
     * @return loaded Parent node
     * @throws IOException if FXML loading fails
     * @throws IllegalArgumentException if the controller is not annotated or
     * {@code fxml()} is empty
     */
    public <T> Parent loadController(Class<T> controllerClass, ResourceBundle resourceBundle) throws IOException {
        return loadView(controllerClass, resourceBundle).root();
    }

    private static FxController requireFxController(Class<?> controllerClass) {
        Objects.requireNonNull(controllerClass, "controllerClass");
        FxController annotation = controllerClass.getAnnotation(FxController.class);
        if (annotation == null) {
            throw new IllegalArgumentException(
                    "Controller class " + controllerClass.getName()
                    + " must be annotated with @FxController to use auto-loading"
            );
        }
        return annotation;
    }

    /**
     * Adds the given stylesheets to a scene graph root and remembers the root so
     * a later {@link #reloadCss(String)} can refresh it.
     *
     * <p>Must run on the JavaFX Application Thread.</p>
     */
    private void applyStylesheets(String[] cssPaths, Parent root) {
        if (root == null || cssPaths == null) {
            return;
        }
        for (String cssPath : cssPaths) {
            if (cssPath == null || cssPath.isEmpty()) {
                continue;
            }
            String resolved = loadCss(cssPath);
            if (resolved == null) {
                continue;
            }
            if (!root.getStylesheets().contains(resolved)) {
                root.getStylesheets().add(resolved);
            }
            stylesheetRoots.computeIfAbsent(root, key -> ConcurrentHashMap.newKeySet()).add(cssPath);
        }
    }

    /**
     * Applies the stylesheets declared by the loaded controller, or by the
     * requested controller class when the FXML declares no controller.
     *
     * <p>Called from the FX load action, because it mutates the scene graph.</p>
     */
    private void applyDeclaredStylesheets(Class<?> controllerClass, FXMLLoader loader) {
        if (!(loader.getRoot() instanceof Parent root)) {
            return;
        }
        Object controller = loader.getController();
        FxController annotation = controller != null
                ? controller.getClass().getAnnotation(FxController.class)
                : null;
        if (annotation == null && controllerClass != null) {
            annotation = controllerClass.getAnnotation(FxController.class);
        }
        if (annotation != null) {
            applyStylesheets(annotation.css(), root);
        }
    }

    /**
     * Internal method to load FXML, shared by the public load methods.
     *
     * @param controllerClass optional controller class for relative path
     * resolution (null for absolute paths)
     * @param fxmlPath path to FXML file (relative to controller class if
     * controllerClass provided, otherwise absolute)
     * @param resourceBundle optional resource bundle for localization
     * @param window optional owning window, used to activate the WINDOW scope
     * @return the loaded view (root + controller)
     * @throws IOException if FXML loading fails
     */
    private FxView<?> loadViewInternal(Class<?> controllerClass, String fxmlPath,
                                       ResourceBundle resourceBundle, Window window) throws IOException {
        Objects.requireNonNull(fxmlPath, "fxmlPath");
        if (fxmlPath.isEmpty()) {
            throw new IllegalArgumentException("fxmlPath cannot be empty");
        }
        FXMLLoader loader = new FXMLLoader();

        // Resolve FXML URL: try relative to controller class first, then as absolute resource
        URL fxmlUrl = null;
        if (controllerClass != null) {
            // Try relative to controller class package
            fxmlUrl = controllerClass.getResource(fxmlPath);
        }

        if (fxmlUrl == null) {
            // Try as absolute resource from the classpath
            fxmlUrl = getClass().getResource(fxmlPath);
        }

        if (fxmlUrl == null) {
            fxmlUrl = contextResource(fxmlPath);
        }

        if (fxmlUrl == null) {
            throw new IOException(
                    "FXML not found: " + fxmlPath
                    + (controllerClass != null ? " (relative to " + controllerClass.getName() + ")" : "")
                    + ". Ensure the FXML file exists in the classpath."
            );
        }

        loader.setLocation(fxmlUrl);

        // Set resource bundle for localization
        if (resourceBundle != null) {
            loader.setResources(resourceBundle);
        }

        // Set controller factory for DI - all controllers are resolved from container
        loader.setControllerFactory(this::createController);

        // A fresh view scope is created for every load (including reloads).
        // It must be active on the thread that runs FXMLLoader.load(), because
        // the container resolves controllers and their @ViewScoped dependencies
        // from the controller factory while parsing.
        ScopedBeanStore viewScope = viewScopeHandler.createScope();
        ScopedBeanStore windowScope = window != null ? windowScopeHandler.scopeFor(window) : null;

        Callable<Void> loadAction = () -> {
            viewScopeHandler.activate(viewScope);
            boolean activatedWindow = false;
            try {
                if (windowScope != null && !windowScopeHandler.isActive(windowScope)) {
                    windowScopeHandler.activate(windowScope);
                    activatedWindow = true;
                }
                loader.load();
                applyDeclaredStylesheets(controllerClass, loader);
                return null;
            } finally {
                if (activatedWindow) {
                    windowScopeHandler.deactivate(windowScope);
                }
                viewScopeHandler.deactivate(viewScope);
            }
        };

        // FXMLLoader creates scene nodes, so loading must run on the JavaFX
        // Application Thread. When we are already on it, load synchronously;
        // otherwise dispatch and wait so the caller still gets the loaded root
        // (previously this returned before load() had run, leaving root null).
        try {
            if (Platform.isFxApplicationThread()) {
                // Load FXML - let FXMLLoader handle the stream internally to avoid file handle leaks
                loadAction.call();
            } else {
                CompletableFuture<Void> loaded = new CompletableFuture<>();
                Platform.runLater(() -> {
                    try {
                        loadAction.call();
                        loaded.complete(null);
                    } catch (Throwable t) {
                        loaded.completeExceptionally(t);
                    }
                });
                try {
                    loaded.get(fxDispatchTimeoutSeconds, TimeUnit.SECONDS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Interrupted while loading FXML: " + fxmlPath, ex);
                } catch (TimeoutException ex) {
                    throw new IOException(
                            "Timed out after " + fxDispatchTimeoutSeconds
                            + "s waiting for the JavaFX Application Thread to load FXML: " + fxmlPath, ex);
                } catch (ExecutionException ex) {
                    Throwable cause = ex.getCause();
                    if (cause instanceof IOException ioException) {
                        throw ioException;
                    }
                    if (cause instanceof RuntimeException runtimeException) {
                        throw runtimeException;
                    }
                    if (cause instanceof Error error) {
                        throw error;
                    }
                    throw new IOException("Failed to load FXML: " + fxmlPath, cause);
                }
            }
        } catch (IOException | RuntimeException | Error e) {
            viewScopeHandler.destroyScope(viewScope);
            if (windowScope != null) {
                windowScopeHandler.removeIfEmpty(window);
            }
            throw e;
        } catch (Exception e) {
            viewScopeHandler.destroyScope(viewScope);
            if (windowScope != null) {
                windowScopeHandler.removeIfEmpty(window);
            }
            throw new IOException("Failed to load FXML: " + fxmlPath, e);
        }

        Object loadedRoot = loader.getRoot();
        if (!(loadedRoot instanceof Parent root)) {
            viewScopeHandler.destroyScope(viewScope);
            if (windowScope != null) {
                windowScopeHandler.removeIfEmpty(window);
            }
            throw new IOException("FXML root is not a javafx.scene.Parent: " + fxmlPath);
        }
        Object controller = loader.getController();

        // Track this loaded FXML for potential hot-reload
        String trackingKey = buildTrackingKey(controllerClass, fxmlPath);
        LoadedFxmlInfo info = new LoadedFxmlInfo(fxmlPath, resourceBundle, controllerClass, window);
        info.viewScope = viewScope;
        loadedFxmlMap.put(trackingKey, info);

        return new FxView<>(root, controller, fxmlPath, controllerClass, resourceBundle, () -> {
            viewScopeHandler.destroyScope(viewScope);
            stylesheetRoots.remove(root);
            // Remove only this view's entry: a reload may have replaced it with
            // a newer LoadedFxmlInfo under the same tracking key.
            loadedFxmlMap.remove(trackingKey, info);
        });
    }

    /**
     * Creates a controller with dependency injection. Controllers default to
     * prototype scope (a new instance per request). Controllers annotated with
     * {@link FxController} are registered as beans by the annotation processor
     * and resolved from the container with full dependency injection.
     *
     * @param clazz controller class
     * @return injected controller instance
     * @throws IllegalStateException if the controller is not registered in the
     * container
     */
    @SuppressWarnings("unchecked")
    public <T> T createController(Class<T> clazz) {
        Objects.requireNonNull(clazz, "clazz");
        if (developmentMode) {
            // Clear cache for hot-reload
            controllerCache.clear();
        }

        String controllerKey = clazz.getName();

        // Check cache for singleton controllers
        if (!isPrototypeController(clazz)) {
            T cached = (T) controllerCache.get(controllerKey);
            if (cached != null) {
                return cached;
            }
        }

        // Resolve from container - controllers must be registered as beans via @FxController
        // The annotation processor generates the factory and registers it, so the container
        // handles all construction and dependency injection automatically.
        T controller = warmup.resolve(clazz);

        // Cache if not prototype
        if (!isPrototypeController(clazz)) {
            controllerCache.put(controllerKey, controller);
        }

        return controller;
    }

    /**
     * Check if controller should use prototype scope. Default is true for
     * JavaFX controllers.
     *
     * @param clazz controller class
     * @return true if prototype scope
     */
    private boolean isPrototypeController(Class<?> clazz) {
        FxController annotation = clazz.getAnnotation(FxController.class);
        if (annotation != null) {
            return annotation.scope() == io.github.yasmramos.warmup.core.scope.Scope.PROTOTYPE;
        }
        // Default to prototype for controllers
        return true;
    }

    /**
     * Clear controller cache (useful for hot-reload).
     */
    public void clearCache() {
        controllerCache.clear();
    }

    /**
     * Get cached controller by class.
     *
     * @param clazz controller class
     * @return cached instance or null
     */
    @SuppressWarnings("unchecked")
    public <T> T getCachedController(Class<T> clazz) {
        Objects.requireNonNull(clazz, "clazz");
        return (T) controllerCache.get(clazz.getName());
    }

    /**
     * Hot-reloads an FXML view. The controller bean is invalidated, the FXML is
     * parsed again into a fresh root and controller, registered root replacers
     * are notified, and the previous view scope is destroyed.
     *
     * <p>If the FXML was not loaded through this loader yet, it is loaded and
     * tracked like a normal {@link #loadView(String)} call.</p>
     *
     * <p>When at least one root replacer is registered, the previous view scope
     * is destroyed on a later JavaFX pulse so replacers that install the new
     * root with {@link Platform#runLater(Runnable)} can finish first. Replacers
     * always run on the JavaFX Application Thread; when this method is called
     * from another thread they are dispatched and awaited (bounded by the FX
     * dispatch timeout).</p>
     *
     * @param fxmlPath the FXML path (or controller tracking key) to reload
     * @return the newly loaded root
     * @throws IOException if FXML loading fails
     */
    public Parent reloadFxml(String fxmlPath) throws IOException {
        Objects.requireNonNull(fxmlPath, "fxmlPath");
        LoadedFxmlInfo info = loadedFxmlMap.get(fxmlPath);
        if (info == null) {
            for (LoadedFxmlInfo candidate : loadedFxmlMap.values()) {
                if (candidate.fxmlPath.equals(fxmlPath)) {
                    info = candidate;
                    break;
                }
            }
        }
        if (info == null) {
            return loadViewInternal(null, fxmlPath, null, null).root();
        }

        // Step 1: Trigger hot-reload in the container for the controller bean
        if (info.controllerClass != null) {
            String beanName = computeBeanName(info.controllerClass);
            if (beanName != null && !reloadControllerBean(beanName)) {
                LOG.log(System.Logger.Level.WARNING,
                        "Controller bean '" + beanName + "' was not registered; "
                        + "reloading the FXML without recompiling its factory");
            }
        }

        // Step 2: Clear controller cache to force new controller creation
        clearCache();

        // Step 3: Re-load the FXML to get a new root and controller.
        ScopedBeanStore oldViewScope = info.viewScope;
        Parent newRoot = loadViewInternal(info.controllerClass, info.fxmlPath, info.resourceBundle, info.window).root();

        // Step 4: Notify every scene tracking this FXML
        notifyRootReplacers(info.fxmlPath, newRoot);

        // Step 5: Destroy the beans of the previous view after replacers have
        // had a chance to install the new root.
        destroyViewScopeAfterReplacers(oldViewScope, info.fxmlPath);

        return newRoot;
    }

    private boolean hasRootReplacers(String fxmlPath) {
        if (sceneRootReplacer != null) {
            return true;
        }
        List<Consumer<Parent>> replacers = rootReplacers.get(fxmlPath);
        return replacers != null && !replacers.isEmpty();
    }

    private void destroyViewScopeAfterReplacers(ScopedBeanStore oldViewScope, String fxmlPath) {
        if (oldViewScope == null) {
            return;
        }
        if (!hasRootReplacers(fxmlPath)) {
            viewScopeHandler.destroyScope(oldViewScope);
            return;
        }
        try {
            Platform.runLater(() -> viewScopeHandler.destroyScope(oldViewScope));
        } catch (IllegalStateException e) {
            // The FX toolkit is shutting down; destroy now instead of leaking.
            viewScopeHandler.destroyScope(oldViewScope);
        }
    }

    /**
     * Register a callback that receives the new root whenever the given FXML is
     * hot-reloaded. Unlike {@link #setSceneRootReplacer(Consumer)}, this lets
     * several scenes track different FXML files independently.
     *
     * @param fxmlPath the FXML path to track
     * @param replacer callback invoked with the newly loaded root
     */
    public void registerRootReplacer(String fxmlPath, Consumer<Parent> replacer) {
        if (fxmlPath == null || replacer == null) {
            return;
        }
        rootReplacers.computeIfAbsent(fxmlPath, key -> new CopyOnWriteArrayList<>()).add(replacer);
    }

    /**
     * Remove a previously registered root replacer.
     *
     * @param fxmlPath the FXML path
     * @param replacer the callback to remove
     */
    public void unregisterRootReplacer(String fxmlPath, Consumer<Parent> replacer) {
        if (fxmlPath == null || replacer == null) {
            return;
        }
        rootReplacers.computeIfPresent(fxmlPath, (key, replacers) -> {
            replacers.remove(replacer);
            return replacers.isEmpty() ? null : replacers;
        });
    }

    /**
     * Notifies every replacer that tracks the given FXML. Replacers touch the
     * scene graph, so they always run on the JavaFX Application Thread; when a
     * reload is triggered from another thread the notification is dispatched
     * and awaited (bounded by the FX dispatch timeout) so the caller observes
     * the same "replacers have run" guarantee as before.
     */
    private void notifyRootReplacers(String fxmlPath, Parent newRoot) {
        if (Platform.isFxApplicationThread()) {
            notifyRootReplacersNow(fxmlPath, newRoot);
            return;
        }
        CompletableFuture<Void> notified = new CompletableFuture<>();
        try {
            Platform.runLater(() -> {
                try {
                    notifyRootReplacersNow(fxmlPath, newRoot);
                    notified.complete(null);
                } catch (Throwable t) {
                    notified.completeExceptionally(t);
                }
            });
        } catch (IllegalStateException e) {
            // The FX toolkit is shutting down; notify inline so the caller still
            // observes the new root.
            notifyRootReplacersNow(fxmlPath, newRoot);
            return;
        }
        try {
            notified.get(fxDispatchTimeoutSeconds, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (TimeoutException e) {
            LOG.log(System.Logger.Level.WARNING,
                    "Timed out after " + fxDispatchTimeoutSeconds
                    + "s waiting for root replacers to run for " + fxmlPath);
        } catch (ExecutionException e) {
            LOG.log(System.Logger.Level.WARNING,
                    "Root replacers failed for " + fxmlPath, e.getCause());
        }
    }

    private void notifyRootReplacersNow(String fxmlPath, Parent newRoot) {
        Consumer<Parent> global = sceneRootReplacer;
        if (global != null) {
            invokeRootReplacer(global, newRoot, "global");
        }
        List<Consumer<Parent>> replacers = rootReplacers.get(fxmlPath);
        if (replacers != null) {
            for (Consumer<Parent> replacer : replacers) {
                invokeRootReplacer(replacer, newRoot, fxmlPath);
            }
        }
    }

    private static void invokeRootReplacer(Consumer<Parent> replacer, Parent newRoot, String source) {
        try {
            replacer.accept(newRoot);
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING,
                    "Root replacer failed for " + source + "; continuing with the remaining replacers", e);
        }
    }

    /**
     * Reload every tracked view. Loading the same FXML by path and by
     * controller class creates two entries, so both views are reloaded.
     *
     * @return one new root per tracking key
     * @throws IOException if any FXML fails to reload
     */
    public List<Parent> reloadAll() throws IOException {
        List<String> keys = List.copyOf(loadedFxmlMap.keySet());
        List<Parent> roots = new ArrayList<>(keys.size());
        for (String key : keys) {
            roots.add(reloadFxml(key));
        }
        return roots;
    }

    /**
     * Hot-reload a controller by reloading its associated FXML.
     *
     * @param controllerClass the controller class annotated with {@link FxController}
     * @return the newly loaded root; if the controller's FXML was not loaded
     * through this loader yet, it is loaded and tracked now
     * @throws IOException if FXML loading fails
     * @throws IllegalArgumentException if the controller is not annotated with
     * {@link FxController} or declares an empty {@code fxml()}
     */
    public <T> Parent reloadController(Class<T> controllerClass) throws IOException {
        Objects.requireNonNull(controllerClass, "controllerClass");
        FxController annotation = controllerClass.getAnnotation(FxController.class);
        if (annotation == null) {
            throw new IllegalArgumentException(
                    "Controller class " + controllerClass.getName()
                    + " must be annotated with @FxController to use hot-reload"
            );
        }

        String fxmlPath = annotation.fxml();
        if (fxmlPath.isEmpty()) {
            throw new IllegalArgumentException(
                    "Controller class " + controllerClass.getName()
                    + " must declare a non-empty fxml() attribute in @FxController for hot-reload"
            );
        }

        // Build the key used to track this FXML. If the controller was never
        // loaded, load it now instead of treating the tracking key as a path.
        String trackingKey = buildTrackingKey(controllerClass, fxmlPath);
        if (loadedFxmlMap.containsKey(trackingKey)) {
            return reloadFxml(trackingKey);
        }
        return loadView(controllerClass).root();
    }

    /**
     * Makes the scope of the given window current on the calling thread.
     * Window-scoped beans resolved after this call (until
     * {@link #endWindowScope()}) are cached per window.
     *
     * <p>Use it when a window is created outside {@code WarmupApplication} or
     * when resolving window-scoped beans from a background thread. Calls nest:
     * every {@code beginWindowScope} needs one {@code endWindowScope}.</p>
     *
     * @param window the window whose scope should be activated
     */
    public void beginWindowScope(Window window) {
        windowScopeHandler.activate(windowScopeHandler.scopeFor(window));
    }

    /**
     * Deactivates the window scope previously activated with
     * {@link #beginWindowScope(Window)} or {@link #withWindow(Window, Runnable)}.
     */
    public void endWindowScope() {
        ScopedBeanStore scope = windowScopeHandler.currentScope();
        if (scope != null) {
            windowScopeHandler.deactivate(scope);
        }
    }

    /**
     * Runs an action with the given window's scope active. If the scope is
     * already active (for example inside {@code WarmupApplication#onStart}),
     * it is reused and left active after the action returns.
     *
     * @param window the window whose scope should be active
     * @param action the action to run
     */
    public void withWindow(Window window, Runnable action) {
        if (action == null) {
            return;
        }
        ScopedBeanStore scope = windowScopeHandler.scopeFor(window);
        boolean alreadyActive = windowScopeHandler.isActive(scope);
        if (!alreadyActive) {
            windowScopeHandler.activate(scope);
        }
        try {
            action.run();
        } finally {
            if (!alreadyActive) {
                windowScopeHandler.deactivate(scope);
            }
        }
    }

    /**
     * Destroys the scope of a window and all of its {@code @WindowScoped}
     * beans. Called automatically by {@code WarmupApplication} when the
     * primary stage is hidden.
     *
     * @param window the window to close
     */
    public void closeWindow(Window window) {
        if (window == null) {
            return;
        }
        windowScopeHandler.close(window);
    }

    /**
     * Destroys every view scope and window scope created by this loader, stops
     * file watching and clears all caches and callbacks. Call it when the
     * application stops, before shutting down the container.
     *
     * <p>This method is idempotent.</p>
     */
    public void closeAll() {
        stopFileWatching();
        viewScopeHandler.destroyAll();
        windowScopeHandler.closeAll();
        loadedFxmlMap.clear();
        loadedCssMap.clear();
        stylesheetRoots.clear();
        controllerCache.clear();
        rootReplacers.clear();
        registeredScenes.clear();
        lastReloadTime.clear();
        sceneRootReplacer = null;
        stylesheetReplacer = null;
    }

    /**
     * Alias for {@link #closeAll()}, so an {@code FxLoader} can be used with
     * try-with-resources.
     */
    @Override
    public void close() {
        closeAll();
    }

    /**
     * Hot-reload a CSS stylesheet. Re-resolves the CSS URL, applies a versioned
     * URL (so JavaFX re-parses the file instead of reusing its cached
     * stylesheet), updates every registered scene and every root that received
     * the stylesheet through {@code @FxController(css = ...)}, and invokes the
     * stylesheet replacer callback if set.
     *
     * <p>Scene and root updates are marshalled to the JavaFX Application Thread
     * when this method is called from another thread.</p>
     *
     * @param cssPath the path to the CSS file to reload
     * @throws Exception if CSS reload fails
     */
    public void reloadCss(String cssPath) throws Exception {
        Objects.requireNonNull(cssPath, "cssPath");
        LoadedCssInfo info = loadedCssMap.get(cssPath);
        if (info == null) {
            // CSS not tracked, try to load it fresh
            String resolvedUrl = loadCss(cssPath);
            if (resolvedUrl != null) {
                List<String> urls = new ArrayList<>();
                urls.add(resolvedUrl);
                invokeStylesheetReplacer(urls);
            }
            return;
        }

        URL cssUrl = resolveCssUrl(info.cssPath);
        if (cssUrl == null) {
            LOG.log(System.Logger.Level.WARNING,
                    "Cannot reload stylesheet " + info.cssPath + ": no longer found on the classpath");
            return;
        }

        String baseUrl = cssUrl.toExternalForm();
        String appliedUrl = versionedCssUrl(baseUrl, cssReloadVersion.incrementAndGet());
        String previousUrl = info.appliedUrl;
        loadedCssMap.put(cssPath, new LoadedCssInfo(info.cssPath, baseUrl, appliedUrl));

        runOnFxThread(() -> {
            for (Scene scene : registeredScenes) {
                replaceStylesheet(scene.getStylesheets(), previousUrl, appliedUrl);
            }
            for (Map.Entry<Parent, Set<String>> entry : stylesheetRoots.entrySet()) {
                if (entry.getValue().contains(cssPath)) {
                    replaceStylesheet(entry.getKey().getStylesheets(), previousUrl, appliedUrl);
                }
            }
        });

        // Invoke stylesheet replacer callback if set
        List<String> allUrls = new ArrayList<>();
        for (LoadedCssInfo cssInfo : loadedCssMap.values()) {
            allUrls.add(cssInfo.appliedUrl);
        }
        invokeStylesheetReplacer(allUrls);
    }

    private static void replaceStylesheet(ObservableList<String> stylesheets, String previousUrl, String appliedUrl) {
        stylesheets.remove(previousUrl);
        if (!stylesheets.contains(appliedUrl)) {
            stylesheets.add(appliedUrl);
        }
    }

    /**
     * Appends a version query parameter so JavaFX parses the file again. Only
     * {@code file:} URLs are versioned: for other protocols (e.g. {@code jar:})
     * a query would change the resource name and break resolution.
     */
    private static String versionedCssUrl(String url, long version) {
        if (!url.startsWith("file:")) {
            return url;
        }
        char separator = url.indexOf('?') >= 0 ? '&' : '?';
        return url + separator + "warmupReload=" + version;
    }

    private static void runOnFxThread(Runnable action) {
        if (Platform.isFxApplicationThread()) {
            action.run();
        } else {
            Platform.runLater(action);
        }
    }

    private void invokeStylesheetReplacer(List<String> urls) {
        Consumer<List<String>> replacer = stylesheetReplacer;
        if (replacer == null) {
            return;
        }
        try {
            replacer.accept(urls);
        } catch (RuntimeException e) {
            LOG.log(System.Logger.Level.WARNING, "Stylesheet replacer failed", e);
        }
    }

    /**
     * Start watching FXML and CSS files for changes in development mode. When a
     * watched file is modified, the corresponding FXML will be automatically
     * reloaded.
     *
     * @param directoriesToWatch paths to directories containing FXML/CSS files
     * @throws IOException if WatchService cannot be created
     */
    public void startFileWatching(String... directoriesToWatch) throws IOException {
        if (!developmentMode) {
            LOG.log(System.Logger.Level.DEBUG,
                    "startFileWatching ignored: development mode is disabled");
            return;
        }
        if (watching) {
            return;
        }
        Objects.requireNonNull(directoriesToWatch, "directoriesToWatch");

        WatchService service = FileSystems.getDefault().newWatchService();
        ExecutorService executor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "FxLoader-WatchService");
            t.setDaemon(true);
            return t;
        });

        boolean registeredAny = false;
        try {
            // Register each directory for modification events
            for (String dirPath : directoriesToWatch) {
                if (dirPath == null || dirPath.isEmpty()) {
                    continue;
                }
                Path dir = Paths.get(dirPath);
                if (Files.isDirectory(dir)) {
                    dir.register(service, StandardWatchEventKinds.ENTRY_MODIFY,
                            StandardWatchEventKinds.ENTRY_CREATE);
                    registeredAny = true;
                }
            }
        } catch (IOException | RuntimeException e) {
            executor.shutdownNow();
            try {
                service.close();
            } catch (IOException closeError) {
                e.addSuppressed(closeError);
            }
            throw e;
        }

        if (!registeredAny) {
            executor.shutdownNow();
            service.close();
            return;
        }

        watchService = service;
        watchExecutor = executor;
        watching = true;

        // Start the watch loop
        executor.submit(this::watchLoop);
    }

    /**
     * Stop watching files and cleanup resources.
     */
    public void stopFileWatching() {
        watching = false;

        WatchService service = watchService;
        watchService = null;
        if (service != null) {
            try {
                service.close();
            } catch (IOException e) {
                LOG.log(System.Logger.Level.DEBUG, "Failed to close FxLoader WatchService", e);
            }
        }

        ExecutorService executor = watchExecutor;
        watchExecutor = null;
        if (executor != null) {
            executor.shutdownNow();
            try {
                executor.awaitTermination(1, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * Background loop that processes WatchService events.
     */
    private void watchLoop() {
        // Capture the service locally: stopFileWatching() nulls the field, and a
        // loop that re-read it would NPE mid-iteration on shutdown.
        WatchService service = this.watchService;
        if (service == null) {
            return;
        }
        while (watching && !Thread.currentThread().isInterrupted()) {
            try {
                WatchKey key = service.take();
                String watchedDirectory = key.watchable() instanceof Path path
                        ? path.toString().replace('\\', '/')
                        : "";
                for (WatchEvent<?> event : key.pollEvents()) {
                    Path changedFile = (Path) event.context();
                    String changed = changedFile.toString().replace('\\', '/');
                    String fileName = changed.toLowerCase(Locale.ROOT);
                    // Debounce per watched file, not per bare file name: two
                    // directories can contain files with the same name.
                    if (!shouldReload((watchedDirectory + "/" + changed).toLowerCase(Locale.ROOT))) {
                        continue;
                    }
                    if (fileName.endsWith(".fxml")) {
                        // Find matching loaded FXML and trigger reload
                        for (LoadedFxmlInfo info : loadedFxmlMap.values()) {
                            if (info.fxmlPath.endsWith(changed)) {
                                try {
                                    Platform.runLater(() -> {
                                        try {
                                            reloadFxml(info.fxmlPath);
                                        } catch (Exception e) {
                                            LOG.log(System.Logger.Level.ERROR, () -> "Failed to reload FXML: " + info.fxmlPath
                                                    + " - " + e.getMessage());
                                        }
                                    });
                                } catch (IllegalStateException e) {
                                    LOG.log(System.Logger.Level.DEBUG,
                                            "JavaFX toolkit is shutting down; skipping FXML reload", e);
                                }
                                break;
                            }
                        }
                    } else if (fileName.endsWith(".css")) {
                        // Find matching loaded CSS and trigger reload
                        for (LoadedCssInfo info : loadedCssMap.values()) {
                            if (info.cssPath.endsWith(changed)) {
                                try {
                                    reloadCss(info.cssPath);
                                } catch (Exception e) {
                                    LOG.log(System.Logger.Level.ERROR, () -> "Failed to reload CSS: " + info.cssPath
                                            + " - " + e.getMessage());
                                }
                                break;
                            }
                        }
                    }
                }

                if (!key.reset()) {
                    watching = false;
                    break;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (ClosedWatchServiceException e) {
                // stopFileWatching() closed the service; exit quietly.
                break;
            }
        }
    }

    /**
     * Build a tracking key for an FXML based on controller class and path.
     */
    private String buildTrackingKey(Class<?> controllerClass, String fxmlPath) {
        if (controllerClass != null) {
            return controllerClass.getName() + "#" + fxmlPath;
        }
        return fxmlPath;
    }

    /**
     * Resolves a classpath resource through the thread context class loader.
     * ClassLoader#getResource does not accept a leading slash, so it is removed.
     */
    private static URL contextResource(String path) {
        ClassLoader contextClassLoader = Thread.currentThread().getContextClassLoader();
        if (contextClassLoader == null) {
            return null;
        }
        String resourcePath = path.startsWith("/") ? path.substring(1) : path;
        return contextClassLoader.getResource(resourcePath);
    }

    /**
     * Reloads the controller bean under its annotation-processor name (the
     * simple class name), falling back to the decapitalized name used by
     * legacy or manual registrations.
     */
    private boolean reloadControllerBean(String beanName) {
        if (warmup.hotReload().reload(beanName)) {
            return true;
        }
        String decapitalized = Character.toLowerCase(beanName.charAt(0)) + beanName.substring(1);
        return !decapitalized.equals(beanName) && warmup.hotReload().reload(decapitalized);
    }

    /**
     * Computes the bean name for a controller class. The annotation processor
     * registers {@code @FxController} beans under the simple class name, so the
     * name must not be decapitalized.
     */
    String computeBeanName(Class<?> clazz) {
        String simpleName = clazz.getSimpleName();
        return simpleName.isEmpty() ? null : simpleName;
    }
}
