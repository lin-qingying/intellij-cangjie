# CJO service integration

`.cjo` is a main-repository format and service boundary. The IntelliJ host plugin must consume CJO-facing contracts from the substituted frontend dependencies instead of maintaining a parallel metadata registry or deserializer.

## Ownership

| Concern | Owner |
| --- | --- |
| CJO codec, serialization and deserialization | Main repository `:cfir:cfir-serialization` |
| Imported-symbol and package resolution | Main repository CFIR providers and serialization services |
| Decompiled files and light declarations | Main repository `:analysis:decompiled:*` and light-declaration modules |
| IntelliJ file-type, navigation, and product wiring | IntelliJ host plugin |

The host can cache IntelliJ presentation objects in accordance with IntelliJ Platform lifecycle rules. It must not cache a divergent semantic model, bypass the upstream lifetime model, or expose implementation types across host-module boundaries.

## Integration rules

- Depend on the IDE-facing frontend artifacts declared in the version catalog and substituted in `settings.gradle.kts`.
- Route binary-format and symbol-resolution changes to the main repository first.
- Keep IntelliJ services focused on project lifecycle, navigation, editors, and extension registration.

## Related documentation

- [Binary stub integration](binary-stub-building-design.md)
- [Host / upstream responsibility matrix](../host-upstream-responsibility-matrix.md)
- [Main-repository architecture](../../../docs/project-architecture-diagram.md)
