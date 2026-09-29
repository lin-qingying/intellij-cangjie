# Macro integration boundary

The host plugin does not own macro expansion semantics or a replacement PSI pipeline. Macro protocol definitions and executors belong to the main repository's `:macro:macro-common`, `:macro:macro-process`, and `:macro:macro-stub` modules; frontend source construction is coordinated upstream before ordinary CFIR resolve.

`:modules:ide:macro` owns only IntelliJ-facing integration. It may provide actions, UI, project integration, or source-location presentation based on the upstream contracts, but must not create an alternative parser, rewrite user PSI as a semantic implementation, or run a second frontend pipeline.

## Required invariants

- Macro construction is completed before ordinary `CfirResolvePhase` processing; `MACRO_EXPAND` is not a resolve enum member.
- Diagnostics and navigation must preserve the source-location contract supplied by the upstream frontend.
- Macro executor failures and protocol changes are handled at the main-repository boundary, then surfaced in the host through stable interfaces.

## Related documentation

- [Main-repository compiler stages](../../docs/cjfir-compiler-stages.md)
- [Main-repository macro subsystem](../../macro/README.md)
- [Host / upstream responsibility matrix](host-upstream-responsibility-matrix.md)
