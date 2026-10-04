# CangJie host-plugin architecture

`intellij-ide/` is an independently built IntelliJ Platform host plugin. Its module graph is defined by [`settings.gradle.kts`](../settings.gradle.kts); the product assembly entry is `:product:idea-plugin`.

## Layers

| Layer | Modules | Responsibility |
| --- | --- | --- |
| Product | `:product:idea-plugin` | Plugin metadata, XML aggregation, packaging, and Marketplace distribution |
| Foundation | `:modules:foundation`, `:modules:ide:ux` | Shared host-plugin services, notifications, and presentation support |
| Project and toolchain | `:modules:domain:*`, `:modules:ide:project` | Toolchain discovery, project model, package management, workspace integration, and telemetry |
| IDE integration | `:modules:ide:base`, `:modules:ide:run`, `:modules:ide:lsp`, `:modules:ide:debugger-*`, `:modules:ide:macro` | IntelliJ extension wiring, editor integration, run/debug, LSP client, and macro-facing UI |
| Test support | `:modules:test-support` | Shared host-plugin test utilities |

## Upstream boundary

The root Cangjie repository is included as a composite build. Ordinary checkouts default to the adjacent parent directory (`..`). Worktrees can select an upstream checkout with `-Pcangjie.upstream.root=<path>` or `CANGJIE_UPSTREAM_ROOT`; the Gradle property takes precedence, and relative paths are resolved against this host checkout. Settings fail early if the selected directory has no `settings.gradle.kts`. The local Maven repository follows the same upstream root (`build/repo`). No developer-machine path is embedded in the build.

Its `:prepare:ide-plugin-dependencies-module:*` projects substitute the frontend artifacts used by the host plugin: common, PSI, code insight, CFIR, and Analysis API dependencies.

The host plugin consumes those capabilities. It must not reintroduce local implementations of the parser, PSI, CFIR, type inference, Analysis API, stubs, decompilation, light declarations, or macro executor. IntelliJ extension declarations may wire upstream capabilities into the product, but do not change their ownership.

## Build boundary

The settings build requires `GITHUB_PACKAGES_USERNAME` and `GITHUB_PACKAGES_TOKEN` through Gradle properties or environment variables. It resolves the composite build first and also configures the local main-repository Maven output, Maven Local, JetBrains repositories, and GitHub Packages.

```powershell
# Run from intellij-ide/
.\gradlew.bat :product:idea-plugin:buildPlugin
.\gradlew.bat :product:idea-plugin:runIde
.\gradlew.bat test
```

`platformVersion=253` is the default IntelliJ Platform baseline. See [the project structure](../PROJECT_STRUCTURE.md) for all included modules and [the responsibility matrix](host-upstream-responsibility-matrix.md) for ownership rules.
