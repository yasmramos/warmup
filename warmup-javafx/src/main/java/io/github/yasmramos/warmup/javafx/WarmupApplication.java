package io.github.yasmramos.warmup.javafx;

import io.github.yasmramos.warmup.core.Warmup;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.stage.Stage;
import javafx.stage.WindowEvent;

/**
 * Base application class for JavaFX applications using Warmup DI. Automatically
 * initializes the container and provides lifecycle hooks.
 *
 * Usage:
 * <pre>
 * public class MyApp extends WarmupApplication {
 *     {@code @Override}
    protected void registerBeans(Warmup warmup) {
        warmup.register("service", MyService.class, MyService::new, Scope.SINGLETON);
    }

    {@code @Override}
 *     protected void onStart(Stage stage) {
 *         // Initialize UI
 *     }
 * }
 * </pre>
 *
 * Note: The default implementation uses Warmup.builder().build() for simple
 * setup. Override createWarmup() for custom configuration using
 * Warmup.builder().
 */
public abstract class WarmupApplication extends Application {

    private static final System.Logger LOG =
            System.getLogger(WarmupApplication.class.getName());

    private Warmup warmup;
    private FxLoader fxLoader;

    @Override
    public void init() throws Exception {
        // Let subclasses customize the builder before it is built. This runs
        // before build(), unlike registerBeans which runs against the live
        // container afterwards.
        Warmup.Builder builder = createWarmup();
        configure(builder);
        warmup = builder.build();

        // Configure beans (implemented by subclass)
        registerBeans(warmup);

        // Initialize FxLoader
        boolean devMode = warmup.isDevelopmentMode() || Boolean.getBoolean("warmup.dev.mode");
        fxLoader = new FxLoader(warmup, devMode);

        // Call custom init hook
        onInit();
    }

    @Override
    public void start(Stage primaryStage) throws Exception {
        if (fxLoader == null) {
            onStart(primaryStage);
            return;
        }

        // Make the primary window's scope current while the initial UI is
        // built, so @WindowScoped beans can be injected into the first view.
        fxLoader.beginWindowScope(primaryStage);
        try {
            onStart(primaryStage);
        } finally {
            fxLoader.endWindowScope();
        }

        // Use an event handler (not setOnHidden) so any handler installed by
        // the application is preserved. Closing destroys @WindowScoped beans.
        primaryStage.addEventHandler(WindowEvent.WINDOW_HIDDEN,
                event -> fxLoader.closeWindow(primaryStage));
    }

    @Override
    public void stop() throws Exception {
        try {
            // Call custom stop hook
            onStop();
        } finally {
            try {
                // Destroy view/window scopes before the container shuts down
                if (fxLoader != null) {
                    fxLoader.closeAll();
                }
            } catch (Exception e) {
                LOG.log(System.Logger.Level.WARNING, "Failed to close JavaFX scopes", e);
            }
            try {
                // Shutdown container
                if (warmup != null) {
                    warmup.shutdown();
                }
            } catch (Exception e) {
                LOG.log(System.Logger.Level.WARNING, "Failed to shut down the Warmup container", e);
            }
        }
    }

    /**
     * Configure beans in the Warmup container. Must be implemented by subclass.
     *
     * @param warmup the Warmup instance to registerBeans
     */
    protected abstract void registerBeans(Warmup warmup);

    /**
     * Called after container initialization but before UI start. Override for
     * custom initialization logic.
     *
     * @throws java.lang.Exception
     */
    protected void onInit() throws Exception {
        // Default: do nothing
    }

    /**
     * Called when the application starts. Override to set up the UI.
     *
     * @param stage primary stage
     * @throws java.lang.Exception
     */
    protected abstract void onStart(Stage stage) throws Exception;

    /**
     * Called when the application stops. Override for cleanup logic.
     *
     * @throws java.lang.Exception
     */
    protected abstract void onStop() throws Exception;

    /**
     * Get the Warmup instance.
     *
     * @return the Warmup instance
     */
    public Warmup getWarmup() {
        return warmup;
    }

    /**
     * Get the FxLoader instance for loading FXML views.
     *
     * @return the FxLoader
     */
    public FxLoader getFxLoader() {
        return fxLoader;
    }

    /**
     * Enable hot-reload mode for development. This method: 1. Sets the
     * warmup.dev.mode system property 2. Updates the FxLoader's developmentMode
     * flag at runtime via setter 3. Clears the controller cache to force fresh
     * controller creation
     *
     * Call this during development to enable full hot-reload functionality.
     */
    protected void enableHotReload() {
        warmup.setDevelopmentMode(true);
        if (fxLoader != null) {
            fxLoader.setDevelopmentMode(true);
            fxLoader.clearCache();
        }
    }

    /**
     * Register a loaded view for hot-reload. When the view's FXML changes, the
     * stage's scene root is replaced with the newly loaded root.
     *
     * <p>Several stages/views can be tracked independently with this overload;
     * prefer it over {@link #registerSceneForHotReload(Stage, Parent)}.</p>
     *
     * @param stage the stage displaying the view
     * @param view the loaded view (from {@code fxLoader.loadView(...)})
     */
    protected void registerSceneForHotReload(Stage stage, FxView<?> view) {
        if (fxLoader == null || stage == null || view == null) {
            return;
        }
        fxLoader.registerRootReplacer(view.fxmlPath(), newRoot -> Platform.runLater(() -> {
            if (stage.getScene() == null) {
                stage.setScene(new Scene(newRoot));
            } else {
                stage.getScene().setRoot(newRoot);
            }
        }));
    }

    /**
     * Register the current scene root for hot-reload support. This allows the
     * FxLoader to replace the scene root when FXML is reloaded.
     *
     * <p>This registers a global replacer: only the last call wins. Use
     * {@link #registerSceneForHotReload(Stage, FxView)} to track several views
     * independently.</p>
     *
     * @param stage the primary stage containing the scene
     * @param root the current root node of the scene
     */
    protected void registerSceneForHotReload(Stage stage, Parent root) {
        if (fxLoader == null) {
            return;
        }
        if (root == null) {
            throw new IllegalArgumentException("root cannot be null");
        }
        fxLoader.setSceneRootReplacer(newRoot -> Platform.runLater(() -> {
            if (stage.getScene() == null) {
                stage.setScene(new Scene(newRoot));
            } else {
                stage.getScene().setRoot(newRoot);
            }
        }));
    }

    /**
     * Customize the {@link Warmup.Builder} before the container is built. Called
     * by {@link #init()} before {@code build()}, so settings applied here (dev
     * mode, profiles, property sources, shutdown hook…) take effect on the
     * resulting container.
     *
     * <p>Override {@link #createWarmup()} instead when you need to replace the
     * builder itself. The default implementation does nothing.</p>
     *
     * @param builder the builder about to be built
     */
    protected void configure(Warmup.Builder builder) {
        // Default: no customization
    }

    /**
     * Creates the {@link Warmup.Builder} used by {@link #init()}. Override to
     * replace the builder; override {@link #configure(Warmup.Builder)} to tweak
     * the default one.
     *
     * @return a fresh builder
     */
    public Warmup.Builder createWarmup() {
        return Warmup.builder();
    }

    protected boolean isDevelopmentMode() {
        return warmup.isDevelopmentMode();
    }
}
