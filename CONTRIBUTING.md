# Contributing to Warmup

Warmup is compile-time DI for JavaFX. [`AGENT.md`](AGENT.md) is the source of
truth for architecture, code rules, tests and the P0/P1/P2 plan: read it before a
non-trivial change. This guide covers the contribution workflow.

Everything that is committed or published is written in English: code,
identifiers, comments, Javadoc, commit messages, branch names, pull request
titles and descriptions, documentation and tests.

## Claiming an issue

Issues are reserved, not raced. An issue is taken only when it carries the
`in progress` label (and, when GitHub allows it, an assignee); until then
somebody else may be working on it without saying so.

1. Comment on the issue with "I'd like to work on this" and a one-line plan.
2. Wait for a maintainer to reply. When the claim is accepted the issue gets the
   `in progress` label and an assignee.
3. Do not open a pull request before the claim is accepted: if two contributors
   solve the same issue, one of the two pull requests has to be thrown away.
4. If an issue already carries `in progress`, pick another one from the
   `good first issue` list.
5. If you cannot continue, say so in the issue so the label can be removed and
   somebody else can take it.
6. Link the pull request to the claimed issue with `Closes #<number>` and keep it
   limited to what the issue asks.

Typo fixes and one-line documentation corrections do not need a claim: open the
pull request directly.

## Branches

Cut every branch from `main` (`develop` was merged into `main` and deleted):

| Prefix | Use | Example |
| --- | --- | --- |
| `feature/<scope>-<short-desc>` | new feature | `feature/javafx-view-scope-lifetime` |
| `fix/<scope>-<short-desc>` | bug fix | `fix/javafx-css-hot-reload` |
| `refactor/<scope>-<short-desc>` | behaviour-preserving change | `refactor/javafx-split-fxloader` |
| `docs/<short-desc>` | documentation | `docs/scopes-and-lifecycle` |
| `test/<short-desc>` | tests only | `test/javafx-watcher` |

## Commits

Conventional Commits, imperative subject of at most 72 characters:

```text
fix(core): invalidate ClassValue when register() is called post-startup
docs(javafx): document CSS hot-reload
refactor(javafx): extract FxStylesheetManager from FxLoader
```

Scopes: `core`, `processor`, `javafx`, `examples`, `test`, `docs`, `ci`, `build`,
`deps`, `release`; otherwise the module name (`asm`, `spi`, `native`).

The body explains **why**, not what, and is wrapped at 100 characters.

## Build and test

```bash
mvn -B verify                                            # full build with tests
mvn -B -pl warmup-core test                              # one module
mvn -B -pl warmup-core test -Dtest=ContainerP0BugsTest    # one test class
xvfb-run -a mvn -B -pl warmup-javafx -am test             # JavaFX tests need a display
```

JavaFX tests start a toolkit, so they need a display server; on a headless
machine wrap the build in `xvfb-run`, as the CI workflow does.

## Pull requests

- One pull request per issue, limited to what the issue asks.
- Javadoc on every new `public` or `protected` class or method.
- No new dependencies in `warmup-core` (`AGENT.md` §10.8).
- Do not reintroduce the P0 bugs listed in `AGENT.md` §7; their regression tests
  live in `warmup-core/src/test/java/io/github/yasmramos/warmup/core/integration/p0/`.
- The description follows the template in `AGENT.md` §2.3 (What / Why / How to
  test / Checklist).

## Questions

Open an issue with the `question` label.
