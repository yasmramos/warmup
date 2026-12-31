# Warmup DI Framework

A hybrid dependency injection engine combining compile-time code generation with runtime JIT compilation using ASM.

## Overview

Warmup is the evolution of traditional DI frameworks, featuring:

- **Path A (Compile-time)**: Annotation processor generates factories with zero-overhead resolution
- **Path B (JIT Runtime)**: Dynamic compilation with ASM for programmatically registered beans
- **Transparent Fallback**: Automatically compiles JIT if no compile-time factory exists
- **Background Warmup**: Async compilation post-registration to minimize first-call latency

## Documentation

| Document | Description |
|----------|-------------|
| [Getting Started](docs/getting-started.md) | Installation, basic usage, and quick start guide |
| [Architecture](docs/architecture.md) | Module structure, resolution paths, and container flow |
| [Annotations Reference](docs/annotations.md) | Detailed documentation for `@Bean`, `@Inject`, `@PostConstruct`, `@PreDestroy` |
| [Compile-Time Processing](docs/compile-time-processing.md) | How the annotation processor generates factories |
| [JIT Compilation](docs/jit-compilation.md) | Runtime bytecode generation with ASM |
| [Scopes and Lifecycle](docs/scopes-and-lifecycle.md) | SINGLETON vs PROTOTYPE, lifecycle callbacks |
| [GraalVM Native](docs/graalvm-native.md) | Native image compilation and configuration |
| [Public API](docs/public-api.md) | What is frozen in 1.x, what is `@Internal`, and how the snapshot guard works |
| [Roadmap](ROADMAP.md) | 1.0.0 gates, 1.1 candidates, and what is deliberately not built |
| [Changelog](CHANGELOG.md) | Changes per release |
| [Benchmarks](docs/benchmarks.md) | Performance benchmarks and comparison with Avaje Inject |
| [JavaFX Integration](docs/javafx-integration.md) | `@FxController`, `FxView`, `@ViewScoped`/`@WindowScoped` UI scopes, and FXML/CSS hot-reload |
| [Contributing](CONTRIBUTING.md) | Claiming an issue, branch and commit conventions, build commands and PR checklist |

## Architecture

```
warmup-parent/
├── warmup-core           # Core DI engine (Warmup, HybridContainer, annotations, ASM JIT compiler)
│                         # Annotations package: io.github.yasmramos.warmup.annotations
│                         # ASM JIT package: io.github.yasmramos.warmup.asm
├── warmup-processor      # Annotation processor for compile-time factory generation
├── warmup-javafx         # JavaFX integration (@FxController, FxLoader, UI scopes, hot-reload)
├── warmup-javafx-demo    # Runnable JavaFX demo application
└── warmup-benchmarks     # JMH benchmarks comparing vs Avaje Inject
```

## Quick Start

### Maven Dependency

```xml
<dependency>
    <groupId>io.github.yasmramos</groupId>
    <artifactId>warmup-core</artifactId>
    <version>1.0.0-SNAPSHOT</version>
</dependency>
```

### Basic Usage

```java
import io.github.yasmramos.warmup.core.Warmup;
import io.github.yasmramos.warmup.annotations.Component;
import io.github.yasmramos.warmup.annotations.Singleton;
import io.github.yasmramos.warmup.annotations.Inject;
import io.github.yasmramos.warmup.annotations.Factory;
import io.github.yasmramos.warmup.annotations.Bean;

// Define your beans using stereotype annotations
@Singleton  // or @Component, @Prototype
public class UserService {
    
    @Inject
    private UserRepository repository;
    
    public String getUser(int id) {
        return repository.findById(id).getName();
    }
}

@Singleton
public class UserRepository {
    public User findById(int id) {
        return new User(id, "John Doe");
    }
}

// Or use @Factory with @Bean methods for producer-style configuration
@Factory
public class AppConfig {
    
    @Bean
    public DataSource dataSource() {
        return new DataSource();
    }
    
    @Bean(scope = Bean.Scope.PROTOTYPE)
    public Service service(Repository repo) {
        return new Service(repo);
    }
}

// Create container and resolve beans
public class Main {
    public static void main(String[] args) {
        // Simple usage with Warmup.builder().build()
        Warmup warmup = Warmup.builder().build();
        
        // Resolve beans (automatically uses compile-time factories if available)
        UserService service = warmup.get(UserService.class);
        System.out.println(service.getUser(1));
        
        // Shutdown when done
        warmup.shutdown();
    }
}
```

### JavaFX

The `warmup-javafx` module wires JavaFX controllers into the container. Extend
`WarmupApplication`, annotate controllers with `@FxController`, and load them as
typed `FxView`s; `@ViewScoped` and `@WindowScoped` beans live for one view or
one window, and FXML/CSS hot-reload is available in dev mode:

```java
public final class DemoApp extends WarmupApplication {
    public static void main(String[] args) {
        launch(args);
    }

    @Override
    protected void onStart(Stage stage) throws Exception {
        FxView<MainController> view = getFxLoader().loadView(MainController.class);
        Scene scene = new Scene(view.root(), 640, 420);
        getFxLoader().registerScene(scene);
        registerSceneForHotReload(stage, view);
        stage.setScene(scene);
        stage.show();
    }
}

@FxController(fxml = "/io/github/yasmramos/warmup/demo/main.fxml",
              css = "/io/github/yasmramos/warmup/demo/demo.css")
public class MainController {
    @Inject
    GreetingService greetingService; // injected by the generated factory
}
```

See the [JavaFX Integration guide](docs/javafx-integration.md) for the full
setup, and `warmup-javafx-demo` for a runnable example
(`mvn -pl warmup-javafx-demo javafx:run`).

### Annotations

Warmup provides a comprehensive set of annotations for dependency injection:

**Stereotype Annotations (class-level):**
- `@Singleton` - Marks a class as a singleton bean (single shared instance)
- `@Component` - Marks a class as a component bean (equivalent to @Singleton)
- `@Prototype` - Marks a class as a prototype bean (new instance on each resolution)
- `@Factory` - Marks a class as a configuration class containing `@Bean` producer methods

**Producer Annotation (method-level):**
- `@Bean` - Used inside `@Factory` classes to mark methods that produce beans. Supports `scope` attribute with values: `SINGLETON`, `PROTOTYPE`, `CUSTOM`

**Injection Annotations:**
- `@Inject` - Marks constructor, field, method, or parameter for dependency injection
- `@Named` - Qualifier to specify which bean to inject by name when multiple implementations exist
- `@Primary` - Marks a bean as the primary candidate when multiple implementations of the same type exist
- `@Lazy` - Marks a dependency for lazy resolution (instantiated on first access)
- `@Provider<T>` - Functional interface for explicit lazy injection via `get()` method

**Lifecycle Annotations:**
- `@PostConstruct` - Marks a method to be called after bean construction and dependency injection
- `@PreDestroy` - Marks a method to be called before bean destruction

**Conditional Registration:**
- `@Profile` - Conditionally register beans based on active profiles (supports negation with `!` prefix)
- `@Conditional` - Specify custom conditions for bean registration via `Condition` implementations

**Configuration:**
- `@Value` - Inject configuration values with placeholder syntax `${key}` or `${key:defaultValue}`

```java
import io.github.yasmramos.warmup.annotations.*;
import io.github.yasmramos.warmup.annotations.Bean.Scope;

// Stereotype annotations for class-level bean registration
@Singleton  // or @Component, @Prototype
public class UserService {
    
    @Inject
    private UserRepository repository;
    
    @PostConstruct
    public void init() {
        // Initialization logic after dependencies are injected
    }
}

// Factory class with @Bean producer methods
@Factory
public class AppConfig {
    
    @Bean(scope = Scope.SINGLETON)
    public DataSource dataSource() {
        return new DataSource();
    }
    
    @Bean
    public Service service(Repository repo) {
        return new Service(repo);
    }
}

// Conditional registration with profiles
@Singleton
@Profile("dev")
public class DevDatabase implements Database {
    // Only registered when "dev" profile is active
}

// Custom condition for bean registration
@Singleton
@Conditional(DatabasePresentCondition.class)
public class DatabaseService {
    // Only registered if DatabasePresentCondition.matches() returns true
}

// Configuration value injection
@Singleton
public class ConfigService {
    
    @Value("${app.timeout:30}")
    private int timeout;
    
    @Inject
    public void setDatabaseUrl(@Value("${db.url:jdbc:h2:mem:test}") String url) {
        // Setter injection with default value
    }
}
```

For detailed annotation documentation, see [Annotations Reference](docs/annotations.md).

## API Reference

### Core Interfaces

#### `CompiledFactory<T>`

```java
@FunctionalInterface
public interface CompiledFactory<T> {
    /**
     * Creates a new instance of the bean.
     * @param dependencies array of resolved dependencies (order matches registration)
     * @return a new bean instance
     */
    T create(Object... dependencies);
    
    /**
     * Returns the bean class this factory creates.
     * Used for validation and diagnostics.
     */
    default Class<T> getBeanType() { return null; }
    
    /**
     * Returns the number of dependencies this factory expects.
     * Used for validation before invocation.
     */
    default int getDependencyCount() { return 0; }
    
    /**
     * Wires this factory with its dependency factories.
     * Called by the container after all factories are registered.
     */
    default void wire(CompiledFactory<?>[] dependencyFactories) {
        // Default: no wiring support (legacy or no dependencies)
    }
    
    /**
     * Creates a bean instance using wired dependency factories.
     * Avoids Object[] allocation by calling dependency factories directly.
     */
    default T get() {
        // Default: delegate to create() with no dependencies
        return create();
    }
}
```

Implemented by both compile-time generated factories and JIT-compiled factories.

#### `JITCompiler`

```java
public interface JITCompiler {
    /**
     * Compiles a factory for the given bean type.
     */
    <T> CompiledFactory<T> compile(Class<T> beanClass, Class<?>... dependencyClasses)
        throws CompilationException;
    
    /**
     * Asynchronously compiles a factory in the background.
     */
    <T> CompletableFuture<CompiledFactory<T>> compileAsync(
        Class<T> beanClass, 
        Class<?>... dependencyClasses
    );
    
    /**
     * Asynchronously compiles a factory using the provided executor service.
     */
    <T> CompletableFuture<CompiledFactory<T>> compileAsync(
        Class<T> beanClass,
        ExecutorService executor,
        Class<?>... dependencyClasses
    );
    
    boolean hasCompiledFactory(Class<?> beanClass);
    <T> Optional<CompiledFactory<T>> getCachedFactory(Class<T> beanClass);
    boolean unloadFactory(Class<?> beanClass);
    CompilationStats getStats();
    void clear();
}
```

See [JIT Compilation](docs/jit-compilation.md) for implementation details.

#### `Warmup` (Main Entry Point)

```java
public class Warmup implements AutoCloseable {
    
    // Simple usage with builder pattern
    public static Builder builder();
    
    // Advanced configuration via Builder
    // Warmup.builder().diagnostic(true).maxPendingCompilations(20).build();
    
    // Resolve beans by type
    public <T> T resolve(Class<T> clazz);
    public <T> T get(Class<T> clazz);  // Alias for resolve()
    
    // Collection resolution
    public <T> List<T> resolveAll(Class<T> clazz);           // For List<T>, Set<T> injection
    public <T> Map<String, T> resolveAllAsMap(Class<T> clazz); // For Map<String, T> injection
    
    // Bean names
    public Set<String> getBeanNames();
    
    // Diagnostics
    public List<ResolutionDiagnostic> getDiagnostics();
    
    // Registration methods
    public <T> void register(String name, Class<T> type, Supplier<T> supplier, Scope scope);
    public <T> void registerFactory(String beanName, Class<T> type, CompiledFactory<T> factory);
    public void registerDynamic(BeanDefinition definition);
    public <T> void register(BeanDefinition definition, CompiledFactory<T> factory);
    
    // Hot reload capability
    public HotReloadCapable hotReload();
    
    // Metrics
    public ContainerMetrics getMetrics();
    public CompilationStats getCompilationStats();
    
    // Shutdown
    public void shutdown();
    public void close();  // AutoCloseable
}
```

**Builder API:**

```java
Warmup warmup = Warmup.builder()
    .profiles("dev", "debug")              // Active profiles for @Profile conditional registration
    .diagnostic(true)                      // Enable diagnostic mode for debugging
    .maxPendingCompilations(20)            // Backpressure control for background JIT
    .jitCompiler(customCompiler)           // Custom JIT compiler (optional)
    .autoDiscoverFactories(true)           // Enable ServiceLoader factory discovery
    .metrics(true)                         // Enable metrics collection
    .propertyResolver(customResolver)      // Custom PropertyResolver for @Value
    .propertySource(customSource)          // Add custom PropertySource
    .propertiesFile("/path/to/app.properties") // Load properties from file
    .enableEnvironment(true)               // Include system environment variables
    .enableSystemProperties(true)          // Include system properties
    .build();
```

See [Getting Started](docs/getting-started.md) for usage examples.

## New Features

### Configuration and Property System

Warmup provides a comprehensive property resolution system for externalizing configuration:

**Property Resolution:**
- `@Value` annotation injects configuration values with placeholder syntax
- Supports default values: `${key:defaultValue}`
- Type conversion for int, long, boolean, and other primitive types

**PropertySource Implementations:**
- `SystemPropertiesPropertySource` - Java system properties
- `SystemEnvironmentPropertySource` - OS environment variables
- `PropertiesFilePropertySource` - Load from `.properties` files
- Custom implementations via `PropertySource` interface

```java
@Singleton
public class DatabaseConfig {
    
    @Value("${db.url:jdbc:h2:mem:test}")
    private String url;
    
    @Value("${db.pool.size:10}")
    private int poolSize;
    
    @Value("${db.enabled:true}")
    private boolean enabled;
}

// Configure via Builder
Warmup warmup = Warmup.builder()
    .propertiesFile("/app/config.properties")
    .enableEnvironment(true)
    .enableSystemProperties(true)
    .build();
```

### Profiles

Conditional bean registration based on active profiles:

```java
// Only registered when "dev" profile is active
@Singleton
@Profile("dev")
public class DevDatabase implements Database { }

// Only registered when "prod" profile is active
@Singleton
@Profile("prod")
public class ProdDatabase implements Database { }

// Registered unless "test" profile is active (negation)
@Singleton
@Profile("!test")
public class RealEmailService implements EmailService { }

// Activate profiles via Builder
Warmup warmup = Warmup.builder()
    .profiles("dev", "debug")
    .build();

// Or via system property
System.setProperty("warmup.profiles.active", "dev,debug");
```

### Conditional Registration

Custom conditions for fine-grained control over bean registration:

```java
// Custom condition implementation
public class DatabasePresentCondition implements Condition {
    @Override
    public boolean matches(ConditionContext context) {
        return context.getPropertyResolver()
            .getProperty("database.url") != null;
    }
}

// Apply condition to bean
@Singleton
@Conditional(DatabasePresentCondition.class)
public class DatabaseService {
    // Only registered if condition matches
}

// Multiple conditions (all must match)
@Singleton
@Conditional({DatabasePresentCondition.class, CacheEnabledCondition.class})
public class CachedDatabaseService { }
```

### Collection Injection

Automatic resolution of multiple beans of the same type:

```java
@Singleton
public class PaymentProcessorRegistry {
    
    private final List<PaymentProcessor> processors;
    private final Map<String, PaymentProcessor> processorMap;
    
    // Inject all PaymentProcessor beans as a List
    @Inject
    public PaymentProcessorRegistry(List<PaymentProcessor> processors) {
        this.processors = processors;
    }
    
    // Inject all PaymentProcessor beans as a Map with bean names as keys
    @Inject
    public void setProcessorMap(Map<String, PaymentProcessor> map) {
        this.processorMap = map;
    }
}

// Resolve collections programmatically
List<PaymentProcessor> allProcessors = warmup.resolveAll(PaymentProcessor.class);
Map<String, PaymentProcessor> processorMap = warmup.resolveAllAsMap(PaymentProcessor.class);
Set<String> beanNames = warmup.getBeanNames();
```

## Paths Explained

### Path A: Compile-Time (Zero Overhead)

1. Annotation processor scans `@Bean` classes
2. Generates `XXX$$WarmupFactory` implementing `CompiledFactory<T>`
3. Factory registered automatically via ServiceLoader
4. Resolution: direct factory call (no reflection)

**Generated Code Example:**
```java
public class UserService$$WarmupFactory implements CompiledFactory<UserService> {
    @Override
    public UserService create(Object... dependencies) {
        return new UserService((UserRepository) dependencies[0]);
    }
    
    @Override
    public Class<UserService> getBeanType() {
        return UserService.class;
    }
    
    @Override
    public int getDependencyCount() {
        return 1;
    }
}
```

See [Compile-Time Processing](docs/compile-time-processing.md) for details.

### Path B: JIT Runtime (ASM-based)

1. Bean registered programmatically via `registerDynamic()`
2. On first resolve, ASM generates bytecode for factory
3. Custom ClassLoader loads the factory class
4. Subsequent resolves use cached compiled factory

**Bytecode Generated:**
```
NEW com/example/MyBean
DUP
ALOAD 1  // dependencies array
ICONST_0
AALOAD
CHECKCAST com/example/Dependency
INVOKESPECIAL MyBean.<init>(Lcom/example/Dependency;)V
ARETURN
```

See [JIT Compilation](docs/jit-compilation.md) for implementation details.

### Fallback Mechanism

If neither compile-time nor JIT factory exists:
- Container uses reflective instantiation (one-time cost)
- Triggers background JIT compilation for future calls (JVM only)
- In GraalVM native image: stays in reflection mode (JIT disabled)

## Benchmarks

Run benchmarks:
```bash
cd warmup-benchmarks
mvn clean package
java -jar target/benchmarks.jar
```

### Scenarios

| Benchmark | Metric | Beans |
|-----------|--------|-------|
| `ResolutionBenchmark` | Resolution time (ns/op) | 10, 100, 1000 |
| `StartupBenchmark` | Startup time (ms) | 10, 100, 1000 |
| `AvajeInjectBenchmark` | Comparison with Avaje | Various |

Note: `JitCompilationBenchmark` and `MemoryFootprintBenchmark` were removed as they are not implemented.

### Measured Results (Indicative)

| Operation | Warmup Compile | Warmup JIT |
|-----------|----------------|------------|
| prototypeResolve (100 beans) | ~98 ns/op | ~105 ns/op |
| singletonCachedResolve (100 beans) | ~73 ns/op | ~80 ns/op |
| compiledFactoryCreate | ~1.7 ns/op | ~1.8 ns/op |
| Startup (100 beans) | ~8-12 ms | ~15-25 ms |

Results vary by JVM, hardware, and bean complexity. See [Benchmarks](docs/benchmarks.md) for detailed methodology.

## GraalVM Native Image

Warmup builds as a native image with **no reflection configuration and no
resource configuration**. The JIT is disabled automatically, so beans must come
from the annotation processor or from a supplier:

```bash
mvn -DskipTests install -pl warmup-core,warmup-processor -am
mvn -Pnative -pl warmup-examples package
./warmup-examples/target/hello-world Ada
# Hello, Ada! (injected by Warmup)
```

Measured with GraalVM CE 21.0.2: **6 ms startup** against 120 ms on the JVM, in
a 16.8 MB image. A `registerDynamic()` bean with no supplier cannot work in a
native image — there is no compiler — and fails with a message that says so.

See [GraalVM Native](docs/graalvm-native.md) for the profile, the CI job and
troubleshooting.

## Thread Safety

- All containers are thread-safe using lock-free structures
- `ConcurrentHashMap` for O(1) bean lookup
- `AtomicInteger` / `Semaphore` for backpressure control
- `LongAdder` for metrics accumulation

## Memory Management

- Custom `WarmupClassLoader` supports class unloading
- Call `unloadFactory()` to free metaspace
- Background GC triggered on factory removal

## Testing

```java
@Test
void testMockInjection() {
    // Use Warmup.builder().build() for simple testing
    Warmup warmup = Warmup.builder().build();
    
    // Register mock without annotation processing
    MyService mock = Mockito.mock(MyService.class);
    warmup.register("mockService", MyService.class, () -> mock, Scope.SINGLETON);
    
    MyService resolved = warmup.get(MyService.class);
    assertSame(mock, resolved);
    
    warmup.shutdown();
}

@Test
void testContainerReset() {
    Warmup warmup = Warmup.builder().build();
    // ... use container
    warmup.shutdown(); // Clears all caches
}

@Test
void testWithCustomConfig() {
    // Use builder for advanced test configuration
    Warmup warmup = Warmup.builder()
        .diagnostic(true)
        .profiles("test")
        .build();
    
    // Register test doubles
    warmup.register("testService", TestService.class, TestService::new, Scope.SINGLETON);
    
    TestService service = warmup.get(TestService.class);
    assertNotNull(service);
    
    warmup.shutdown();
}
```

## Build Requirements

- Java 21+
- Maven 3.8+
- ASM 9.x
- JavaFX 21+ (for warmup-javafx module)

## Build Commands

```bash
# Full build
mvn clean install

# Run tests
mvn test

# Skip tests
mvn package -DskipTests

# Run specific benchmark
java -jar warmup-benchmarks/target/benchmarks.jar \
     ".*ResolutionBenchmark.*"
```

## License

MIT License - See LICENSE file for details.

## Contributing

1. Fork the repository
2. Create feature branch (`git checkout -b feature/amazing-feature`)
3. Commit changes (`git commit -m 'feat: add amazing feature'`)
4. Push to branch (`git push origin feature/amazing-feature`)
5. Open Pull Request

## Authors

- yasmramos - Initial work

## Acknowledgments

- ASM team for bytecode manipulation library
- OpenJDK JMH team for benchmarking framework
- Spring and Dagger teams for inspiration