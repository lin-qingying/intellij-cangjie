## 上下文

当前 `intellij-ide` 的真实 IDE UI 自动化测试框架由三部分构成：
1. Gradle 构建编排：`build-logic/src/main/kotlin/cangjie.intellij-product.gradle.kts` 中的 `integrationTest` 与 `uiTestHooks` source set 及 `testIdeUi` 任务；
2. 测试运行端（Worker JVM）：`product/idea-plugin/src/integrationTest/kotlin/org/cangnova/cangjie/test/ui/`（核心文件 `IdeTestSession.kt` 1270 行、`IdeUiTest.kt`、`IdeTestDiagnostics.kt`、`IdeDesktopSnapshot.kt`）；
3. 被测 IDE 内探针插件：`product/idea-plugin/src/uiTestHooks/kotlin/org/cangnova/cangjie/test/ui/hooks/`（核心文件 `UiTestHookService.kt` 1558 行，及 JNA Win32/诊断/SDK 追踪类）。

当前实现存在以下核心矛盾：
- 编辑器读写、光标、选区、焦点与弹窗断言均绕过 IntelliJ Driver UI 组件，通过 `RemoteUiTestHookService` 调后端内部 API；
- `UiTestHookService` 直接耦合 `LLCfirInternals`、`SdkBridgeImpl`、`DocumentationPopupPane` 与 Win32 JNA，导致跨平台失效、易受平台升级破坏；
- Windows 长路径超限、沙箱残留、断连诊断阻塞、`DesktopDiagnosticSnapshot` 双份重复、Worker/IDE `Robot.waitForIdle` 混用及 `PER_CLASS` 状态污染影响日常稳定性。

## 目标 / 非目标

**目标：**
- 将编辑器交互、焦点获取、Action 触发、弹窗识别与窗口内容读取迁移至 IntelliJ Driver 原生 UI API（`JEditorUiComponent`、`UiComponent`、`driver.invokeAction` 等）。
- 将 `uiTestHooks` 收敛为纯测试前置准备（`Given`）与最小公开探针（`ProjectRootManager` / `DumbService` / 窄接口），彻底解除对 `LLCfirInternals`、`SdkBridgeImpl`、`DocumentationPopupPane` 的直接依赖，并使 `com.intellij.java` 成为可选依赖。
- 拆分巨型单文件，消除 `DesktopDiagnosticSnapshot` 双份重复，解决 Windows `MAX_PATH`、沙箱清理、断连诊断阻塞、`Robot.waitForIdle` 跨进程同步与 `PER_CLASS` 隔离问题。
- 补齐 `IdeUi` 通用交互、常用 IDE Page Object 与开箱即用的仓颉项目/SDK 夹具。

**非目标：**
- 不重写或替换 JetBrains `ide-starter` 与 `Driver` 底层引擎。
- 不修改 `modules/test-support` 中的无头（headless）单元/集成测试基类体系。
- 不强制要求所有测试都放弃使用 `uiTestHooks` 进行 SDK/项目前置准备（原生系统文件选择器在自动化中天然易阻塞）。

## 决策

### 1. 编辑器与 UI 交互回归 Driver 原生组件，Hook 仅保留 Setup 职责
- **决策**：`IdeEditor` 默认绑定当前活跃的 `JEditorUiComponent`（而非调用 `RemoteUiTestHookService` 读写 `Document`）；焦点请求改用 `ideFrame.toFront()` + `editor.click()`；弹窗/面板读取改用 Driver `UiComponent` 查询。`uiTestHooks` 仅保留 SDK 配置、测试开关预设与公开的索引/分析就绪查询。
- **理由**：`IdeTestSession.kt` 中带 `xpath` 的重载已验证 `JEditorUiComponent` 可用；回归原生 UI 交互才能真实测试 UI 事件链路，避免“后台改模型冒充 UI 通过”。
- **替代方案**：继续扩展 `RemoteUiTestHookService` 包装更多后端操作 → 拒绝，这会进一步背离 UI 测试初衷并扩大内部 API 耦合面。

### 2. 消除私有 API 与编译器内部耦合
- **决策**：
  - 删除 `UiTestOwnedSdkChanges` 对 `ProjectJdkImpl` / `SdkBridgeImpl` 的强转及细粒度 storage diff 追踪；
  - 在 `modules:ide:macro` 定义公开只读状态服务接口，移除 `UiTestHookService` 对 `LLCfirResolvableModuleSession` / `LLCfirSessionCache` 的直接引用；
  - `uiTestHooks/META-INF/plugin.xml` 将 `com.intellij.java` 声明为 `<depends optional="true" config-file="java-hooks.xml">`；
  - 使用通用弹窗组件特征（如弹窗容器内的 `JEditorPane`）替代硬编码类名 `DocumentationPopupPane`。
- **理由**：降低 IntelliJ Platform 小版本升级与前端重构带来的破坏风险，并支持非 Java 产品。

### 3. 平台焦点与输入协议分层
- **决策**：将 Win32 JNA 查询（`UiTestNativeWindowQueries` / `UiTestNativeSessionQueries`）抽象到 `PlatformFocusAdapter` 策略接口后，移除 `IdeEventQueue` 帧级鼠标轨迹拦截器；`IdeKeyboard` 与 `IdeMouse` 统一调用 `driver.ui.robot.waitForIdle()` 等待被测 IDE 队列。
- **理由**：避免非 Windows 平台空实现静默失效或测试进程 `Robot.waitForIdle()` 误等本地队列；Hover 测试以“移动至安全边缘 → 移动至目标 → 预期弹窗出现”为判据，无需逐帧拦截 AWT 队列。

### 4. 短路径产物命名与断连安全诊断
- **决策**：`artifactRoot` 改为 `ui-<8位hash>-<8位uuid>`，原始类/方法名记录在 `invocation.properties`；`captureFailure` 在调用远程诊断前检查 `diagnosticDriver?.isConnected == true` 且进程存活；通过 `uiTestCommon` 共享源集消除 `DesktopDiagnosticSnapshot` 重复。
- **理由**：彻底规避 Windows 260 字符 `MAX_PATH` 限制及断连后的 20s 无效等待与噪音异常。

### 5. `PER_CLASS` 方法级隔离作用域
- **决策**：在 `IdeTestSession` 引入 `MethodScope`，在 `afterEach` 时自动清理本方法创建的 `IdeProjectFixture`、关闭弹窗与多余标签页并还原修改的 IDE 设置；同时修正 `IdeUiTestExtension.configuration()` 的注解合并逻辑。

## 风险 / 权衡

- **[风险] 迁移后部分依赖 `MouseEventTrace` 内部回执的底层测试（如 `IdeHoverEventDeliveryUiTest`、`IdeNativeFocusIdentityUiTest`）将失去断言目标** → **缓解措施**：将框架级真实 UI 行为断言（如 hover 后文档弹窗出现、窗口激活后输入生效）保留为端到端 UI 测试，清理仅验证内部 Hook 状态机自洽性的冗余白盒断言。
- **[风险] `JEditorUiComponent` 在极少数复杂多编辑器/分屏场景下可能定位歧义** → **缓解措施**：保留 `xpath` 重载作为逃生舱口，默认优先匹配当前激活窗口内带焦点的编辑器组件。
- **[风险] 移除 `SdkBridgeImpl` diff 追踪后，SDK 变更异常时的细粒度诊断减少** → **缓解措施**：通过 `idea.log` 与公开的 `ProjectRootManager` 状态快照已足够定位绝大多数 SDK 配置问题。

## 迁移计划

1. **阶段 1（止血与清理）**：落地短路径产物/沙箱清理、断连诊断保护、共享 `DesktopDiagnosticSnapshot`、注解合并修复与 Gradle 配置规范化。
2. **阶段 2（拆分与解耦）**：拆分 `IdeTestSession.kt` 与 `UiTestHookService.kt`，解除 `LLCfirInternals`、`SdkBridgeImpl` 与 `com.intellij.java` 强依赖。
3. **阶段 3（UI 迁移与同步修复）**：将 `IdeEditor`、`IdeWindows`、`IdeUi` 迁移至 Driver 原生实现，修正 `waitForIdle()` 归属并完善 `PER_CLASS` 方法级清理。
4. **阶段 4（能力扩展）**：补齐常用 IDE Page Object 与仓颉项目/SDK 夹具，更新 `docs/ide-ui-testing.md` 并全量运行 `testIdeUi` 回归验证。
