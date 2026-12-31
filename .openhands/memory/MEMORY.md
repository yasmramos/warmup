# Warmup (yasmramos/warmup) — project memory

Compile-time + dynamic DI for JavaFX. Maven multi-module: `warmup-core`,
`warmup-processor`, `warmup-javafx`, `warmup-javafx-demo`, `warmup-benchmarks`.
Agent rules live in `AGENT.md` (English-only commits/docs, Conventional Commits,
Javadoc on public API, no new deps in core).

## Build & test in this sandbox
- JDK/Maven are not preinstalled: `apt-get install -y openjdk-21-jdk-headless maven xvfb libgtk-3-0 libxtst6 libgl1`.
- JavaFX tests need a display: `xvfb-run -a mvn -B -pl warmup-javafx -am test`.
  Full gate (CI parity): `xvfb-run -a mvn -B verify` (~3-4 min, includes jacoco
  per-bundle coverage gate).
- TestFX (`ApplicationTest`) runs each test method on a **non-FX** thread:
  `Platform.isFxApplicationThread()` is false there. Touch nodes with
  `interact(...)` or `Platform.runLater` + `CountDownLatch`.
- `gh` is authenticated as the repo owner, so issues/PRs can be created directly.

## JavaFX module facts worth remembering
- JavaFX caches parsed stylesheets **per URL**: re-adding the same URL keeps old
  rules. Reload must apply a versioned URL (`?warmupReload=N`); only `file:` URLs
  can be versioned, a query breaks `jar:` resource names.
- `FxLoader` tracks scenes (`registerScene`) and, separately, roots that received
  `@FxController(css = ...)` stylesheets — both must be refreshed on CSS reload.
- View scope is active only during `FXMLLoader.load()`; window scope is bound to
  `WINDOW_HIDDEN` in `WindowScopeHandler.scopeFor`, so hiding any loaded window
  destroys its window-scoped beans.
- Root replacers must run on the FX thread; `notifyRootReplacers` dispatches and
  awaits, bounded by `fxDispatchTimeoutSeconds`.
- `FxLoader` is ~1300 lines (god class); issue #108 tracks splitting it into
  `FxViewLoader` / `FxStylesheetManager` / `FxHotReloadManager`.
- Open contributor issues (2026-12-30): #105 (watcher e2e test), #107 (demo window
  scope), #108 (split `FxLoader`), #109 (view-scope lifetime), #110
  (`unregisterScope`), #117 (flaky `UiScopesTest`). #103/#104/#106 were closed by
  contributors (PRs #113/#114/#112).
- `develop` is **retired**: merged into `main` (PR #115) and deleted. Default and
  only long-lived branch is `main`; AGENT.md was updated in PR #116.
- CI flake #117 (fixed in PR #118): `Container.reload()` dropped every cached
  factory, so a supplier-registered bean (`Warmup.register(name, type, supplier,
  scope)` — the `@FxController` path) got a JIT factory built from the empty
  dependency list and `new ViewScopeController()` failed with `NoSuchMethodError`.
  `reload()` now keeps factories it cannot recompile, `publishWarmupResult()` never
  overrides a compile-time factory, `AsmJITCompiler.compile()` returns null when no
  constructor matches the dependency list, and the reflection fallback infers the
  single declared constructor. CI: `benchmarks.yml` no longer runs on PRs (it only
  queued ~45 min); workflows target `main` only.
- Contributor workflow: the `in progress` label is the reservation mechanism
  (claim = comment + maintainer adds label/assignee). Documented in CONTRIBUTING.md
  (PR #116). Assignment silently fails for users without commits in the repo.

## Recent history
- PR #111 (2026-12-28, merge 059abac): CSS hot-reload fixed with versioned `file:`
  URLs + root tracking; window scope destroyed on `WINDOW_HIDDEN`;
  `WarmupApplication` cleans up on failed `init()`; watcher debounce per path.
  Branch `fix/javafx-css-hot-reload` was merged (merge commit, not squash).
- PR #116 (2026-12-30): CONTRIBUTING.md (claim protocol, branches, commits, build,
  PR rules), AGENT.md branch strategy -> `main`, README doc link.
- Issue #117 (2026-12-30): flaky `UiScopesTest` on CI, evidence + hypothesis.

## Sandbox notes
- Fresh containers have **no JDK/Maven/xvfb**: `sudo apt-get install -y
  openjdk-21-jdk-headless maven xvfb libgtk-3-0 libxtst6 libgl1` (~3 min).
  Run JavaFX tests with `xvfb-run -a mvn -B clean verify` (78 tests, ~3 min).
- The shallow clone carried a stale `develop` fetch refspec, so `git fetch` failed
  with "couldn't find remote ref refs/heads/develop"; fix:
  `git config remote.origin.fetch "+refs/heads/*:refs/remotes/origin/*"`.
- Export `GH_TOKEN` before `gh` commands in a fresh shell.
- PR #118 (2026-12-30): the fix above + workflow triggers. `Container.reload()`
  semantics: evicts instances always, recompiles only JIT factories.
- PR #118 second commit (2026-12-31): reflective bean creation removed. `createViaReflection`
  is gone; `compileFactoryOnDemand` compiles (and infers the single ctor when the definition
  has no metadata, storing it in `ResolvedBeanDefinition#getInferredConstructorTypes`) or
  throws `IllegalStateException("...no factory could be compiled...")`. `NoOpJITCompiler`
  (GraalVM) therefore fails fast. Remaining reflective invocation: `AccessorSupport` fallback,
  field/setter injection, `@PostConstruct`/`@PreDestroy`/`@EventListener`, `@Conditional`.
  JMH baseline: factory 1.47 ns vs `new` 1.29 ns, singleton resolve 8.4 ns, prototype+1 dep 25 ns
  — the container overhead, not the bytecode, is the optimization target.
- Perf round (PR #120, merged 2026-12-31): JMH `ResolutionBenchmark` before/after with `git stash`
  between runs (controls `javaDirectInstantiation` 1.27 and `warmupCompiledFactoryCreate` 1.46 did
  not move, so the deltas are real): `warmupSingletonResolve` 8.67 -> 3.96 ns (-54%),
  `warmupPrototypeResolveWithOneDependency` 24.9 -> 20.2 ns (-19%). What worked: cached-singleton
  branch before the pending-warmup check, precomputed `isSingleton`/`hasDeferredDependencies`/
  `hasOnInit` on `ResolvedBeanDefinition`, `resolveNonDeferredDependencies` taking the resolved
  definition instead of a registry lookup by name, and collapsing two identical `isWired()` branches.
  Remaining cost: the prototype benchmark depends on another *prototype*, so the dependency must be
  recreated per call by design; `resolve(name)` still pays a map lookup.
- Workflow trap in this repo: the maintainer merges PRs within minutes of CI going green. Always
  `gh pr view <n> --json state` BEFORE pushing a follow-up commit - twice a commit landed on an
  already-merged branch and had to be re-cut onto a fresh branch from `origin/main`.
- Resolution ladder measured 2026-12-31 (PR #121, docs): `javaDirectInstantiation` 1.26 ns,
  `warmupCompiledFactoryCreate` 1.46, `resolveByIndex` 1.69, `handle().get()` 2.13,
  `resolve(Class)` 3.99, prototype+1 dep 20.18. The 2.3 ns gap between resolveByIndex and
  resolve(Class) is exactly the `ClassValue` lookup, so the type path is at its floor. `Warmup`
  has NO public `resolve(String)`: name resolution is container-internal only.
- View load cost (PR #122, 2026-12-31): a bean resolve is 4 ns, an FXML view load is 4.5 ms -
  four orders of magnitude, so container micro-optimization is invisible next to one view load.
  `FxLoadProfile` (opt-in: name matches no Surefire default include, run with
  `xvfb-run -a mvn -pl warmup-javafx test -Dtest=FxLoadProfile`) measures on the FX thread:
  `new FXMLLoader(url)` 0.85 us, 5-node view 193 us, 60-node form 4.5-5.0 ms. `FxLoader.loadView`
  is within noise of a raw `FXMLLoader`, so the DI layer costs nothing; the time is parsing plus
  heavy control construction (7 TextFields + TextArea + ComboBox), and it grows faster than the
  node count (12x nodes = 26x time).
- Phase 2 (no reflection) progress, 2026-12-31: PR #123 (merged) `InjectionPlan` resolves @Inject
  fields/setters once per type into `VarHandle`/`MethodHandle` (ClassValue cache) with `Field.set`
  fallback for primitive unwrapping and closed modules; PR #124 `eventListenerHandle` resolves
  `@EventListener` methods at registration instead of `setAccessible`+`invoke` per event. Remaining:
  `AccessorSupport` (processor-generated accessors, needs the processor changed in the same commit),
  `@Conditional` `newInstance`, `@Order`/`@DependsOn` `getAnnotation` (cached), GraalVM `inImageCode`
  probe. Key rule discovered: `VarHandle` only widens, `Field.set` also unwraps/narrows, so any
  handle-based injection needs an exact-type guard plus a reflective fallback.
- Phase 2 finished, 2026-12-31: reflective invocation is gone from the framework's own paths.
  Merged #123 (InjectionPlan) and #124 (event listener handles). Open at the time of writing:
  #125 (generated accessors hold VarHandle/MethodHandle; `AccessorSupport.varHandle(type,name,fieldType)`
  + `methodHandle(...)` called from `<clinit>`, generator emits the field type via `pushClassLiteral`)
  and #126 (`@Conditional` via `findConstructor`, GraalVM probe via `unreflect`, javafx
  `ScopedBeanStore` @PreDestroy via `PreDestroyInvoker` record). What legitimately remains:
  `@Order`/`@DependsOn` annotation reads (cached), the `AccessorSupport` Field/Method overloads
  (public API for old generated accessors), the closed-module/primitive fallbacks, and
  `Class.forName` for `@Conditional` + GraalVM probe.
- GraalVM native verified 2026-12-31 (PR #127): new `warmup-examples` module (2 beans + main),
  `native` profile with native-maven-plugin 0.10.1 and `<fallback>false</fallback>`, `native` CI job
  (graalvm/setup-graalvm + `zlib1g-dev`, else the link fails with `cannot find -lz`). Measured:
  build 41 s, image 16.8 MB, **6 ms startup vs 120 ms on the JVM**, and **zero** reflect/resource
  config. Compile-time beans and supplier-registered beans work; `registerDynamic` without a supplier
  fails with "no factory could be compiled for it ... must be visible to the annotation processor".
  `docs/graalvm-native.md` was rewritten (it claimed a reflection fallback that #119 removed) and the
  README section fixed. JavaFX-on-native is explicitly not covered -> issue #129; compile-time
  `@Conditional` metadata -> issue #128.
- Sandbox: GraalVM CE is not installed; `/tmp/graalvm-community-openjdk-21.0.2+13.1` (downloaded from
  the `jdk-21.0.2` release asset; the `jdk-21.0.5` tag 404s) plus `sudo apt-get install zlib1g-dev`.
- Branch hygiene bite: #126 was branched before #124/#125 merged, so its `Container.java` edit
  conflicted and it sat CONFLICTING with green CI. Rebase onto `origin/main` fixed it; the same
  mistake put #126's commits inside #127, which needed `git rebase --onto origin/main <base>`.

