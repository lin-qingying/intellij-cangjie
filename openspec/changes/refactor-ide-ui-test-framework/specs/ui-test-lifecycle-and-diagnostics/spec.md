## 新增需求

### 需求:诊断产物与沙箱路径必须兼容 Windows MAX_PATH 限制
测试框架生成的 `artifactRoot` 与内部诊断文件名必须使用短命名策略，禁止拼接完整包名、方法名与双 UUID 导致超过 Windows 260 字符路径限制；沙箱目录必须在会话关闭或异常退出后被可靠清理。

#### 场景:长类名与长方法名用例在 Windows 上生成诊断产物
- **当** 完整类名为 `org.cangnova.cangjie.test.ui.CangJieMacroExpansionBrowserUiTest` 的测试在 Windows 上运行并写入失败诊断时
- **那么** `artifactRoot` 使用短哈希与短 UUID 命名，完整类名与方法名保存在 `invocation.properties` 中，所有诊断文件路径均小于 260 字符

#### 场景:IDE 进程未正常退出时的沙箱清理
- **当** `IdeTestSession.close()` 检测到被测 IDE 进程仍然存活且正常关闭超时时
- **那么** 框架强制终止该进程并等待其退出后删除对应的 Starter 沙箱目录

### 需求:失败诊断采集必须具备断连保护与作用域裁剪
`IdeTestDiagnostics.captureFailure()` 在发起任何远程 Driver RPC 之前，必须验证 Driver 仍处于连接状态且被测进程存活；通用 UI 测试失败时禁止无条件触发耗时 20 秒的 `SmartProjectRead` 文档诊断。

#### 场景:IDE 崩溃或 Driver 断连后的失败收集
- **当** 测试因 IDE 启动超时、崩溃或 Driver 断连而失败时
- **那么** `captureFailure()` 跳过所有远程 RPC，仅从本地磁盘收集 `idea.log` 与失败堆栈写入 `failure.txt`

### 需求:跨进程输入同步必须等待被测 IDE 事件队列
`IdeKeyboard` 与 `IdeMouse` 的 `waitForIdle()` 必须等待被测 IDEA 进程的 `driver.ui.robot.waitForIdle()`，禁止调用测试 Worker 进程自身的 `java.awt.Robot.waitForIdle()`；文本输入在包含剪贴板操作后必须恢复原剪贴板内容。

#### 场景:键盘输入后等待 IDEA 响应
- **当** 测试调用 `ide.keyboard.press(...)` 或 `ide.keyboard.typeText(...)` 时
- **那么** 框架通过 `driver.ui.robot.waitForIdle()` 同步被测 IDEA 进程的 AWT 事件队列

### 需求:PER_CLASS 会话复用必须保证方法级测试隔离
在 `@IdeUiTest(reuse = IdeSessionReuse.PER_CLASS)` 模式下，测试框架必须维护方法级作用域，在每个 `@Test` 方法结束后清理该方法创建的临时夹具与残留 UI 状态，且方法级默认注解不得意外覆盖类级 `PER_CLASS` 配置。

#### 场景:类级复用模式下连续执行两个测试方法
- **当** 测试类标注 `@IdeUiTest(reuse = IdeSessionReuse.PER_CLASS)` 且第一个方法创建了 `IdeProjectFixture` 并打开了弹窗时
- **那么** 第一个方法结束后框架自动清理该夹具、关闭残留弹窗与编辑器标签，第二个方法在干净状态中运行
