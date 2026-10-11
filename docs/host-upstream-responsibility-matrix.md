# Host / upstream responsibility matrix

The IntelliJ host plugin and the main Cangjie repository are separate builds. The host may integrate upstream APIs and services, but ownership remains with the module that implements the behavior.

| Area | IntelliJ host plugin | Main Cangjie repository |
| --- | --- | --- |
| Product metadata, XML wiring, packaging | Owns | Provides dependencies only |
| IntelliJ actions, tool windows, project views, notifications | Owns | No host UI implementation |
| Toolchain, project and package-manager integration | Owns | No host project integration |
| Run configurations, debugger adapters, LSP client | Owns | May provide language-service contracts or server infrastructure |
| Language registration and editor integration | Owns the IntelliJ integration | Owns PSI, code-insight and Analysis implementation |
| Lexer, parser and PSI | Consumes | Owns `:psi` and its dependencies |
| CFIR, type inference and semantic resolution | Consumes | Owns `:cfir:*` and `:resolution.common` |
| Diagnostics and Analysis API | Consumes | Owns `:common:diagnostics`, `:cfir:checkers`, `:analysis:*` |
| Stubs, decompilation and light declarations | Consumes | Owns the corresponding `:analysis:*` modules |
| Macro protocol, execution and source construction | Provides IDE-facing integration only | Owns `:macro:*` and the frontend construction boundary |
| Completion (native pipeline) | Wires the shipped descriptor and dependencies; owns the kill switch (`useLegacyCompletion`, default off) | Owns the pipeline and its contracts (`:code-insight:completion:*`) |
| Host symbol index | Owns the persistent index extensions, the write-side `StubIndexService` implementation and the `CaSymbolIndexQueryService` implementation | Provides the query contract and the session-only implementation |

When an IntelliJ feature needs new language behavior, extend the upstream contract first and consume it from the host plugin. Do not copy upstream implementation into `intellij-ide/` to satisfy an extension point.
