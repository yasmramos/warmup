# GraalVM Native Image

Warmup runs in a GraalVM native image with **no reflection configuration and no
resource configuration**. This page explains what works, what cannot work, and
how the build is wired.

Everything here was verified against `warmup-examples`, which the CI builds and
runs on every pull request (`native` job in `.github/workflows/maven.yml`).

## What works, and what cannot

| Bean source | Native image | Why |
|---|---|---|
| `@Singleton` / `@Component` / `@FxController` (annotation processor) | yes | the processor emits a `CompiledFactory` at build time, so no code is generated or looked up at runtime |
| `register(name, type, supplier, scope)` | yes | the supplier is the factory; nothing is generated |
| `registerDynamic(definition)` without a supplier | **no** | it needs a factory compiled at runtime, and a native image has no compiler |
| `@Conditional` | yes | the condition class name is stored in the definition; it is loaded with `Class.forName` and instantiated through a constructor handle at startup |

The last two lines are the whole trade-off: **compile-time DI fits native
images, runtime DI does not.** Warmup keeps the JIT for the JVM and refuses to
pretend in native mode.

A dynamic registration without a supplier fails with a message that says so:

```
Cannot create bean 'jitBean' (smoke.JitBean): no factory could be compiled for
it. GraalVM native images have no JIT compiler, so the bean must be visible to
the annotation processor.
```

## Why there is no reflection configuration

Native image needs `reflect-config.json` for every member it must reach
reflectively. Warmup's own paths do not:

- **Injection** uses `VarHandle`/`MethodHandle` resolved through
  `MethodHandles.privateLookupIn`, which GraalVM supports directly.
- **Generated accessors** hold a handle, not a `java.lang.reflect.Field`.
- **Event dispatch** and `@PreDestroy` invoke a handle resolved once at
  registration.
- **Registrar discovery** uses `ServiceLoader`, which native-image resolves at
  build time from `META-INF/services`.

The only reflection left is reading annotations (`@Order`, `@DependsOn`) at
startup, which needs no configuration either.

## Quick start

The example lives in `warmup-examples`:

```bash
# 1. Build the modules the example depends on
mvn -DskipTests install -pl warmup-core,warmup-processor -am

# 2. Build the native image
mvn -Pnative -pl warmup-examples package

# 3. Run it
./warmup-examples/target/hello-world Ada
# Hello, Ada! (injected by Warmup)
```

`native-maven-plugin` runs with `<fallback>false</fallback>`, so a build without
GraalVM fails instead of quietly producing a jar that is not native.

### Prerequisites

1. **GraalVM for JDK 21** (`native-image --version` must work).
2. **zlib development headers** — `native-image` links the image against zlib.
   On Debian/Ubuntu: `sudo apt-get install -y zlib1g-dev`. Without them the link
   step fails with `cannot find -lz`.
3. On Linux, `gcc` and `ld` from your distribution's toolchain.

## Measured

GraalVM CE 21.0.2, 4 vCPU container, `warmup-examples` (two beans):

| | native | JVM |
|---|---|---|
| Startup | **6 ms** | 120 ms |
| Image / artifact size | 16.8 MB | ~40 KB jar + JRE |
| Build time | 41 s | 2 s |

The 20x startup gap is the point of the feature: a desktop app that starts in
6 ms does not need a splash screen.

Numbers move with GraalVM version, CPU and bean count. Reproduce them with the
commands above; the CI job is the reference.

## How detection works

`Container` decides once, in a static initialiser:

```java
private static final boolean IS_NATIVE_IMAGE = computeNativeImage();

private static boolean computeNativeImage() {
    try {
        Class<?> imageInfoClass = Class.forName("org.graalvm.nativeimage.ImageInfo");
        MethodHandle inImageCode = MethodHandles.lookup()
                .unreflect(imageInfoClass.getMethod("inImageCode"));
        return Boolean.TRUE.equals(inImageCode.invoke());
    } catch (ReflectiveOperationException e) {
        return false;   // not GraalVM, or ImageInfo absent
    }
}
```

When the flag is true the container uses `NoOpJITCompiler`: `compile()` returns
empty, and resolution falls through to the clear error above instead of
attempting to define a class.

## Resolution in native mode

```mermaid
flowchart TD
    A[resolve bean] --> B{CompiledFactory<br/>registered?}
    B -->|Yes| C[factory.get<br/>wired at build time]
    B -->|No| D{Supplier<br/>registered?}
    D -->|Yes| E[supplier.get]
    D -->|No| F[IllegalStateException:<br/>no factory could be compiled]
```

## Maven profile

The profile is exactly what `warmup-examples/pom.xml` contains:

```xml
<profile>
    <id>native</id>
    <build>
        <plugins>
            <plugin>
                <groupId>org.graalvm.buildtools</groupId>
                <artifactId>native-maven-plugin</artifactId>
                <version>0.10.1</version>
                <extensions>true</extensions>
                <executions>
                    <execution>
                        <id>build-native</id>
                        <phase>package</phase>
                        <goals>
                            <goal>compile-no-fork</goal>
                        </goals>
                    </execution>
                </executions>
                <configuration>
                    <mainClass>io.github.yasmramos.warmup.examples.hello.HelloWorld</mainClass>
                    <imageName>hello-world</imageName>
                    <fallback>false</fallback>
                </configuration>
            </plugin>
        </plugins>
    </build>
</profile>
```

Copy it into your own application, changing `mainClass` and `imageName`.

## CI

```yaml
- uses: graalvm/setup-graalvm@v1
  with:
    java-version: '21'
    distribution: 'graalvm'
    github-token: ${{ secrets.GITHUB_TOKEN }}
    cache: maven

- run: sudo apt-get update && sudo apt-get install -y zlib1g-dev
- run: mvn -B -DskipTests install -pl warmup-core,warmup-processor -am
- run: mvn -B -Pnative -pl warmup-examples package -DskipTests
- run: ./warmup-examples/target/hello-world Ada
```

## Troubleshooting

### `cannot find -lz`

The zlib headers are missing. Install `zlib1g-dev` (Debian/Ubuntu) or the
equivalent for your distribution.

### `no factory could be compiled for it`

The bean was registered at runtime without a supplier. Either annotate it so the
processor generates a factory, or pass a supplier to `register(...)`.

### The image builds but a bean is missing

Check that the module with the annotated beans actually ran the annotation
processor, and that `META-INF/services/io.github.yasmramos.warmup.core.jit.FactoryRegistrar`
is in the jar. `unzip -l target/app.jar | grep META-INF/services` shows it.

## Not covered yet

- **JavaFX in a native image.** JavaFX needs Gluon Substrate (or an equivalent
  native JavaFX distribution); `warmup-javafx` has not been tested in a native
  image. The framework side is ready — the JavaFX side is a separate project.
- **Bean hot reload.** Class redefinition does not exist in a native image.

## See also

- [Architecture](architecture.md)
- [Compile-Time Processing](compile-time-processing.md)
- [Benchmarks](benchmarks.md)
