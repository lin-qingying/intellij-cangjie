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

The host plugin is an independent repository and resolves Cangjie dependencies only from the published GitHub Packages Maven repository. It does not include a neighboring Cangjie checkout, `build/repo`, or Maven Local. The development coordinate is `dev-SNAPSHOT`, configured once through the version catalog; Gradle rechecks changing modules on each build.

The host consumes the published IDE facades for common, PSI, code insight, CFIR, Analysis API, and macro protocol/execution. These facades are versioned and published by the main repository, so an upstream API change reaches this build only after the publication workflow succeeds.

### Completion capability: no upstream-change exception

Native CangJie completion is consumed like the other code-insight capabilities: `:modules:ide:base` includes the published code-insight descriptor `META-INF/code-insight/cangjie-code-insight-completion.xml`, and the root plugin declares the artifact as `runtimeOnly`. The contributor itself is registered **by the upstream descriptor**, not by this repository.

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

The settings build requires `GITHUB_PACKAGES_USERNAME` and `GITHUB_PACKAGES_TOKEN` through Gradle properties or environment variables. It resolves Cangjie artifacts from GitHub Packages and the platform/tool dependencies from their configured repositories.

```powershell
# Run from intellij-ide/
.\gradlew.bat buildPlugin
.\gradlew.bat runIde
.\gradlew.bat test
```

`platformVersion=261` is the current IntelliJ Platform baseline. See [the project structure](../PROJECT_STRUCTURE.md) for the target configuration and [the responsibility matrix](host-upstream-responsibility-matrix.md) for ownership rules.
