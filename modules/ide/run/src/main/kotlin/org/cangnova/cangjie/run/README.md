# CangJie run-configuration framework

`:modules:ide:run` owns the IntelliJ Platform integration for building and running Cangjie projects. It does not implement the compiler frontend or package manager; build-system-specific behavior is provided through extension points.

## Registered integration

`src/main/resources/org.cangnova.cangjie.ide.run.xml` registers:

- `CangJieCommandRunConfigurationType` and `CangJieProgramRunConfigurationType`;
- their context producers and runners;
- `CangJieBuildTaskProvider`, `CangJieBuildTaskRunner`, and the build-session queue service;
- extension points for `CangJieCommandExecutor`, `CangJieProjectTaskRunner`, `CangJieRunConfigurationExtension`, and `CangJieBuildOutputParser`.

## Runtime responsibilities

| Component | Responsibility |
| --- | --- |
| `CangJieRunConfigurationBase` | Common persisted configuration state and run-state creation |
| Command and program configurations | User-visible configuration types and context producers |
| Command executor extension | Creates and validates build-system-specific command lines |
| Project task runner extension | Runs build-system-specific project tasks |
| Build output parser extension | Turns build output into compiler messages and artifacts |
| Build manager and queue | Coordinates before-run build tasks and build-session presentation |
| Program runner / run state | Launches produced program artifacts through IntelliJ execution APIs |

An extension must supply only the behavior it owns. The framework remains responsible for common configuration persistence, lifecycle integration, and IntelliJ execution plumbing.

## Verify

```powershell
.\gradlew.bat :modules:ide:run:build
.\gradlew.bat :modules:ide:run:test
```
