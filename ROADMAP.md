# Roadmap

Warmup is compile-time DI for JavaFX. This file says what 1.0.0 still needs, what
comes after it, and what is deliberately not being built.

`AGENT.md` holds the engineering rules and the P0/P1/P2 classification; this file
turns that into dates and order. When the two disagree, `AGENT.md` wins and this
file is wrong — open a PR.

The rule that decides order everywhere: **bugs before tests, tests before
refactors, refactors before features.** A new feature needs an issue and a
maintainer reply before anyone writes code (`AGENT.md` §15).

## Where 1.0.0 stands

Done and merged:

| Area | State |
|---|---|
| P0 bugs (12) with regression tests in `integration/p0/` | done |
| `DependencyGraph`, `requireDependency`, `InjectionPoint`, accessor classes, chunked init, `AutoCloseable` | done |
| Reflective invocation removed from the hot path (`VarHandle`/`MethodHandle`) | done |
| Reflection fallback removed: no factory and no supplier is now a clear error | done |
| GraalVM native image, no reflection configuration, built and run in CI | done |
| Public API frozen with a snapshot guard (`docs/public-api.md`) | done |
| `warmup-examples` hello-world | done |

## 1.0.0 — what is left

These are release gates, not features. Nothing new gets added before they close.

| Gate | Why it blocks 1.0.0 |
|---|---|
| **README sells the product** | It still reads like a generic DI framework in places. 1.0.0 ships with a README that says "compile-time DI for JavaFX" in the first line (`AGENT.md` §10.5). |
| **God classes split** | `Container` is 2933 lines, `WarmupProcessor` 1976, `FxLoader` 1415 and carries hot reload too. The API is frozen, the internals are not: this is the last moment it is cheap. |
| **`warmup-javafx-test` module** | JavaFX-specific tests have no home; `FxLoader` and `WarmupApplication` coverage lives in the main module today. |
| **GraalVM documented for users** | Done for core (`docs/graalvm-native.md`); the JavaFX question is open in #129 and must stay documented as open, not implied. |
| **CHANGELOG** | Written; kept current per release from here on. |

## 1.1 — next

Ordered by value, not by size. Each one is an issue; claim it before starting.

| Item | Issue |
|---|---|
| Remove the dead `annotations.ConditionContext` / `annotations.config.PropertyResolver` pair before the API freeze makes removal expensive | [#131](https://github.com/yasmramos/warmup/issues/131) |
| `@Conditional` from compile-time metadata instead of `Class.forName` | [#128](https://github.com/yasmramos/warmup/issues/128) |
| Resolve view-scoped beans for the lifetime of a view | [#109](https://github.com/yasmramos/warmup/issues/109) |
| Unregister custom scope handlers | [#110](https://github.com/yasmramos/warmup/issues/110) |
| Split `FxLoader` into focused collaborators | [#108](https://github.com/yasmramos/warmup/issues/108) |
| End-to-end coverage for the FXML/CSS file watcher | [#105](https://github.com/yasmramos/warmup/issues/105) |
| Document the `VIEW` and `WINDOW` UI scopes | [#104](https://github.com/yasmramos/warmup/issues/104) |
| Second window in the demo to show `@WindowScoped` | [#107](https://github.com/yasmramos/warmup/issues/107) |
| JavaFX in a native image (Gluon Substrate): working recipe or documented blocker | [#129](https://github.com/yasmramos/warmup/issues/129) |

## Not now

Listed so nobody starts them by accident. These need a maintainer decision first,
because each one changes what Warmup is:

- `@Lookup`, `@Eager`, `@ConditionalOn*`, compile-time profiles (`Warmup<Profile>`).
- Bean state tracking, extension SPI, `warmup-javafx-devtools`.
- Bean hot reload (class redefinition).
- Merging with Veld. Veld is static DI, Warmup is dynamic; only pieces are ported.

## How to propose a change here

1. Open an issue describing the problem, not the solution.
2. A maintainer labels it `P0`/`P1`/`P2` and, if accepted, places it in the right
   section of this file.
3. Work starts only after the issue carries `in progress`
   (`CONTRIBUTING.md`).
