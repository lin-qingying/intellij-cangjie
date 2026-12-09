# CangJie host-plugin architecture

`intellij-ide/` is an independently built IntelliJ Platform host plugin. Its module graph is defined by [`settings.gradle.kts`](../settings.gradle.kts); the Gradle root project is the sole plugin entry. Descriptor and product integration test sources remain under `product/idea-plugin/` and are added to the root source sets.

## Layers

| Layer | Modules | Responsibility |
| --- | --- | --- |
| Product | `:` | Plugin metadata, XML aggregation, packaging, and Marketplace distribution |
| Foundation | `:modules:foundation`, `:modules:ide:ux` | Shared host-plugin services, notifications, and presentation support |
| Project and toolchain | `:modules:domain:*`, `:modules:ide:project` | Toolchain discovery, project model, package management, workspace integration, and telemetry |
| IDE integration | `:modules:ide:base`, `:modules:ide:run`, `:modules:ide:lsp`, `:modules:ide:debugger-*`, `:modules:ide:macro` | IntelliJ extension wiring, editor integration, run/debug, LSP client, and macro-facing UI |
| Test support | `:modules:test-support` | Shared host-plugin test utilities |

## Upstream boundary

The root Cangjie repository is included as a composite build. Ordinary checkouts default to the adjacent parent directory (`..`). Worktrees can select an upstream checkout with `-Pcangjie.upstream.root=<path>` or `CANGJIE_UPSTREAM_ROOT`; the Gradle property takes precedence, and relative paths are resolved against this host checkout. Settings fail early if the selected directory has no `settings.gradle.kts`. The local Maven repository follows the same upstream root (`build/repo`). No developer-machine path is embedded in the build.

Its `:prepare:ide-plugin-dependencies-module:*` projects substitute the frontend artifacts used by the host plugin: common, PSI, code insight, CFIR, and Analysis API dependencies.

### Completion capability: no upstream-change exception

Native CangJie completion is consumed like the other code-insight capabilities: `:modules:ide:base` includes the upstream descriptor `META-INF/code-insight/cangjie-code-insight-completion.xml`, the root plugin declares the artifact as `runtimeOnly`, and the settings substitution resolves it to the `-module` project in source mode. The contributor itself is registered **by the upstream descriptor**, not by this repository.

### Default completion path and kill switch

The native pipeline is **the default** completion path in every shipped host. The independent disable path is the LSP descriptor
flag `useLegacyCompletion` (default `false`): the two paths never mix, and `LspCompletionNewVsLegacyTest` pins that
(the new candidate set must be a superset of the legacy one, and every default-path candidate must carry the pipeline marker).

Flipping a *default* (for example making SMART completion native everywhere) is gated on the upstream acceptance items
(14.1–14.5 of `align-cangjie-completion-with-kotlin-k2`); until those pass, this repository keeps the defaults as they are
and documents that fact rather than changing behaviour on a stage boundary.

**There is no "upstream extension-point exception" to register.** The upstream `PluginStructureProvider.allowedExtensionPointNames` whitelist governs the headless LSP loader only (`:lsp`), which in the chosen design (branch B, recorded in the upstream `implementation-log.md`) drives the completion pipeline directly and registers no `completion.contributor`. The IDE host loads plugin descriptors through the regular platform mechanism and therefore needs no whitelist entry. Registering an entry here would document a change that does not exist.


The host plugin consumes those capabilities. It must not reintroduce local implementations of the parser, PSI, CFIR, type inference, Analysis API, stubs, decompilation, light declarations, or macro executor. IntelliJ extension declarations may wire upstream capabilities into the product, but do not change their ownership.

## Build boundary

The settings build requires `GITHUB_PACKAGES_USERNAME` and `GITHUB_PACKAGES_TOKEN` through Gradle properties or environment variables. It resolves the composite build first and also configures the local main-repository Maven output, Maven Local, JetBrains repositories, and GitHub Packages.

```powershell
# Run from intellij-ide/
.\gradlew.bat buildPlugin
.\gradlew.bat runIde
.\gradlew.bat test
```

`platformVersion=261` is the current IntelliJ Platform baseline. See [the project structure](../PROJECT_STRUCTURE.md) for the target configuration and [the responsibility matrix](host-upstream-responsibility-matrix.md) for ownership rules.
