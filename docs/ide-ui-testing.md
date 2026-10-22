# IntelliJ IDEA UI 自动化测试框架

UI 测试通过 Gradle `testIdeUi` 启动固定版本 `253.29346.50` 的真实 IntelliJ IDEA，并加载 `buildPlugin` 生成的正式 CangJie 插件。框架只提供会话、操作和诊断 API；测试类由测试者编写，测试者负责选择 API、安排步骤和写功能断言。

## 运行环境

在 `intellij-ide` 目录运行：

```powershell
.\gradlew.bat testIdeUi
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

`ide.project.createFixture(name)` 创建临时项目，支持 `writeFile` 和 `createDirectory`；会话关闭时清理夹具。测试者可自行决定调用它并选择项目打开时机。

## API 范围

- `ide.project`：项目启动/关闭、临时项目夹具。
- `ide.editor`：在当前项目中打开文件；无 XPath 的文本、选区、caret、焦点和 Action 操作统一绑定 IDEA 当前 selected `TextEditor`，`state()` 返回文件路径和 caret/选区偏移供诊断；显式传 XPath 时可直接操作指定 Driver 控件。`hoverAtCaret()` 激活真实 IDEA 窗口后将鼠标移至 caret 字符中心，并返回鼠标实际命中的 PSI 位置；`hoverAtOffset()` 可直接指定偏移。`documentationPopupContent()` 与 `waitForDocumentationPopupContent(timeout, condition)` 提供可见 Quick Documentation 的完整文本和 Swing HTML；Escape 后可用 `waitForDocumentationPopupHidden()` 等待弹窗关闭。
- `ide.ui`：按可访问名称、可见文本、控件类型或 XPath 定位；点击、查询显示/文本/焦点/启用状态；支持自定义 Page Object。
- `ide.windows`：访问 Driver 的窗口树 API；同一 Robot 支持 `ideFrame`、对话框、弹窗、树、列表和工具窗口查找。
- `ide.actions`：按 IDEA Action ID 调用动作。
- `ide.keyboard` / `ide.mouse`：键盘组合键、Unicode 输入、剪贴板读取、鼠标移动/点击/双击/滚动；可查询真实系统指针是否位于 selected editor 的 `contentComponent` 屏幕范围，并读取其屏幕坐标、PSI 偏移和叶节点。
- `ide.waits`：等待 Driver 连接、项目打开或测试者提供的状态条件，均可指定超时。
- `ide.remote`：用测试者声明的 `@Remote` 接口访问 IDE 服务或静态 utility；跨远程调用的对象引用可放在 `ide.withRemoteContext { ... }` 内。
- `ide.hooks`：通过 Driver 调用 UI 测试专用插件内注册的 hook。
- `ide.diagnostics`：保存截图、复制 IDE 日志；测试失败时自动收集截图、日志和失败堆栈。

`ide.ui.robot` 和 `ide.windows.robot` 暴露 Starter/Driver 原生 UI Robot。测试者可使用 Driver 提供的控件组件、层级导航、弹窗/对话框适配器和组件断言；也可通过 `pageObject(xpath, type)` 接入自定义 Page Object。Driver UI API 当前由 JetBrains 标记为实验性，适配代码集中在 `IdeUi` 与 `IdeWindows`。

## UI 测试 hooks

`uiTestHooks` source set 会被单独打包为 `build/ui-test-hooks/cangjie-ui-test-hooks.zip`，并只由 `testIdeUi` 安装到 UI 测试 IDEA。它依赖正式插件，且不进入 `buildPlugin` 的发布包。

测试者可在 `product/idea-plugin/src/uiTestHooks/kotlin` 实现 `UiTestHook`，再在同 source set 的 `META-INF/plugin.xml` 中向 `org.cangnova.cangjie.test.ui.hooks` 扩展点注册实现。测试进程通过 `ide.hooks.registeredIds()` 查询，并以 `ide.hooks.invoke(id, payload)` 调用；载荷和结果为字符串，建议使用 JSON。

截图、日志与失败清单默认写入 `build/reports/ide-ui-tests/<test-name>/`。通常每项测试通过 Starter 独立沙箱运行；`PER_CLASS` 只复用该测试类的会话和沙箱。
