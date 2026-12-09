## 为什么

当前 `intellij-ide` 的 UI 自动化测试框架（`product/idea-plugin/src/integrationTest` 与 `src/uiTestHooks`）存在严重的设计偏移与工程隐患：
1. 名义上是基于 IntelliJ Driver 的 UI 自动化，实际上绝大多数编辑器读写、光标移动、焦点激活、文档弹窗断言都通过 `UiTestHookService` 后门直接调用内部模型、私有 API（`SdkBridgeImpl`、`DocumentationPopupPane`、`LLCfirInternals`）与大量 Win32 JNA 钩子，导致测试与底层实现紧耦合且跨平台能力残缺。
2. 在工程可靠性上存在 Windows `MAX_PATH` 路径超限、沙箱残留、断连时失败诊断阻塞、`DesktopDiagnosticSnapshot` 双份重复、Worker/IDE `Robot.waitForIdle` 混用、`PER_CLASS` 测试污染与超长单文件（`IdeTestSession.kt` 1270 行、`UiTestHookService.kt` 1558 行）等问题。
3. 通用 UI 控件交互能力与 IDE Page Object 覆盖不足，仓颉用例高度依赖外部环境变量，难以支撑后续持续扩展的 IDE UI 自动化回归。

## 变更内容

- **回归 Driver 优先的 UI 自动化边界**：将编辑器读写/选区/光标移动、Action 执行、窗口/弹窗内容读取与焦点激活迁移至 Driver 原生 `JEditorUiComponent`、`UiComponent` 与 `driver.invokeAction`，将 `uiTestHooks` 收敛为纯测试前置环境准备（`Given`）与最小公开探针。
- **清除私有 API 与编译器内部耦合**：移除 `UiTestOwnedSdkChanges`（`SdkBridgeImpl` / `ProjectJdkImpl` 强转）、移除 `UiTestHookService` 对 `LLCfirResolvableModuleSession` / `LLCfirSessionCache` 等 `@OptIn(LLCfirInternals::class)` 直接依赖、移除硬编码 `DocumentationPopupPane` 内部类名，并将 `com.intellij.java` 改为 `uiTestHooks` 插件的可选依赖。
- **拆分巨型文件与消除重复代码**：按单一职责拆分 `IdeTestSession.kt` 与 `UiTestHookService.kt`，抽取共享的 `DesktopDiagnosticSnapshot` 以消除双端重复实现。
- **修复生命周期、诊断与跨进程同步缺陷**：缩短 `artifactRoot` 与错误文件名规避 Windows 260 字符限制；完善 `IdeTestSession.close()` 进程强制销毁与孤立沙箱清理；增加 `captureFailure` 断连保护；修正 `IdeKeyboard` / `IdeMouse` 对 IDEA 事件队列的同步；修复 `IdeUiTestExtension` 注解覆盖与 `PER_CLASS` 方法级隔离。
- **补齐通用 UI 能力与规范构建**：补充 `IdeUi` 基础交互 API 与常用 IDE Page Object（Project View、补全弹窗、Tool Window、Dialog），支持仓颉项目/SDK 自动夹具，规范化 `cangjie.intellij-product.gradle.kts` 中的依赖版本管理与 `testIdeUi` 失败策略。
- **BREAKING**：`RemoteUiTestHookService` 内部远程契约及部分诊断专有 Hook API（如 `UiTestOwnedSdkChanges` 相关回执、帧级鼠标拦截轨迹字段）将被精简或移除；纯调试性底层回执断言测试需同步调整或移除。

## 功能 (Capabilities)

### 新增功能
- `driver-first-ui-automation`: 基于 Driver 原生 `JEditorUiComponent` 与 `UiComponent` 的编辑器交互、弹窗识别与焦点控制规范，明确 `uiTestHooks` 仅承担环境准备的边界约束。
- `ui-test-lifecycle-and-diagnostics`: 跨平台可移植的 UI 测试会话生命周期、短路径沙箱/产物管理、`PER_CLASS` 方法级隔离、断连安全的失败诊断收集以及统一的跨进程事件同步机制。
- `ui-test-extensibility-and-fixtures`: 通用 `IdeUi` 控件交互 API、核心 IDE Page Object 体系、开箱即用的仓颉项目/SDK 夹具以及可配置的 `testIdeUi` 构建任务规范。

### 修改功能
<!-- 当前 intellij-ide/openspec/specs 下尚无已归档 UI 测试框架规范，本变更直接定义新能力规范。 -->

## 影响

- **受影响模块与文件**：
  - `product/idea-plugin/src/integrationTest/kotlin/org/cangnova/cangjie/test/ui/**`
  - `product/idea-plugin/src/uiTestHooks/kotlin/org/cangnova/cangjie/test/ui/hooks/**`
  - `product/idea-plugin/src/uiTestHooks/resources/META-INF/plugin.xml`
  - `build-logic/src/main/kotlin/cangjie.intellij-product.gradle.kts`
  - `gradle/libs.versions.toml`
  - `docs/ide-ui-testing.md`
- **受影响依赖**：移除或可选化 `uiTestHooks` 对 `cangjie-frontend-analysis-api-cfir-for-ide` 等内部制品及 `com.intellij.java` 的强制编译/运行时依赖。
