## 新增需求

### 需求:IdeUi 必须提供基础控件交互与常用 IDE Page Object
`IdeUi` 必须提供控件点击、双击、右键、输入、选择与可见性等待等基础交互方法，并内置 Project View、代码补全弹窗、Tool Window 与通用对话框的 Page Object 封装。

#### 场景:通过 ProjectView Page Object 打开文件
- **当** 测试者调用 Project View Page Object 定位并双击 `src/main.cj` 时
- **那么** IDE 编辑器区域打开该文件且无需调用后端 `OpenProjectFileHook`

#### 场景:触发并验证仓颉代码补全弹窗
- **当** 测试者在编辑器中输入前缀并触发代码补全后
- **那么** 测试者可通过 Completion Lookup Page Object 等待弹窗出现、断言候选项文本并选中补全项

### 需求:测试框架必须提供开箱即用的仓颉项目与 SDK 夹具
`IdeProjectFixture` 必须支持生成标准仓颉 `cjpm.toml` 工程结构，并能结合内置测试 stdlib 或 `CANGJIE_HOME` 自动完成 SDK 配置，禁止强迫基础功能 UI 测试因缺少外部本地项目路径环境变量而跳过。

#### 场景:无外部项目环境变量时运行仓颉 UI 测试
- **当** 运行环境未设置 `CANGJIE_MACRO_IDE_SMOKE_PROJECT` 时
- **那么** 测试可使用 `IdeProjectFixture` 内置模板动态创建最小仓颉工程并完成基础编辑、补全与高亮测试

### 需求:Gradle UI 测试配置必须支持规范化版本管理与灵活失败策略
`cangjie.intellij-product.gradle.kts` 中的 `integrationTest` 依赖版本必须统一纳入 `libs.versions.toml` 管理，`testIdeUi` 任务的 `maxFailures` 必须支持外部属性配置，且禁止在存在共享代码时在多模块间复制 `DesktopDiagnosticSnapshot`。

#### 场景:共享诊断快照代码
- **当** `integrationTest` 与 `uiTestHooks` 需要使用 `DesktopDiagnosticSnapshot` 时
- **那么** 两者均引用同一共享源集或共享模块中的单一实现
