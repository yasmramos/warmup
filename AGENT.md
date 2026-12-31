# AGENT.md — Guide for AI agents in Warmup

> **Purpose**: This file is the **single source of truth** for any AI agent
> (Claude, Copilot, Cursor, Aider, etc.) working on Warmup. Read it in full before touching
> code. If something is not here, ask before improvising.
>
> **Last updated**: 2026-12-29
> **Project version**: 1.0.0-SNAPSHOT
> **Current branch**: `main`
>
> **Language**: everything committed or published is written in **English** (see §1.1).

---

## 1. Language and style

### 1.1. Language
- **All content that is committed or published is written in English, without exceptions**: code,
  identifiers, comments, Javadoc, commit messages, branch names, PR/MR titles and
  descriptions, documentation (README, `docs/`, CHANGELOG), tests, configuration and
  compile-time/runtime error messages.
- **Discussion with the human**: Spanish is allowed in chat when the human writes in Spanish.
- **Rule of thumb**: if the text can end up in the repository, in a PR, in a release note
  or in a log visible to the user, write it in English.

### 1.2. Javadoc
- **Mandatory** on every `public` or `protected` class/method.
- **Optional** on `private`/`package-private` (but recommended when the logic is not obvious).
- Include `@param`, `@return`, `@throws`, `@since` (version), and `@see` when applicable.
- Use `<p>` for paragraphs, `<ul>` for lists, `{@code ...}` for inline code.
- **Examples**:
  - `WarmupApplication.java` (exemplary class-level Javadoc).
  - `Container.reload(String)` (exemplary Javadoc for a complex method).
- **Forbidden**: `@author` (the repo already has an author), empty Javadoc (`/** */`), Javadoc that repeats the method name.

### 1.3. Inline comments
- **Only for "why"**, not for "what". The code says what.
- **Forbidden**: `// increment i`, `// call the method`, `// TODO` without an issue, `// FIXME` without an issue.
- **Preferred**: `// OPTIMIZATION: skip singleton cache lookup for prototypes`, `// PHASE 2: inject deferred dependencies after publishing instance`.
- **TODOs**: always with an issue (`// TODO(#123): ...`) or with context (`// TODO: add timeout when X is implemented`).

### 1.4. Names
- **English**, camelCase, descriptive.
- **Forbidden**: `tmp`, `data`, `foo`, `bar`, `x1`, `doStuff()`, `handle()`, `process()`, `manager`, `helper`, `util`, `service` (bare).
- **Preferred**: `resolvedDefinition`, `factoryCache`, `injectDeferredDependencies()`, `isPrototypeController()`, `registeredScenes`.

---

## 2. Git workflow and commits

### 2.1. Branch strategy
- **`main`**: the only long-lived branch. Everything is merged here; `develop` was merged into `main` and deleted.
- **Feature branches**: `feature/<scope>-<short-desc>` cut from `main`.
  - Example: `feature/container-fix-classvalue-invalidation`.
- **Bugfix branches**: `fix/<scope>-<short-desc>`.
  - Example: `fix/processor-registrar-collision`.
- **Hotfix branches**: `hotfix/<scope>-<short-desc>` cut from `main`.
- **Docs branches**: `docs/<short-desc>`.
- **Refactor branches**: `refactor/<scope>-<short-desc>`.

### 2.2. Commits (Conventional Commits, English)
- **Format**: `<type>(<scope>): <subject>`
- **Allowed types**:
  - `feat`: new feature (for the user).
  - `fix`: bugfix.
  - `docs`: documentation only.
  - `style`: formatting (does not change logic).
  - `refactor`: code change (not a new feature, not a bugfix).
  - `perf`: performance improvement.
  - `test`: add/fix tests.
  - `build`: changes to the build system (Maven, Gradle, CI).
  - `ci`: changes to CI configuration.
  - `chore`: maintenance tasks (deps, versions).
  - `revert`: revert a previous commit.
- **Allowed scopes**:
  - `core`, `processor`, `javafx`, `benchmarks`, `examples`, `test`, `docs`, `ci`, `build`, `deps`, `release`.
  - If none fits, use the module name (`asm`, `spi`, `native`).
- **Subject**: imperative, no trailing period, ≤72 characters.
- **Body** (optional): "why", not "what". Lines ≤100 characters.
- **Footer** (optional): `BREAKING CHANGE: ...`, `Closes #123`, `Refs #456`.
- **Valid examples**:
```text
fix(core): invalidate ClassValue when register() is called post-startup
feat(processor): generate DependencyGraph cycle detection
refactor(core): extract ValueResolver from Container
test(core): add P0 regression tests for register() invalidation
docs(readme): rewrite positioning as "DI compile-time for JavaFX"
perf(core): use LongAdder for metrics counters
build(maven): add maven-central profile with GPG signing
ci(github): add matrix build for JDK 21
chore(deps): bump ASM from 9.5 to 9.6
```

- **Invalid examples**:
```text
fix: bug ← missing scope and descriptive subject
Fix: Register bean. ← capitalized and trailing period
feat(core): Added new feature ← past tense, not imperative
update stuff ← missing type and scope
WIP ← do not use WIP, use a draft PR
```

### 2.3. Pull Requests
- **Title**: same format as a commit (Conventional Commits).
- **Description**:
```markdown
## What
[Brief description of the change]

## Why
[Motivation: bug fixed, feature added, debt paid]

## How to test
- [ ] `mvn test` passes
- [ ] Manual test: [steps]
- [ ] Screenshots (if UI)

## Checklist
- [ ] Tests pass
- [ ] No compilation warnings (`mvn clean install -Pstrict`)
- [ ] Javadoc on new public methods
- [ ] CHANGELOG updated (if applicable)
- [ ] No known P0 bugs reintroduced (see §7)
- [ ] If public API is touched, it has been discussed with the human
```
- **Merge**: squash & merge to `main` (clean history).
- **Delete branch**: yes, after merge.

3. Project context
3.1. What Warmup is

    Warmup is compile-time DI for JavaFX.

    Niche: JavaFX desktop applications that want:

        Instant startup (~100ms vs ~3s for Spring Boot).

        Low RAM (~50MB vs ~300MB for Spring Boot).

        Hot reload of FXML, CSS and (in 0.2.0) beans.

        GraalVM native (no reflection in production).

        @FxController + FxLoader with automatic injection.

    It is not: another generic DI framework (Avaje/Dagger/Guice already exist).

    Target audience: JavaFX developers who hate Spring Boot for desktop.

3.2. Design philosophy

    Compile-time > reflection: the annotation processor generates ASM bytecode, not source.

    Dynamic > static: Container with ClassValue, hot reload, register() after startup.

    Fail-fast > fail-silent: requireDependency at runtime, DependencyGraph at compile time.

    JavaFX-first: @FxController, FxLoader, WarmupApplication are first-class.

    Modular: warmup-core, warmup-processor, warmup-javafx, warmup-benchmarks.

    No unnecessary external dependencies: ASM (necessary), JavaFX (only in warmup-javafx), JMH (only in warmup-benchmarks).

3.3. Relationship with Veld

    Veld (repo: yasmramos/veld) is the other project by the same author.

    Veld is static DI (static { } block, JavaPoet, no runtime).

    Warmup is dynamic DI (Container, ASM, hot reload).

    Do NOT merge Veld and Warmup. Only port pieces (see §8).

    Veld is a "laboratory" (experimentation). Warmup is a "product" (JavaFX).

4. Architecture and modules
4.1. Multi-module structure
```text
warmup-parent/
├── warmup-core           # Container, Warmup, CompiledFactory, BeanDefinition, JITCompiler, NoOpJITCompiler, AsmJITCompiler
├── warmup-processor      # WarmupProcessor (annotation processor) + FactoryBytecodeGenerator
├── warmup-javafx         # FxLoader, FxController, FxView, WarmupApplication
├── warmup-benchmarks     # JMH benchmarks (compare vs Avaje, Spring, Guice)
├── warmup-examples       # Examples (javafx-taskapp, hello-world) [PENDING]
└── warmup-javafx-test    # JavaFX-specific testing [PENDING, 0.2.0]
```

4.2. Module dependencies (DO NOT break!)
```text
warmup-processor  →  warmup-core       (for annotations and CompiledFactory)
warmup-javafx     →  warmup-core       (for Container, Warmup)
warmup-benchmarks →  warmup-core, warmup-processor, Avaje, Spring, Guice
warmup-core       →  (no external dependencies, ASM embedded)
```

    warmup-core MUST NOT depend on warmup-javafx. If you need something from JavaFX in core, it is a design error.

    warmup-processor MUST NOT depend on warmup-javafx. Integration with @FxController is done by fully qualified name (see WarmupProcessor.processFxControllers()).

    warmup-benchmarks may depend on everything (it is the only one that may).

4.3. Resolution paths

    Path A (compile-time): GeneratedFactoryRegistrar → CompiledFactory generated with ASM → no reflection.

    Path B (runtime JIT): AsmJITCompiler → compiles the factory at runtime → custom ClassLoader.

    Fallback (reflection): createViaReflection → only when there is no factory (or in native-image).

Rule: Path A always first. If resolvedDef.isCompileTime() == true, use factory.get() (wired). Only otherwise, use JIT or reflection.
4.4. Resolution flow (simplified)
```text
resolve(Class) → ClassValue.get() → ResolvedBeanDefinition
                                          │
                                          ├─ isNotFound? → IllegalStateException
                                          ├─ isPrototype? → createPrototypeBeanWithFactory
                                          ├─ hasPendingWarmup? → triggerBackgroundWarmup
                                          ├─ cachedInstance != null? → return cached
                                          ├─ factory != null? → registry.getInstance(definition, factory)
                                          └─ fallback → createViaReflection
```

5. Code rules
5.1. Java 21 (LTS)

    Use records for value objects (InjectionPoint, Dependency, FxView).

    Use sealed for closed hierarchies (when applicable).

    Use switch expressions when there are >2 branches.

    Use text blocks for multi-line strings (ASM descriptors, SQL, etc.).

    Use var only when the type is obvious from the right-hand side.

    Use Optional in public APIs, not in fields or parameters.

    Use List.copyOf() for defensive immutability.

    Use ConcurrentHashMap for caches, not HashMap + synchronized.

    Use ClassValue for per-type caches (O(1) without hashing).

    Use LongAdder for thread-safe counters (not AtomicLong under contention).

    Use System.Logger (JDK 9+), not SLF4J or System.out.

    Forbidden: synchronized on public methods (use ReentrantLock or ConcurrentHashMap).

    Forbidden: finalize() (use Cleaner or AutoCloseable).

5.2. ASM (bytecode generation)

    Use ClassWriter.COMPUTE_FRAMES (not COMPUTE_MAXS).

    Use V17 as the generated bytecode version (compatible with Java 17 consumers); source code is compiled with release 21.

    Mandatory chunking: if you generate >150 beans in a static { } block or method, split into initChunk_N (64KB limit per method).

    Mandatory requireDependency: every required dependency must be validated with requireDependency(dep, "message").

    Mandatory unloadFactory: on hot reload, call jitCompiler.unloadFactory(type) to release metaspace.

    Custom ClassLoader: for JIT, use WarmupClassLoader (not ClassLoader.getSystemClassLoader()).

    COMPUTE_FRAMES with getCommonSuperClass: override if necessary for non-loadable types.

5.3. Annotation Processor

    process() must return true only if it processed something. If there are no annotations, return false.

    process() must have a global try/catch. Never throw uncaught exceptions (it breaks the build with an ugly stack trace).

    Mandatory multi-round safety: clear per-round state (discoveredComponents.clear(), etc.), accumulate only what should persist (discoveredProfiles).

    Never load container classes from the processor (avoids NoClassDefFoundError in an isolated -processorpath). Use strings/markers.

    FilerException caught: in multi-round, skip duplicate generation with a NOTE.

    Messager with prefix: [Warmup] for NOTE, [Warmup ERROR] for ERROR.

    init() must initialize bytecodeGenerator: not in process() (it is recreated per round).

5.4. Testing

    JUnit 5 (not JUnit 4).

    AssertJ for fluent assertions (if available; otherwise JUnit assertEquals).

    try-with-resources for Warmup (avoids thread leaks).

    @BeforeEach with Warmup.builder().registerShutdownHook(false).build() (does not pollute the JVM).

    @AfterEach with warmup.shutdown().

    P0 tests (the 12 we already identified) are mandatory before touching Container/Processor.

    Integration tests: use annotations (@Singleton, @Inject, etc.), not manual registration.

5.5. JavaFX

    FxLoader only from the JavaFX Application Thread. Otherwise, use Platform.runLater + CompletableFuture with a timeout (30s).

    Scene.setRoot() for hot reload, not new Scene() (unless there is no scene).

    Platform.runLater to touch the UI from other threads.

    try-with-resources for WarmupApplication (or warmup.shutdown() in stop()).

    registerSceneForHotReload(Stage, FxView): preferred over (Stage, Parent) (allows multiple stages).

6. Naming conventions
6.1. Packages

    io.github.yasmramos.warmup.core.* — core.

    io.github.yasmramos.warmup.processor.* — processor.

    io.github.yasmramos.warmup.javafx.* — JavaFX.

    io.github.yasmramos.warmup.annotations.* — annotations.

    io.github.yasmramos.warmup.asm.* — ASM (to be moved to warmup-asm in 0.3.0).

    io.github.yasmramos.warmup.spi.* — extension SPI (0.3.0).

6.2. Classes

    Warmup (facade), Container (core), WarmupApplication (JavaFX base).

    FxLoader, FxController, FxView.

    CompiledFactory, JITCompiler, AsmJITCompiler, NoOpJITCompiler.

    BeanDefinition, ResolvedBeanDefinition, InjectionPoint, Dependency.

    GeneratedFactoryRegistrar (generated).

    DependencyGraph (processor).

    WarmupProcessor (processor).

6.3. Methods

    resolve(Class), get(Class), register(...), shutdown() (facade).

    create(Object...), get(), wire(...), injectDeferred(...) (CompiledFactory).

    loadView(...), reloadFxml(...), reloadCss(...) (FxLoader).

6.4. Annotations

    @Singleton, @Prototype, @Component, @Factory, @Bean.

    @Inject, @Named, @Primary, @Lazy, @Value, @Provider.

    @PostConstruct, @PreDestroy.

    @Profile, @Conditional.

    @FxController (JavaFX).

6.5. String markers (processor → container)

    Collections: $$warmup:collection:<kind>:<declaredFqn>:<elementFqn>.

    Optional: $$warmup:optional:java.util.Optional:<elementFqn>.

    Typed @Value: $$warmup:value:<declaredFqn>:<elementFqn>:<expression>.

    Never change the format without updating both sides (processor and container).

7. Known P0 bugs (DO NOT reintroduce them!)

    Rule: every P0 bug has an associated P0 test. If a change breaks that test, it is a new P0 bug.
    P0 test location: warmup-core/src/test/java/io/github/yasmramos/warmup/core/integration/p0/.

7.1. Container (4 bugs)
```text
#       Bug     P0 test
7.1.1   register() does not invalidate ClassValue → "I registered a bean and it cannot find it"        bug1_register_afterFailedResolve_findsBean
7.1.2   Prototype with @Lazy does not inject deferred → instance with null    bug2_prototype_withLazyField_injectsDependency
7.1.3   resolve(Class) does not call onInit with deferred → @PostConstruct does not run      bug3_postConstruct_runsWhenResolvedByType
7.1.4   dependsOnInProgress global (not ThreadLocal) → false positive under concurrency    bug4_dependsOn_parallelResolve_noFalsePositive
```

7.2. WarmupProcessor (4 bugs)
```text
#       Bug     P0 test
7.2.1   Processor vs container discrepancy on @Value fields → injection into the wrong field    bug5_valueAndInjectFields_injectedInCorrectTargets
7.2.2   @Inject field + method → misaligned indices → injection into the wrong method  bug6_injectFieldAndMethod_bothInjectedCorrectly
7.2.3   findInjectableConstructor silently returns null → weird runtime error bug7_noConstructor_compileError
7.2.4   GeneratedFactoryRegistrar collision between modules → FilerException    bug8_register_findsBean
```

7.3. FxLoader (3 bugs)
```text
#       Bug     P0 test
7.3.1   loaded.get() without timeout → potential deadlock   testLoadView_fromNonFxThread_timesOutInsteadOfHanging
7.3.2   reloadController passes the key as a path → incorrect reload       testReloadController_preservesBundleAndClass
7.3.3   NPE in the watcher on stopFileWatching      testStopFileWatching_doesNotThrowNpe
```

7.4. WarmupApplication (1 bug)
```text
#       Bug     P0 test
7.4.1   registerBeans after build() (wrong order)   testConfigureCalledBeforeBuild
```

8. Design decisions already made (do not question them)
8.1. Warmup.Builder does NOT have a public jitCompiler()

    Decision: the JITCompiler override is package-private, not public.

    Reason: 99% of users do not need to change it. Auto-detection (GraalVM → NoOp) covers the case.

    Exception: if someone ever asks for it, add an SPI (JitCompilerProvider).

8.2. Warmup.register(String, Class, Supplier, Scope) is legacy

    Decision: keep it for compatibility, but do not promote it in docs.

    Reason: the modern API is @Singleton/@Inject + annotation processor.

    Future: move to @Internal in 0.2.0.

8.3. warmup-core does NOT depend on warmup-javafx

    Decision: integration is done by fully qualified name (@FxController is detected as a string).

    Reason: warmup-core must be usable in backend/CLI without JavaFX on the classpath.

8.4. ASM embedded in warmup-core (temporary)

    Current decision: AsmJITCompiler + ASM dependency in warmup-core.

    Future decision (0.3.0): split out warmup-asm for GraalVM native.

    Reason: GraalVM native-image analyzes ASM at build time even if you use NoOp at runtime.

    Action: do not add new ASM dependencies to warmup-core until the split.

8.5. Veld and Warmup are NOT merged

    Decision: Veld = static DI (backend/CLI), Warmup = dynamic DI (JavaFX).

    Reason: incompatible philosophies (static block vs dynamic Container).

    Action: port pieces of Veld (see §9), not the philosophy.

8.6. @Lookup, @Eager, @ConditionalOn*, compile-time profiles → 0.2.0

    Decision: do not port advanced Veld features until the core is stable.

    Reason: solidity first (P0 bugs + tests), then features.

    Action: if an agent sees an issue asking for this, label it 0.2.0 and do not implement it.

9. P0/P1/P2 features (what may be touched and what may not)
9.1. P0 (weeks 1-2) — yes, now
```text
Feature Module  Origin
Fix 4 Container bugs    core    Warmup
Fix 4 WarmupProcessor bugs      processor       Warmup
Fix 3 FxLoader bugs     javafx  Warmup
Fix 1 WarmupApplication bug     javafx  Warmup
DependencyGraph (cycle detection)       processor       Veld
requireDependency (fail-fast)   core    Veld
InjectionPoint + BeanDefinition refactor        core+processor  Veld
Accessor classes (private injection)    processor       Veld
Chunked initialization  processor       Veld
AutoCloseable detection core    Veld
```

9.2. P1 (weeks 3-4) — yes, after P0
```text
Feature Module  Origin
25 integration tests tests   Warmup
Refactor Container (extract ValueResolver, etc.)        core    Warmup
Refactor WarmupProcessor (extract BeanDiscovery, etc.)  processor       Warmup
Refactor FxLoader (extract FxHotReload, etc.)   javafx  Warmup
Freeze public API    core+javafx     Warmup
README that sells        docs    Warmup
javafx-taskapp example  examples        Warmup
Working GraalVM native        core    Warmup
warmup-javafx-test      new module      Warmup
```

9.3. P2 (0.2.0+) — no, not yet
```text
Feature Module  Origin
@Lookup core    Veld
@Eager  core    Veld
@ConditionalOn* core+processor  Veld
Compile-time profiles (Warmup<Profile>) processor       Veld
BeanState tracking      core    Veld
Extension SPI      new module      Veld
warmup-javafx-devtools  new module      Warmup
Bean hot reload (class reloading) javafx  Warmup
```

Rule: if an agent sees a P2 issue, label it 0.2.0 and do not implement it.
10. Forbidden anti-patterns
10.1. Do not mix Veld and Warmup

    ❌ Copy VeldSourceGenerator as-is into Warmup (it uses JavaPoet; Warmup uses ASM).

    ❌ Copy VeldNode as-is (Warmup uses BeanDefinition + InjectionPoint).

    ❌ Add a static { } block as DI in Warmup (Warmup is dynamic).

    ✅ Port pieces (DependencyGraph, InjectionPoint, accessor classes, chunking).

10.2. Do not break the public API

    ❌ Change CompiledFactory.create(Object...) (it is a @FunctionalInterface).

    ❌ Change Warmup.builder().build() (it is the main API).

    ❌ Remove BeanDefinition constructors (add new ones, do not remove).

    ✅ Add new fields/methods with defaults or overloads.

10.3. Do not add features before fixing bugs

    ❌ Implement @Lookup before fixing bug 7.1.1.

    ❌ Implement @ConditionalOn* before having P0 tests.

    ✅ P0 bugs > tests > refactor > P1 features > P2 features.

10.4. Do not refactor without tests

    ❌ Refactor Container before writing ContainerP0BugsTest.

    ❌ Refactor WarmupProcessor before having integration tests.

    ✅ Tests first (red), fix next (green), refactor last (refactor).

10.5. Do not publish without a README that sells

    ❌ 1.0.0 with a generic "DI Framework" README.

    ✅ 1.0.0 with a "Compile-time DI for JavaFX" README (clear positioning).

10.6. Do not use reflection in production

    ❌ Field.setAccessible(true) on the hot path (only in generated accessor classes).

    ❌ Class.forName on the hot path (only at startup).

    ❌ Creating beans through reflection: `createViaReflection` no longer exists.

    ✅ CompiledFactory generated with ASM for path A.

    ✅ JIT factory for beans without one: the JIT is the only dynamic creation path.

    ✅ Accessor classes for private injection (no reflection).

10.7. Do not ignore the processor's isolated classpath

    ❌ Load Container, Warmup, BeanDefinition from warmup-processor (breaks -processorpath).

    ✅ Use strings/markers ($$warmup:collection:...).

    ✅ Detect @FxController by fully qualified name (not by import).

10.8. Do not add unnecessary external dependencies

    ❌ Add Guava, Apache Commons, SLF4J, etc. to warmup-core.

    ❌ Add Spring, Micronaut, Quarkus as dependencies (only in warmup-benchmarks).

    ✅ ASM (necessary), JavaFX (only in warmup-javafx), JMH (only in warmup-benchmarks).

10.9. Do not use System.out / printStackTrace

    ❌ System.out.println("debug").

    ❌ e.printStackTrace().

    ✅ System.Logger (LOG.log(Level.ERROR, "msg", e)).

10.10. Do not create God Classes

    ❌ Container with >1500 lines (it is at 2727 after the ValueResolver extraction).

    ❌ WarmupProcessor with >1000 lines (it is already at 1976).

    ✅ Extract specialized classes (ValueResolver, BeanDiscovery, FxHotReload).

11. Tests: what to write and what NOT to write
11.1. P0 tests (mandatory before touching Container/Processor)

    Location: warmup-core/src/test/java/io/github/yasmramos/warmup/core/integration/p0/.

    Naming: bug<N>_<description>_<expectedResult>.

    Rule: each test must fail before the fix and pass after it.

    Coverage: the 12 P0 bugs (see §7).

11.2. Integration tests (mandatory before 1.0.0)

    Location: warmup-core/src/test/java/io/github/yasmramos/warmup/core/integration/.

    Coverage: integration tests in `integration/` (see §14).

    Annotations: use @Singleton, @Inject, @Value, @Lazy, @Named, @Primary, @Order, @DependsOn, @Profile, @Conditional, @EventListener.

    JavaFX: FxLoaderTest + WarmupApplicationTest in warmup-javafx/src/test/....

11.3. Unit tests (optional, but recommended)

    Location: warmup-core/src/test/java/io/github/yasmramos/warmup/core/unit/.

    Coverage: DependencyGraph, InjectionPoint, BeanDefinition, ContainerConfig, PropertyResolver.

    Rule: fast (<1s per test), no JavaFX, no IO.

11.4. Tests NOT to write

    ❌ Tests that depend on hash order (HashMap.keySet()).

    ❌ Tests that depend on time (Thread.sleep).

    ❌ Tests that depend on the environment (network, global filesystem).

    ❌ Tests that do not fail if the bug is reintroduced.

    ❌ Tests with @Disabled (if they will not be fixed, delete them).

11.5. Test style rules

    Naming: methodName_condition_expectedResult (e.g., register_afterFailedResolve_findsBean).

    Arrange-Act-Assert: separate with blank lines + optional comments.

    @DisplayName: optional, in English, descriptive.

    @BeforeEach: Warmup.builder().registerShutdownHook(false).build().

    @AfterEach: warmup.shutdown().

    AssertJ: preferred (assertThat(x).isEqualTo(y)), but JUnit assertEquals is acceptable.

12. Useful commands
12.1. Build
```bash
mvn clean install                      # full build with tests
mvn clean install -DskipTests          # build without tests
mvn clean install -Pstrict             # build with warnings as errors
mvn -pl warmup-core test               # test a single module
mvn -pl warmup-core -am test           # test with dependencies
```

12.2. Tests
```bash
mvn test                                                    # all tests
mvn -pl warmup-core test -Dtest=ContainerP0BugsTest         # a specific test
mvn -pl warmup-core test -Dtest='ContainerP0BugsTest#bug1_*' # a single method
mvn -pl warmup-javafx test -Dtest=FxLoaderTest              # JavaFX tests
```

12.3. Benchmarks
```bash
cd warmup-benchmarks
mvn clean package
java -jar target/benchmarks.jar
java -jar target/benchmarks.jar '.*ResolutionBenchmark.*'
```

12.4. Processor debug
```bash
mvn -pl warmup-processor compile -X                              # verbose, see processor rounds
mvn -pl warmup-processor compile -Dmaven.compiler.debug=true     # debug info
```

12.5. Native-image (when ready)
```bash
native-image -cp target/warmup-core-1.0.0-SNAPSHOT.jar \
             -H:Name=myapp \
             -H:+ReportExceptionStackTraces \
             --no-fallback
```

12.6. Git
```bash
git checkout main
git pull origin main
git checkout -b feature/container-fix-classvalue-invalidation
# ... changes ...
git add .
git commit -m "fix(core): invalidate ClassValue when register() is called post-startup"
git push origin feature/container-fix-classvalue-invalidation
# ... PR to main ...
```

13. References
13.1. Projects by the same author

    Veld (yasmramos/veld): static DI, JavaPoet, source generation. Source of pieces for Warmup.

        DependencyGraph (cycle detection) — port.

        InjectionPoint + Dependency (rich model) — port.

        VeldSourceGenerator.generateAccessorClass() — port.

        VeldSourceGenerator (chunked init) — adapt.

        ConditionAnalyzer + BeanExistenceGraph — 0.2.0.

        VeldNode + BeanState — 0.2.0.

13.2. Reference projects (inspiration, do not copy)

    Avaje Inject (avaje/avaje-inject): compile-time DI, source generation. Direct competitor.

    Micronaut (micronaut-projects/micronaut-core): compile-time DI, AST, GraalVM. Quality reference.

    Dagger (google/dagger): compile-time DI, JavaPoet. API reference.

    Spring Boot (spring-projects/spring-boot): runtime DI, DevTools. Product reference.

    Quarkus (quarkusio/quarkus): compile-time DI, GraalVM, DevMode. Hot-reload reference.

13.3. Internal documentation

    README.md — positioning, quick start, features.

    ROADMAP.md — 1.0.0 gates, 1.1 candidates, and what is deliberately not built.

    CHANGELOG.md — changes per version (Keep a Changelog).

    CONTRIBUTING.md — how to contribute (pending).

    docs/ — detailed documentation (pending).

    DECISIONS.md — design decisions (pending).

14. Current status and next steps

    Status: Warmup is at 1.0.0-SNAPSHOT on `main`.

    Completed:
    - Phase 1: 12 P0 bugs with regression tests in `integration/p0/`.
    - Phase 2: DependencyGraph, requireDependency, InjectionPoint, accessor classes, chunked init and AutoCloseable.
    - Build/CI: JDK 21 (release 21) and V17 generated bytecode.

    Next steps:
    - Reconcile README and docs with the JavaFX-first positioning.
    - Refactor Container, WarmupProcessor and FxLoader (god classes) with tests.
    - Working GraalVM native-image and javafx-taskapp example.
    - Freeze the public API and prepare 1.0.0.

15. What to do if something is not here

    If it is a new bug:

        Label it P0 if critical (breaks functionality), P1 if important, P2 if cosmetic.

        Add it to §7 (with an associated test) and fix it.

    If it is a new feature:

        Check §9 (P0/P1/P2). If it is not there, ask the human before implementing.

        If approved, add it to §9 and ROADMAP.md.

    If it is a public API change:

        Check §10.2. If it breaks compatibility, ask the human.

        If approved, document it in CHANGELOG.md with BREAKING CHANGE:.

    If it is a module change:

        Check §4.2. If it breaks dependencies, ask the human.

        If approved, update §4.2 and the pom.xml files.

    If it is a design decision:

        Check §8. If it is not there, ask the human and add it to DECISIONS.md + §8.

    If you do not know what to do:

        Stop and ask. It is better to ask than to break.

Last updated: 2026-12-07 (update when the plan changes).
