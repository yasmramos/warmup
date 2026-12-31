# Changelog

All notable changes to Warmup are documented here.

The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/) and
the project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).
Sections use the verbs the format defines: `Added`, `Changed`, `Deprecated`,
`Removed`, `Fixed`, `Security`.

Anything that changes a public signature is a `BREAKING CHANGE:` and must also
update the API snapshot (`docs/public-api.md`), so the diff shows up in the
commit that causes it.

## [Unreleased]

### Added

- **Compile-time DI.** `WarmupProcessor` generates a `CompiledFactory` per bean
  and a `GeneratedFactoryRegistrar` per module, both as ASM bytecode. No source
  generation, no reflection at creation time.
- **Annotations.** `@Singleton`, `@Prototype`, `@Component`, `@Factory`, `@Bean`,
  `@Inject`, `@Named`, `@Primary`, `@Lazy`, `@Value`, `@Provider`,
  `@PostConstruct`, `@PreDestroy`, `@Profile`, `@Conditional`, `@Order`,
  `@DependsOn`, `@EventListener`.
- **Runtime container.** `Warmup` facade with `resolve`, `resolveAll`, `handle`,
  `register`, `registerDynamic`, `shutdown`; `Container` with singleton and
  prototype scopes, custom scope handlers, property sources, application events,
  metrics and resolution diagnostics.
- **JIT path.** `AsmJITCompiler` compiles a factory at runtime for beans that the
  annotation processor never saw, so `registerDynamic` works without a supplier
  on the JVM.
- **JavaFX.** `@FxController`, `FxLoader`, `FxView`, `WarmupApplication`,
  `@ViewScoped` and `@WindowScoped` UI scopes, and FXML/CSS hot reload that swaps
  `Scene.setRoot` instead of rebuilding the scene.
- **GraalVM native image.** Compile-time beans and supplier-registered beans run
  in a native image with no reflection configuration and no resource
  configuration. `warmup-examples` builds one in CI; measured 6 ms startup
  against 120 ms on the JVM.
- **API freeze.** `PublicApiSurfaceTest` in `warmup-core` and `warmup-javafx`
  fails the build when the public surface changes, and `@Internal` marks the
  engine so it stays free to move (`docs/public-api.md`).

### Changed

- **Injection no longer uses `Field.set` or `Method.invoke`.** An `InjectionPlan`
  holds `VarHandle`/`MethodHandle` instances in a `ClassValue`, and generated
  accessors store a handle instead of a `java.lang.reflect.Field`.
- **Event dispatch and `@PreDestroy`** resolve their handles at registration
  instead of reflecting on every call.
- **`@Conditional`** classes are instantiated through a constructor handle.

### Removed

- **Reflection fallback for bean creation.** A bean with no compiled factory and
  no supplier now fails with a message naming the reason instead of silently
  creating an unwired instance. In a native image the message says the bean must
  be visible to the annotation processor.

### Fixed

- The GraalVM guide described a reflection fallback and the reflection
  configuration it would need; both were wrong and are rewritten against a
  verified build (`docs/graalvm-native.md`).

## Release notes template

```markdown
## [x.y.z] - YYYY-MM-DD

### Added
### Changed
### Deprecated
### Removed
### Fixed
### Security
```
