# Public API

Warmup 1.0.0 freezes its public API. This page says what is frozen, what is
not, and how the freeze is enforced.

## Three tiers

| Tier | Marker | Promise |
|---|---|---|
| **Public API** | none | binary compatible for the whole 1.x line. Removals and signature changes wait for 2.0. |
| **Internal** | `@Internal` | may change or disappear in any release, including a patch. |
| **Experimental** | `@Experimental` | may change in any release; promoted or removed once it settles. |

A type is **public API** when at least one of these is true:

1. It is reachable from `Warmup` — you can name it in a call without touching
   anything else (`Warmup.resolve`, `Warmup.register`, `Warmup.getMetrics`).
2. Users **implement** it: `Condition`, `ScopeHandler`, `PropertySource`,
   `Ordered`, `InitCallback`, `DestroyCallback`, `CompiledFactory`,
   `ApplicationEventPublisher`.
3. **Generated code** references it: the annotations, `CompiledFactory`,
   `FactoryRegistrar`, `AccessorSupport`. A jar compiled by an older processor
   must keep running against a newer runtime, so these cannot move.
4. It is an annotation users put on their own code.

Everything else is `@Internal`:

```
io.github.yasmramos.warmup.asm.AsmJITCompiler
io.github.yasmramos.warmup.asm.loader.WarmupClassLoader
io.github.yasmramos.warmup.core.graph.DependencyGraph
io.github.yasmramos.warmup.core.jit.JITCompiler
io.github.yasmramos.warmup.core.jit.NoOpJITCompiler
io.github.yasmramos.warmup.core.jit.CompilationException
io.github.yasmramos.warmup.core.registry.BeanRegistry
io.github.yasmramos.warmup.core.registry.BeanRegistryImpl
io.github.yasmramos.warmup.core.registry.ResolvedBeanDefinition
io.github.yasmramos.warmup.logging.LoggingSetup
io.github.yasmramos.warmup.logging.SLF4JStyleFormatter
```

`Container`'s constructor that takes a `JITCompiler` is `@Internal` too, which is
why it does not appear in the snapshot: it is reachable, but only to swap the
engine, which is not a user concern.

## How the freeze is enforced

`PublicApiSurfaceTest` in `warmup-core` and `warmup-javafx` renders every public
type, constructor, method and field of its module into sorted lines, and
compares the result with a checked-in snapshot:

```
warmup-core/src/test/resources/api/warmup-core.api
warmup-javafx/src/test/resources/api/warmup-javafx.api
```

The comparison is exact. Adding a public method, removing one, changing a
parameter type or dropping `public` all fail the build with a message naming the
member:

```
The public API changed.

Added (check that each one is intended):
M io.github.yasmramos.warmup.core.Warmup#accidentalApiAddition() java.lang.String public

Removed (this breaks clients):
...
```

`@Internal` types and members are skipped, so the engine stays free to move.

### Intended changes

```bash
mvn -pl warmup-core test -Dtest=PublicApiSurfaceTest -Dwarmup.api.update=true
mvn -pl warmup-javafx test -Dtest=PublicApiSurfaceTest -Dwarmup.api.update=true
```

Commit the regenerated file **with** the code change. The snapshot diff is the
API change, which is what a reviewer reads: a new method is a feature, a removed
one is a breaking change, and the two should never arrive in the same commit
without a `BREAKING CHANGE:` footer.

## What is not covered

- **`warmup-processor`** — an annotation processor, not a runtime dependency.
  Its only contract is the annotations and the generated-code types above, and
  those live in `warmup-core`.
- **`warmup-benchmarks`**, **`warmup-examples`**, **`warmup-javafx-demo`** — not
  published as libraries.

## Adding API: checklist

1. Is it reachable from `Warmup`, implemented by users, or referenced by
   generated code? If not, mark it `@Internal` instead of publishing it.
2. Prefer adding a method to removing one. If a signature must change, add the
   new one and deprecate the old with `@Deprecated(since = "1.x", forRemoval = true)`.
3. Regenerate the snapshot and check the diff is only what you intended.
4. Note the addition in `CHANGELOG.md`.
