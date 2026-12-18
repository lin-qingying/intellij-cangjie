# Binary stub integration

Binary stub construction is implemented by the main repository's Analysis and CJO integration modules. The IntelliJ host plugin consumes the resulting APIs and registers IntelliJ-facing services; it does not maintain a second `.cjo` / `.cjb` parser or stub-tree implementation.

## Boundary

| Concern | Owner |
| --- | --- |
| CJO serialization, deserialization, and cross-module symbol loading | Main repository `:cfir:cfir-serialization` |
| File-stub and PSI decompilation | Main repository `:analysis:decompiled:*` |
| Stub model and indices | Main repository `:analysis:stubs` |
| IntelliJ extension registration and product integration | `intellij-ide/` |

Host-side code should depend on the published IDE dependency artifacts declared in the version catalog. A feature that needs missing binary metadata must extend the upstream contract rather than add an incompatible host-only binary reader.

## Verification

```powershell
# Main repository (run from a separate Cangjie checkout)
.\gradlew-queue.bat :cfir:cfir-serialization:test
.\gradlew-queue.bat :analysis:decompiled:test

# IntelliJ host project
.\gradlew.bat :modules:ide:base:test
```

## Related documentation

- [CJO service integration](cjo-service-module-design.md)
- [Host architecture](../architecture-host-plugin.md)
- [Main-repository module catalog](https://github.com/lin-qingying/cangjie/blob/main/docs/architecture/module-catalog.md)
