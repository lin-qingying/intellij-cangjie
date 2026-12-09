# IntelliJ IDEA UI 自动化测试框架

UI 测试通过 Gradle `testIdeUi` 启动固定版本 `261.27258.48` 的真实 IntelliJ IDEA，并加载 `buildPlugin` 生成的正式 CangJie 插件。框架只提供会话、操作和诊断 API；测试类由测试者编写，测试者负责选择 API、安排步骤和写功能断言。

## 运行环境

在 `intellij-ide` 目录运行：

```powershell
.\gradlew-queue.bat testIdeUi
```

该任务使用 JUnit 5，串行执行，并显式设置 `java.awt.headless=false`。运行机需要可交互的桌面会话；无显示器的 CI runner 需配置虚拟显示服务后运行同一任务。IDE 配置、缓存、日志与插件均放在 Starter 为本次测试创建的独立沙箱中。

## 会话注入和生命周期

测试方法通过 JUnit 参数获得 `IdeTestSession`：

```kotlin
@IdeUiTest
class MyIdeUiTests {
    @Test
    fun testOwnedByTheTester(ide: IdeTestSession) {
        // 测试者自行调用 ide.project、ide.editor、ide.ui 等 API 并完成断言。
    }
}
```

默认每个测试方法启动并关闭一个 IDEA 实例。类级复用需要显式声明 `@IdeUiTest(reuse = IdeSessionReuse.PER_CLASS)`。可以用 `projectPath` 让 Starter 在启动时打开本地项目；也可以在测试方法中调用 `ide.project.open(path)`。该方法重启当前隔离实例并从指定目录加载项目。`ide.sandboxes` 暴露本会话的 Starter 沙箱路径；会话关闭时删除配置、系统缓存、插件目录和测试夹具，已收集的截图、UI 层级与 IDE 日志保存在独立的诊断目录中。

`ide.project.createFixture(name)` 创建临时项目，支持 `writeFile` 和 `createDirectory`。`createCangJieFixture(name)` 生成标准 `cjpm.toml` 与 `src/main.cj`，复制仓库中的真实 CJO 标准库；调用夹具的 `open()` 会打开工程并自动装配 SDK。设置了 `CANGJIE_HOME` 时使用安装的 SDK；未设置时使用仅供 IDE 分析的标准库 SDK。`open(installedSdkHome = null)` 可显式选择标准库夹具。标准库夹具支持基础编辑、补全和高亮，不提供编译器或宏执行工具。

每方法的 `MethodScope` 自动还原 mouseover 文档设置、关闭残留弹窗和编辑器标签、恢复启动项目，然后清理临时夹具。方法上的默认 `@IdeUiTest` 继承类配置；显式 `reuse = PER_TEST` 可以覆盖类级 `PER_CLASS`。跨方法保留的数据应为不可变的断言记录，不能保留已释放的夹具或 Driver 组件引用。

## API 范围

- `ide.project`：项目启动/关闭、临时项目夹具。
- `ide.editor`：文件通过 Project View 双击打开，项目内容根按当前项目身份定位；Java 文件节点显示主声明名称时，可用 `openFile(path, displayPath)` 明确传入可见树路径。文本、选区和 caret 使用 Driver `JEditorUiComponent`，多编辑器场景可以显式传入 XPath。`focus()` 通过 Driver 主窗口 `toFront()` 和编辑器点击获取焦点，保留原 caret。`state()` 是基于公开平台 API 的只读探针。`hoverAtCaret()` / `hoverAtOffset()` 使用真实鼠标移至字符中心并返回屏幕坐标；hover 是否成功以可见文档内容为判据。文档弹窗通过 Driver 组件树中的通用 Swing HTML 控件读取。
- `ide.ui`：按可访问名称、可见文本、控件类型或 XPath 定位；提供 `click`、`doubleClick`、`rightClick`、`setText`、`select`、`waitForVisible`、`waitForGone`。内置 `projectView`、`completionLookup`、`toolWindow(id)` 与 `dialog(title)` Page Object；`pageObject(xpath, type)` 支持自定义组件。
- `ide.windows`：访问 Driver 的窗口树 API；同一 Robot 支持 `ideFrame`、对话框、弹窗、树、列表和工具窗口查找。
- `ide.actions`：统一通过 `driver.invokeAction` 按 Action ID 调用；编辑器 Action 传入原生编辑器组件上下文。
- `ide.keyboard` / `ide.mouse`：Driver Robot 的真实键盘与鼠标输入。`waitForIdle()` 同步被测 IDEA 的事件队列；`typeText` 在粘贴完成后恢复原剪贴板内容。
- `ide.waits`：等待 Driver 连接、项目打开或测试者提供的状态条件，均可指定超时。
- `ide.remote`：用测试者声明的 `@Remote` 接口访问 IDE 服务或静态 utility；跨远程调用的对象引用可放在 `ide.withRemoteContext { ... }` 内。
- `ide.hooks`：通过 Driver 调用 UI 测试专用插件内注册的 hook。
- `ide.diagnostics`：保存截图、复制 IDE 日志；测试失败时自动收集截图、日志和失败堆栈。

`ide.ui.robot` 和 `ide.windows.robot` 暴露 Starter/Driver 原生 UI Robot。测试者可使用 Driver 提供的控件组件、层级导航、弹窗/对话框适配器和组件断言；也可通过 `pageObject(xpath, type)` 接入自定义 Page Object。Driver UI API 当前由 JetBrains 标记为实验性，适配代码集中在 `IdeUi` 与 `IdeWindows`。

框架在完整 UI 操作期间使用 `Driver.withContext` 保持远程临时对象，防止树/列表 fixture 的弱引用在连续 RPC 之间过期。跨多个自定义操作保存 Driver 引用时，调用者仍应使用 `ide.withRemoteContext { ... }`。项目树导航会等待当前项目内容根加载，并激活对应主窗口；等待编辑器打开可使用 `ide.editor.stateOrNull()`，尚无所选文本编辑器时返回 `null`。

## UI 测试 hooks

`uiTestHooks` source set 会被单独打包为 `build/ui-test-hooks/cangjie-ui-test-hooks.zip`，并只由 `testIdeUi` 安装到 UI 测试 IDEA。它依赖正式插件，且不进入 `buildPlugin` 的发布包。

测试者可在 `product/idea-plugin/src/uiTestHooks/kotlin` 实现前置准备 `UiTestHook`，再在同 source set 的 `META-INF/plugin.xml` 中向 `org.cangnova.cangjie.test.ui.hooks` 扩展点注册实现。测试进程通过 `ide.hooks.registeredIds()` 查询，并以 `ide.hooks.invoke(id, payload)` 调用。Hook 不得执行编辑器读写、UI Action 或鼠标输入。宏就绪状态通过 `MacroSemanticAnalysisStatusProvider` 的公开只读接口查询。Java 专属准备和显式文档诊断只注册在可选的 `java-hooks.xml` 中。

结构化回执、Swing DOM、日志与失败清单写入 `build/reports/ide-ui-tests/ui-<8位hash>-<8位uuid>/`，完整测试类、方法和运行身份保存在 `invocation.properties`。截图默认关闭，覆盖测试诊断、Starter 启动的采集工具、Driver 自动截图、运行心跳及录屏。需要图片时可向 `testIdeUi` 显式传入 `-Pcangjie.ui.test.screenshots.enabled=true`。断连或进程退出后失败收集只读取 Starter 记录的本地日志，不发送远程 RPC；耗时文档诊断仅由 `captureDocumentationInvocation(name)` 显式调用。

关闭会话时先等待 IDEA 正常退出，必要时强制终止并等待实际进程退出后删除沙箱。`testIdeUi` 启动前清理无存活 owner PID 的 `cj-ui-*` 残留目录。Gradle UI 依赖版本统一来自版本目录，`-Pcangjie.ui.test.maxFailures=<非负整数>` 配置失败策略；UI 回归默认不重试失败。
