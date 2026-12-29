package io.github.yasmramos.warmup.javafx;

import io.github.yasmramos.warmup.core.Warmup;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.stage.Stage;
import javafx.stage.WindowEvent;

/**
 * Base application class for JavaFX applications using Warmup DI. Initializes
 * the container, creates an {@link FxLoader}, and exposes lifecycle hooks.
 *
 * <p>Example:</p>
 * <pre>{@code
 * public class MyApp extends WarmupApplication {
 *     @Override
 *     protected void registerBeans(Warmup warmup) {
 *         warmup.register("service", MyService.class, MyService::new, Scope.SINGLETON);
 *     }
 *
 *     @Override
 *     protected void onStart(Stage stage) {
 *         // Initialize UI
 *     }
 * }
 * }</pre>
 *
 * <p>The default implementation uses {@code Warmup.builder().build()}. Override
 * {@link #createWarmup()} to replace the builder, or {@link #configure(Warmup.Builder)}
 * to customize the default one.</p>
 *
 * @since 1.0.0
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

        try {
            // Configure beans (implemented by subclass)
            registerBeans(warmup);

            // Initialize FxLoader
            boolean devMode = warmup.isDevelopmentMode() || Boolean.getBoolean("warmup.dev.mode");
            fxLoader = new FxLoader(warmup, devMode);

            // Call custom init hook
            onInit();
        } catch (Exception | Error e) {
            // JavaFX does not call stop() when init() fails, so a failed startup
            // must release the container and its threads here.
            releaseResources();
            throw e;
        }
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
            releaseResources();
        }
    }

    /**
     * Destroys JavaFX scopes and shuts the container down, tolerating failures
     * so one failing step does not skip the rest. Also used when {@link #init()}
     * fails, because JavaFX never calls {@link #stop()} in that case.
     */
    private void releaseResources() {
        FxLoader loader = fxLoader;
        fxLoader = null;
        try {
            // Destroy view/window scopes before the container shuts down
            if (loader != null) {
                loader.closeAll();
            }
        } catch (Exception e) {
            LOG.log(System.Logger.Level.WARNING, "Failed to close JavaFX scopes", e);
        }

        Warmup container = warmup;
        warmup = null;
        try {
            if (container != null) {
                container.shutdown();
            }
        } catch (Exception e) {
            LOG.log(System.Logger.Level.WARNING, "Failed to shut down the Warmup container", e);
        }
    }

    /**
     * Configures beans in the Warmup container. Must be implemented by the
     * subclass.
     *
     * @param warmup the container to register beans in
     */
    protected abstract void registerBeans(Warmup warmup);

    /**
     * Called after container initialization but before UI start. Override for
     * custom initialization logic.
     *
     * @throws Exception if initialization fails
     */
    protected void onInit() throws Exception {
        // Default: do nothing
    }

    /**
     * Called when the application starts. Override to set up the UI.
     *
     * @param stage primary stage
     * @throws Exception if UI setup fails
     */
    protected abstract void onStart(Stage stage) throws Exception;

    /**
     * Called when the application stops. Override for cleanup logic.
     *
     * @throws Exception if cleanup fails
     */
    protected abstract void onStop() throws Exception;

    /**
     * Returns the Warmup container.
     *
     * @return the container, or {@code null} before {@link #init()} and after
     * {@link #stop()} (or a failed startup)
     */
    public Warmup getWarmup() {
        return warmup;
    }

    /**
     * Returns the FxLoader used for loading FXML views.
     *
     * @return the loader, or {@code null} before {@link #init()} and after
     * {@link #stop()} (or a failed startup)
     */
    public FxLoader getFxLoader() {
        return fxLoader;
    }

    /**
     * Enables development mode on the container and the FxLoader, and clears
     * the controller cache so subsequent loads create fresh controllers.
     *
     * <p>Call this after {@link #init()}, for example from {@link #onInit()}.</p>
     */
    protected void enableHotReload() {
        if (warmup != null) {
            warmup.setDevelopmentMode(true);
        }
        if (fxLoader != null) {
            fxLoader.setDevelopmentMode(true);
            fxLoader.clearCache();
        }
    }

    /**
     * Registers a loaded view for hot-reload. When the view's FXML changes, the
     * stage's scene root is replaced with the newly loaded root.
     *
     * <p>Each FXML path can be tracked independently. If the same FXML is loaded
     * into several stages, register only one of them: a reload produces a single
     * new root, and a {@link Parent} cannot belong to two scenes at once.</p>
     *
     * @param stage the stage displaying the view
     * @param view the loaded view (from {@code fxLoader.loadView(...)})
     * @throws IllegalArgumentException if {@code stage} or {@code view} is null
     */
    protected void registerSceneForHotReload(Stage stage, FxView<?> view) {
        if (stage == null) {
            throw new IllegalArgumentException("stage cannot be null");
        }
        if (view == null) {
            throw new IllegalArgumentException("view cannot be null");
        }
        if (fxLoader == null) {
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
     * Registers the current scene root for hot-reload support. This allows the
     * FxLoader to replace the scene root when FXML is reloaded.
     *
     * <p>This registers a global replacer: only the last call wins. Use
     * {@link #registerSceneForHotReload(Stage, FxView)} to track several
     * distinct FXML paths independently.</p>
     *
     * @param stage the primary stage containing the scene
     * @param root the current root node of the scene
     * @throws IllegalArgumentException if {@code stage} or {@code root} is null
     */
    protected void registerSceneForHotReload(Stage stage, Parent root) {
        if (stage == null) {
            throw new IllegalArgumentException("stage cannot be null");
        }
        if (root == null) {
            throw new IllegalArgumentException("root cannot be null");
        }
        if (fxLoader == null) {
            return;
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

    /**
     * Returns whether the container is in development mode.
     *
     * @return {@code true} if development mode is enabled; {@code false} before
     * {@link #init()} or when development mode is disabled
     */
    protected boolean isDevelopmentMode() {
        return warmup != null && warmup.isDevelopmentMode();
    }
}
