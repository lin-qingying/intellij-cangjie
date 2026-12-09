## 新增需求

### 需求:编辑器交互必须优先使用 Driver 原生 UI 组件
`IdeEditor` 的核心操作（读取文本、设置文本、移动光标、读取选区、聚焦与触发编辑器 Action）必须通过 Driver 原生 `JEditorUiComponent` 与 `driver.invokeAction` 执行，禁止通过 `uiTestHooks` 直接修改后端 `Document` 模型或绕过 UI 触发内部动作。

#### 场景:通过 Driver UI 读取与修改编辑器内容
- **当** 测试代码调用 `ide.editor.setText(text)` 或 `ide.editor.text()` 时
- **那么** 框架通过当前激活窗口中的 `JEditorUiComponent` 完成 UI 级读写，而不是通过内部 Hook 调用 `WriteCommandAction`

#### 场景:通过真实 UI 激活编辑器焦点
- **当** 测试代码调用 `ide.editor.focus()` 时
- **那么** 框架通过 `ideFrame.toFront()` 与点击编辑器可见区域获取焦点，而不是依赖 Win32 `SetForegroundWindow` 后门

### 需求:uiTestHooks 必须收敛为纯前置环境准备与公开探针
`uiTestHooks` 插件必须仅用于测试前置条件准备（如配置测试 SDK、预设 IDE 开关）和基于公开平台 API 的只读就绪查询，禁止直接访问 `LLCfirInternals`、`SdkBridgeImpl` 或硬编码平台内部 UI 类名（如 `DocumentationPopupPane`）。

#### 场景:查询宏分析就绪状态不依赖编译器内部实现
- **当** UI 测试等待宏语义分析完成时
- **那么** 探针通过 `modules:ide:macro` 暴露的公开只读服务接口与 `DumbService` 查询状态，不引入 `@OptIn(LLCfirInternals::class)`

#### 场景:读取 Quick Documentation 弹窗不依赖私有类名
- **当** 测试代码调用 `ide.editor.waitForDocumentationPopupContent()` 时
- **那么** 框架通过通用 Driver 组件特征定位可见文档弹窗内的文本渲染组件，不硬编码 `com.intellij.lang.documentation.ide.ui.DocumentationPopupPane`

### 需求:测试插件必须支持非 Java IDE 产品
`uiTestHooks` 插件必须将 `com.intellij.java` 声明为可选依赖，确保不加载 Java 插件的 JetBrains IDE 也能正常安装并运行仓颉 UI 测试框架。

#### 场景:无 Java 插件环境下加载 uiTestHooks
- **当** 目标测试 IDE 未安装或禁用 `com.intellij.java` 时
- **那么** `uiTestHooks` 插件仍可成功加载并提供仓颉 SDK 配置及基础探针能力，仅跳过 Java 专属测试 Hook
