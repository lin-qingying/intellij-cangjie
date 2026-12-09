## 1. 阶段一：止血修复（路径、沙箱、诊断与构建配置）

- [x] 1.1 在 `IdeUiTest.kt` 中将 `artifactRoot` 改为短哈希 + 8 位短 UUID 命名，并将完整测试类/方法名写入 `invocation.properties`，缩短 `IdeTestDiagnostics.recordProblem()` 错文件名，规避 Windows 260 字符 `MAX_PATH` 限制。
- [x] 1.2 完善 `IdeTestSession.close()` 进程强制退出（`kill` + 等待退出）及沙箱清理逻辑，并在 `testIdeUi` 任务前置清理孤立的 `out/ide-tests/tests/cj-ui-*` 残留目录。
- [x] 1.3 在 `IdeTestDiagnostics.captureFailure()` 中增加 `diagnosticDriver?.isConnected` 与进程存活前置检查，断连时跳过所有远程 RPC 仅保留本地日志收集；将 `captureDocumentationInvocation` 从通用失败收集路径剥离。
- [x] 1.4 抽取 `DesktopDiagnosticSnapshot` 到共享源集（如 `uiTestCommon`），移除 `IdeDesktopSnapshot.kt` 与 `UiTestDesktopDiagnostics.kt` 的双份重复实现。
- [x] 1.5 修复 `IdeUiTestExtension.configuration()` 中方法级默认 `@IdeUiTest` 覆盖类级 `PER_CLASS` 的缺陷。
- [x] 1.6 在 `gradle/libs.versions.toml` 统一管理 `integrationTest` 依赖版本，修改 `cangjie.intellij-product.gradle.kts` 移除无效 `java.srcDir` 并使 `testIdeUi` 的 `maxFailures` 可通过属性配置。

## 2. 阶段二：文件拆分与架构解耦

- [x] 2.1 按单一职责拆分 `IdeTestSession.kt` 为独立文件：`IdeTestSession.kt`、`IdeProject.kt`、`IdeProjectFixture.kt`、`IdeUi.kt`、`IdeWindows.kt`、`UiLocator.kt`、`IdeEditor.kt`、`IdeKeyboard.kt`、`IdeMouse.kt`、`IdeWaits.kt`、`RemoteUiTestHookService.kt`。
- [x] 2.2 拆分 `UiTestHookService.kt` 为轻量 RPC 门面与专职探针/控制器组件，移除内部冗余状态机。
- [x] 2.3 删除 `UiTestOwnedSdkChanges.kt`，消除对 `ProjectJdkImpl` 和 `SdkBridgeImpl.getEntityBuilder()` 的强转与依赖。
- [x] 2.4 在 `modules:ide:macro` 定义公开只读分析状态查询接口，移除 `UiTestHookService` 对 `LLCfirResolvableModuleSession`、`LLCfirSessionCache` 和 `@OptIn(LLCfirInternals::class)` 的直接依赖。
- [x] 2.5 修改 `product/idea-plugin/src/uiTestHooks/resources/META-INF/plugin.xml`，将 `com.intellij.java` 改为可选依赖（`optional="true"`），隔离 `JavaDocumentationEnvironmentHook`。

## 3. 阶段三：迁移至 Driver 原生 UI 交互与跨平台同步

- [x] 3.1 将 `IdeEditor` 的 `text()`、`setText()`、`selectedText()`、`moveCaretToOffset()` 统一迁移至 Driver 原生 `JEditorUiComponent`，移除对应的 `RemoteUiTestHookService` 后端读写方法。
- [x] 3.2 将 `IdeEditor.focus()` 迁移至 `ideFrame.toFront()` + `editor.click()`，抽象 `PlatformFocusAdapter` 封装跨平台窗口激活逻辑，移除 `IdeEventQueue` 帧级鼠标轨迹拦截器及阻塞式 `WTS_SESSIONSTATE_UNLOCK` 硬拦截。
- [x] 3.3 统一 Action 调用入口：移除冗余的 `IdeUi.invokeAction`，`IdeActions.invoke` 与 `IdeEditor.invokeAction` 统一收口为 Driver 原生 `driver.invokeAction` / UI 触发。
- [x] 3.4 将 Quick Documentation 弹窗判断与读取、可见窗口/面板内容读取迁移至 Driver `UiComponent` 树查询，移除 `DocumentationPopupPane` 内部类名硬编码与 `Window.getWindows()` 后端遍历。
- [x] 3.5 修正 `IdeKeyboard` 与 `IdeMouse` 的 `waitForIdle()`，统一等待被测 IDEA 的 `driver.ui.robot.waitForIdle()`；为 `typeText` 增加剪贴板备份与恢复。
- [x] 3.6 为 `IdeTestSession` 引入 `MethodScope`，完善 `PER_CLASS` 模式下每方法结束后的夹具清理、弹窗关闭、标签页重置与设置还原。

## 4. 阶段四：通用 UI 能力扩展与验证

- [x] 4.1 补齐 `IdeUi` 的基础交互 API（`click`、`doubleClick`、`rightClick`、`setText`、`select`、`waitForVisible`、`waitForGone`）。
- [x] 4.2 实现常用 IDE Page Object：`ProjectViewComponent`（替代 `OpenProjectFileHook`）、`CompletionLookupComponent`、`ToolWindowComponent`、`DialogComponent`。
- [x] 4.3 扩展 `IdeProjectFixture` 支持 `cjpm.toml` 仓颉工程模板生成与自动 SDK 装配，降低对外部环境变量的硬依赖。
- [x] 4.4 更新 `IdeUiFrameworkSmokeTest` 及现有 UI 测试用例以适配重构后的纯 UI API，同步更新 `docs/ide-ui-testing.md` 并执行 `testIdeUi` 回归验证。
