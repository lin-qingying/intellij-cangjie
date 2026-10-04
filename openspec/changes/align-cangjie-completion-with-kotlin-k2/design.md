## 上下文

### 范围与证据规则

本计划对齐的是**本地 Kotlin 插件 K2 原生补全架构与适用于仓颉的语义能力**，不是恢复旧 K1 实现，也不是以启动 LSP 代替原生补全。

计划分成两条工作线：

- **Analysis 模块缺失项**：公开语义契约、CFIR/低层分析适配及其测试。
- **插件侧缺失项**：主仓库 code-insight 中的补全实现，以及 intellij-ide 的平台接线、装配与验收。

“插件侧”描述职责层，不意味着所有代码都放进 intellij-ide。主仓库拥有 code-insight 实现，宿主不重新实现 PSI、解析器或 Analysis。

基线日期：2026-10-02。主仓库 HEAD：`b10638242d4ad36878350c4e58154542a45e19f7`。宿主工作树 HEAD：`48c416ddf6a12162dc54422ea00f04106ba9810f`。本地参考分别为主仓库 `external/kotlin` 和 `external/kotlin-plugin`。具体文件、核对位置与内容指纹见 [源码依据](evidence.md) 和 [文件基线](source-baseline.json)。

| 标记 | 含义 |
|---|---|
| 已有，可复用 | 已看到相关实现与调用，不代表所有语义已测试正确 |
| 契约缺失 | 本次核对的公开 API 缺少消费方需要的输入/输出 |
| 实现需补齐 | API 已有，但实际分派或数据流不能覆盖目标场景 |
| 待验证 | 需要实施阶段用例/运行结果确认，不能写成已支持或已失效 |
| 拟新增 | 此计划提出的模块、类型、方法或测试，不是现存符号 |

本轮未运行编译、测试、打包或 IDE 沙箱。已有测试源码是验收入口，历史测试 XML 不作为当前通过证据。OpenSpec 结构校验也不证明代码正确。

### 已核实的关键事实

1. 本地 Kotlin 插件入口按 K1 系统属性选择描述符；K2 描述符加载独立 completion 模块。[K01–K03]
2. Kotlin 平台入口仍继承 IntelliJ `CompletionContributor`。语义管线已分为位置上下文、内部贡献者、section/runner、工厂、排序和插入，不是 K1 的 `BasicCompletionSession`。[K03–K08]
3. `Completions` 的贡献者是内部固定列表。`K2CompletionContributor` 是内部抽象类，不是给每种候选注册公共扩展点。[K05–K06]
4. 仓颉已有文件、包、成员查询，已有 LL 上下文收集、词法 scope 和游离文件实现。需要补齐公开投影及消费契约，不能称为“没有底座”。[A01–A04、A10]
5. 仓颉已有候选三态判定、可见性检查、导入/缩短规划，但三态判定没有执行 Kotlin 那种扩展候选适用性检查。[A05–A09、K09]
6. 仓颉 expectedType 接口存在；当前 CFIR 分派仅处理成功解析调用的实参和 return 表达式，不能据接口存在认定智能补全前提齐全。[A11、K10]
7. LSP 已有正式补全方法，包含 reference variants 和文件/工作区声明回退。它不等同于原生 IDE contributor、插入或产品装配。[L01–L02]
8. 当前宿主实际按 `plugin.xml` 引用模块描述符，base 描述符再 include 上游 code-insight XML。不是文档中旧的 `cangjie-all.xml` 布局。[H01–H02]

## 目标 / 非目标

**目标：**

- 保留 Kotlin 的模块、包层次、职责和调用顺序。Analysis 公共类型使用 `Ca`，CFIR/解析层使用 `Cfir`，IDE 入口使用仓颉插件命名。
- 分别建模位置、接收者、签名替换、适用性、可见性、名称可达性和导入策略。
- 完成基础、智能、接收者恢复式链补全，以及仓颉适用的声明生成、文档和语言特有场景。分阶段不意味着最终只交付关键字补全。
- 每项任务具备源码依据、模块落点、依赖和正反验收场景。新增接口必须有实际消费者。
- 保留已有 API 和其它消费者的兼容性，建立从公开契约到真实插件装配的测试闭环。

**非目标：**

- 不移植 Java/JVM 静态成员、SAM、companion、expect/actual 等仓颉不具备的语义。
- 不用全工作区 PSI 扫描替代符号索引或词法查询，不在插件中复制编译器的访问/类型规则。
- 不新增任意长度表达式链搜索。这里对齐的 Kotlin chain 是未解析或未导入接收者恢复，以及复用普通成员补全。[K13]
- 不在计划编写阶段修改实现、启用 LSP、构建制品、运行测试、提交或推送。
- 不宣称“Analysis 已全部齐全”或“只缺一个接口”。兼容性和性能须经过阶段准入。

## 决策

### D1 模块及接口落位

**选择：**复用现有 Analysis/CFIR 层，拟新增以下模块。保持 Kotlin `api / impl-shared / impl-k2` 的结构，将后端名称换为 `impl-cfir`。

| 拟新增模块 | 源码目录 | 职责 |
|---|---|---|
| `:code-insight:completion:api` | `code-insight/completion/api/src` | 稳定服务入口、dummy 服务及必需策略契约，不暴露内部贡献者列表 |
| `:code-insight:completion:impl-shared` | `code-insight/completion/impl-shared/src` | PSI 位置/参数修正、共用插入原语、关键字和展示工具 |
| `:code-insight:completion:impl-cfir` | `code-insight/completion/impl-cfir/src` | CFIR 补全入口及内部 contributors、runner、lookups/factories、handlers、weighers |

使用主仓库 `projectDefault()` 的 `src/resources/test/testResources` 布局。shared 允许依赖 PSI、必要的 IntelliJ API 和 Analysis 公共契约，不把它误称为纯平台无关库。impl-cfir 经 Analysis API 消费语义，不能直接修改 CFIR resolver 状态。[P01–P03]

宿主由 `modules/ide/base` 消费接口和 XML，由 `product/idea-plugin` 打包。不新增宿主本地 `analysis/` 或 `psi/` 模块。

**未选方案：**把全部补全塞入 quick-fix API；在宿主重建旧 analysis 模块；给每个内部 contributor 新建公共 EP。这些分别破坏职责、上游所有权或偏离参考设计。

### 一、Analysis 模块缺失项

#### A1 位置作用域上下文与隐式接收者

- **现状**：`CaScopeProvider` 有文件、包、成员和类型查询，没有 Kotlin `scopeContext(position)` 对应的公开上下文。LL 的 `ContextCollector` 和 compiler scope/tower 基础已存在。[A01、A10、K11]
- **拟新增**：`CaScopeContext`、`CaScopeWithKind`、`CaScopeKind` 与隐式接收者视图；在现有 provider 增加位置及组合查询。
- **实现**：从 LL 目标位置上下文投影 scope 与接收者，保留查找次序、来源及 owner。区分变量、参数、函数和类型声明的可见时机，不机械套用“所有声明都在声明前不可见”。
- **禁止**：在 IDE 遍历 PSI 祖先手写词法规则；公开泄漏 `TowerDataContext` 或 CFIR scope。
- **验收**：嵌套块、参数、同名局部/成员/导入、lambda/成员函数/extend、静态与实例上下文。断言正反候选、身份、scope 层次和接收者类型。
- **依赖**：已有 LL 收集器与会话；副本端到端验收依赖 A6。

#### A2 文件声明、导入与组合 scope

- **现状**：`CaCfirFileScope` 实际枚举本文件 CFIR 声明。文件/包 scope 的构造器空集合不能直接定性为缺陷。CFIR `createFileLookupScopes` 已组合当前包、显式/星号/默认导入。[A02、A12]
- **选择**：保留文件声明视图，新增明确的 importing/position composite scope。修正文档里“文件 scope 自带所有 import/同包”的含混表述，不无条件扩大既有结果。
- **实现**：复用 lookup bindings、优先级与 alias。组合视图暴露查询名称、来源和 shadow 行为，不无差别扁平化所有 scope。
- **验收**：显式导入、星号、默认、同包、alias/组织名和冲突；文件声明与导入查询分别验收。
- **依赖**：A1 数据模型，无须重建 compiler 导入解析。

#### A3 类型作用域与替换后签名

- **现状**：公开 `CaType.scope` 将具体类型还原成 class-like，再调用 `unsubstitutedScope`，不能保证实际类型实参保留。compiler 接收者 scope 路径已有具体 receiver、上界、intersection 和 builtin extend 处理。[A03、A13]
- **选择**：新增 `CaTypeScope` 和保留原声明身份的签名查询，复用 type-to-scope 接缝和现有替换组件。先增加新入口，保留旧 `CaType.scope: CaScope?`；变更旧返回类型必须单独迁移全部调用者。
- **实现**：将适用的底层 scope 构造抽成可复用接口，不能从 resolver 复制到插件。保留继承实例化、override/provenance、typealias 展开和原名展示信息。
- **已有但受限的签名实现**：首次函数签名替换已有代码；替换后的签名再次做非空替换会抛错。变量签名渲染的底层类型强转也必须用 property 专项验证。A3 包含组合替换与属性签名闭环，不能只新建类型接口。[A18]
- **验收**：同一泛型的不同实参、连续替换、泛型继承、属性、受约束 extend、primitive/元组/函数/Option/typealias；不仅比较名称，还比较参数与返回类型。
- **依赖**：A1/A2，不重新实现已有父 scope 遍历。

#### A4 扩展候选适用性检查

- **现状**：Kotlin 检查器绑定 original file、name expression、explicit receiver，结果含适用性和 substitutor。仓颉现有同名组件只返回可达性三态及 requiredImport，二者不是能力超集关系。[K09、A05–A07]
- **拟新增**：独立的适用性入口及 `CaCompletionExtensionCandidateChecker` / `CaExtensionApplicabilityResult` 契约。形状参考 Kotlin，仓颉偏差写入 KDoc。
- **实现**：复用 `CfirExtendProvider`、LL provider、`createExtendDeclarationSubstitution` 和真实候选规则。已确定 receiver 的 extend 匹配使用带约束版本，禁止误用只供约束推导的宽松版本。[A14–A15]
- **边界**：Kotlin extension function 与仓颉 extend 不同。完全实例化匹配、泛型/where、成员来源、跨包导出按仓颉处理。若须补充单候选解析接缝，只增加所需模式和适配，不凭类名另造完整 resolver。
- **兼容**：旧三态 API 保留并委托明确的可达性逻辑，引用缩短等调用者继续回归。
- **验收**：同名不同 receiver、满足/不满足约束、typealias、无源码依赖、可恢复的未完成调用，同时检查替换后签名。
- **依赖**：A1/A3/A6，独立于是否需要 import。

#### A5 可见性、遮蔽、可达性和导入规划

- **现状**：`CaCfirVisibilityChecker` 的 receiver 参数只进入有效性断言，后续运行自己的访问分支。compiler 调用访问经 `CfirAccessContext` 使用公共 accessibility checker，应收敛适配，不以分支齐全宣称语义完整。[A08–A09]
- **现状**：三态判定直接可达性只查文件 lookup scopes，不能替代任意位置的局部遮蔽。缩短目前只覆盖可独立短名化的 class-like 与顶层 callable，不是通用成员导入方案。[A06–A07]
- **实现**：将 Analysis 的文件、位置、receiver 和来源适配 compiler 可访问性接口；区分词法可见性、类型适用性、权限、导入后名称和冲突。
- **导入规划**：复用现有 plan/command，补目标身份、alias 及冲突复验信息。Analysis 只计算方案，写入属于 B7。`requiredImport != null` 不代表加入 import 后一定能安全插入短名。
- **文档**：本地 Kotlin 参考未定义 `KaImportOptimizer`，不得根据仓颉 KDoc 虚构同名对位类型。保留仓颉已有规划能力并说明本项目契约。
- **验收**：权限、局部 shadow、同名导入、alias/组织名、private extend、需要 receiver 的实例成员；插入前后目标一致。
- **依赖**：A1/A2/A4。失败、未知与不可见不得全部压成 HIDDEN。

#### A6 补全副本分析、模式与生命周期

- **现状**：已有 `CaDanglingFileModule`、模式、模块 provider、LL session 和副本处理。普通 copied file 默认 IGNORE_SELF 路径有实现；缺少作用域化模式覆盖/`analyzeCopy` 便捷契约及补全压力验证。[A04、A10]
- **选择**：在已有设施上增加包装与模式覆盖，不再造临时项目或另一套引擎。
- **实现**：模式覆盖须线程隔离、可嵌套、异常/取消后恢复。缓存键和模块身份不得污染原件或另一副本。保留 original/completion file 映射，明确局部与非局部声明解析策略。
- **验收**：原件/副本、两种模式、未提交文档、取消、嵌套、跨线程、修改失效和 pointer 恢复。已有原件/副本测试继续保留，不把包装函数完成当作全部验收。[T10]
- **依赖**：既有 LL/平台模块设施，是并行 B3 的前置闸门。

#### A7 期望类型与不完整表达式支持

- **现状**：组件名为 `CaExpressionTypeProvider`，不是另建 ExpectedTypeProvider。当前 expectedType 仅处理成功调用的实参 mapping 和 return。[A11、K10]
- **实现**：补仓颉适用的 typed initializer、赋值、普通 Bool 条件、命名参数默认值及适用分支/块结果。调用尚未成功时只恢复可确定约束，歧义时不能任取第一个重载。
- **复用**：实际类型、类型关系、签名替换、data-flow、renderer 已有组件；逐项验证补全消费契约，不全部重写，也不以接口存在认定完整。
- **测试定位**：已有 propertyInitializer golden 的 bottommost expression 是 callee，不能直接将 null 改为初始化 RHS 类型。保留定位专项，新增明确 RHS/引用用例。[T03]
- **验收**：公开 API 测合法源码，插件恢复 fixture 测未完成实参/占位符。每个合法 expected-type 场景配 SMART 过滤测试，不要求 BASIC 排除所有类型不匹配项。
- **依赖**：A3/A6。基础关键字可先完成，完整 SMART 必须通过本项。

#### A8 名称发现、索引和稳定候选身份

- **现状**：已有 declaration/package providers、stub package 索引、文件/包枚举和源码/库符号路径。缺口是按名称过滤、受 analysisScope 限制的统一索引到符号入口，不是“全无索引”。[A16]
- **实现**：先复用 platform-interface provider 与 symbol provider；仅缺查询能力时增补接口，同时提供 IDE/standalone 实现，不泄漏具体索引名。
- **身份**：保留声明、参数签名、实例化 receiver 和来源；不得只按 label 去重，局部符号不得强求 callableId。UI 快照遵守 B5 生命周期。
- **验收**：源码/.cjo/SDK、未打开文件、未导入类型、同名函数和 enum 构造器；记录索引查询与预算，禁止每次键入扫描全工作区。
- **依赖**：A1/A3/A5 和现有 platform providers。

#### A9 公开契约、生成器与兼容测试

- 新 API 联动公共接口、实现基类、CFIR 会话组件、生成桥接和测试注册，不只加接口、不手改生成文件。[A17、T01–T04]
- 复用 `AbstractAnalysisApiComponentTest` 和共享 testData。CFIR 专有问题补实现回归，每项包含反例。
- 位置 scope context 是新契约；文件/包/成员 scope、candidate decisions、expectedType、dangling 是已有能力的扩展。
- 保留受影响 LSP/refactoring 回归。未产生新执行结果时，所有实现验收维持未勾选。

### 二、插件侧缺失项

#### B1 模块骨架与服务契约

按 D1 建模块，保留 `contributors/context/lookups/factories/handlers/weighers` 层次。为独立服务提供接口，内部贡献者采用显式列表，不要求公共动态 EP。

拟用入口及内部命名为 `CangJieCfirCompletionContributor`、`CfirCompletionContributor`、`CfirCompletionRunner`，`Ca` 保留给 Analysis 公共契约。先检查生产资源与依赖图，空骨架不算功能完成。

#### B2 平台入口、参数、dummy 与替换位置

- 单职责补全 XML 注册 contributor、dummy service、必要 char filter/statistician，由宿主 base 描述符 include。[K02、H02]
- 构造原件/副本、偏移、前缀、invocation count、BASIC/SMART、替换区间；在 beforeCompletion/参数准备阶段正确修正位置。
- 覆盖泛型、未完成调用/声明、成员访问、文档和 `${…}`；不继承 Kotlin `$name`、KDoc、尾随 lambda 的专属规则。
- 与现有 typed-handler 触发逻辑协调，避免重复弹窗。autopopup 请求本身不等于语言补全已实现。
- 依赖 A6；测自动/手动、前缀/caret、数字/注释/原始字符串排除及错误 PSI 恢复。

#### B3 位置上下文、贡献者、runner 和 sink

- 先识别表达式、类型、receiver、import/package、声明、命名参数、操作符和 CDoc，再选贡献者。[K04–K06]
- section 执行优先级与展示权重分离。先实现串行优先队列、取消、批量结果和延迟阶段，不吞掉异常后报告“无结果”。
- 后续补并行 runner。A6 隔离、取消、串行等价验证通过后才能启用；每个会话独立 common data，稳定结果归并，不跨线程共享裸 CaSession。
- 依赖 A1/A2/A6，测顺序、重入、取消、受限分析和失败观测。

#### B4 基础候选家族

| 家族 | Analysis 依赖 | 插件职责与验收 |
|---|---|---|
| 局部、参数、类型参数、隐式 receiver 成员 | A1/A5 | 前缀、词法次序、遮蔽、重复抑制 |
| 显式 receiver、继承、extend、super | A3/A4/A5 | 实例化签名；不混入无关全局声明 |
| 类型、顶层 callable、包/import | A2/A8 | 已导入/未导入分组、alias、来源 |
| 命名参数及实参组合 | A3/A7 | 仅支持命名调用的参数提供 `name:`，排除已填参数 |
| 关键字、声明名称与类型建议 | PSI context，必要时 A7/A8 | 合法位置和仓颉形式，不出现 Kotlin 专属关键字 |
| enum 构造器与模式 | A3/A5/A7 | 无参值/有参调用/模式区分，同名不同 arity 保留 |

按参考贡献者拆分，不用单个大类按字符串判断所有场景。过滤必须有 absence 断言，不能只验证出现几个名字。

#### B5 Lookup 工厂与稳定快照

参照类型/函数/变量/包/命名参数工厂，把 symbol 和替换后 signature 转成显示、图标、来源、排序数据与插入选项。[K07–K08]

analyze 内完成语义渲染。UI 只保留不可变数据、稳定标识与必要 smart pointer/CaSymbolPointer，不保存裸会话、类型、符号或惰性分析 Sequence。选择时校验版本/位置；需语义则恢复 pointer 并重新分析，恢复失败不修改文档。

测试重载展示、泛型、.cjo、分析结束后渲染和选择。

#### B6 排序、期望类型与 SMART

区分分析期加权和平台 sorter 组合。参考代码在平台锚点组合权重，不是每个 weigher 都注册 XML。[K08]

权重覆盖 scope/receiver 来源、类型匹配、import 成本、类别、弃用、参数匹配及稳定同级顺序。SMART 与 BASIC 共用生成，但独立做期望类型过滤/构造。未知时明确降级并测试。

不机械复制 Kotlin 重复调用放开 private 的策略；仓颉权限过滤不因 invocation count 自动绕过。依赖 A3/A5/A7 和 B4/B5，集合与排序分别验收。

#### B7 插入、导入与引用缩短

- 定义 no-import、add-import、qualified-then-shorten 插入策略，不与 Analysis 三态混淆。[K12]
- 复用 import PSI 构造和声明插入。当前 `CangJieReferenceMutateService` 的 bind 只换短名，不能当成完整导入/冲突缩短实现。[P04–P05]
- 安全分析阶段准备方案，写命令阶段校验文档版本/范围并应用；失效则重新补全。
- 覆盖 Enter/Tab/字符选择、已有括号/实参、caret、命名参数冒号、enum 无参/有参、组织名、alias、去重与冲突。
- 组织名前缀留在 import，表达式使用合法名字；不安全缩短时保留合法限定名。
- 验收 after 文本、caret、目标身份、import 和撤销，不能仅检查 label。

#### B8 高级候选、声明生成与接收者恢复

复用 override-implement 的生成与 renderer。跨模块消费 internal 实现前先提取窄接口，不直接越过可见性边界。[P06]

完成构造/实例化、适用实参组合、声明建议、super、match/enum、CDoc 及宏上下文。Kotlin 专属贡献者按 D2 登记不适用或替代，不默默删除仓颉适用场景。

chain 对齐未解析接收者的精确名称候选恢复，重建上下文并复用普通成员补全，协调 receiver import 与最终插入；单列预算和取消，**不扩展成任意深度表达式搜索**。[K13]

依赖 B4–B7 和 A3/A4/A7/A8。高级场景晚于基础闭环，但仍在最终任务范围。

#### B9 降级、统计与性能

dumb mode 只运行无需索引的贡献者，不扫描全项目。记录 setup/context/candidate/render/insert 的耗时、候选量、查询和取消，不记录完整源码或文档内容。

先测冷/热及大小项目基线，再制定可复测预算。计划不虚构毫秒指标；阈值由实施时的新测量写入测试配置。缓存遵循文档/模块失效，不永久缓存某次空或异常结果。

#### B10 制品、宿主依赖与生产接线

- 拟新增 `cangjie-frontend-code-insight-completion-for-ide` 及对应 `-module`。fat jar 明确 merge api/shared/impl-cfir，不能假定传递项目自动被合并；避免重复打包已有 common/psi/analysis 类。[P07–P09]
- 联动主 settings、module-catalog、prepare；宿主 catalog、substitution、base compileOnly/test、product runtimeOnly/test、test-support 运行时资源。
- 上游单职责 `cangjie-code-insight-completion.xml` 由现有 base 描述符 include；验证资源与唯一性，不建 catch-all。[H01–H04]
- **前置检查**：当前 worktree 的 `includeBuild("../")` 指向 `.claude/worktrees`，不是主仓库。拟增加显式上游根路径配置，保留普通 checkout 的相邻目录默认值。此观察不是 Gradle 运行结果，后续构建须先解决配置。[H05]
- 多版本差异集中于 `platform/<version>`。属性文件和占位目录不等于已兼容；每个承诺平台独立验收。

#### B11 LSP 边界与回归

不删除 LSP completion，不自动开启宿主 server 注册；原生验收关闭/不依赖 LSP。Analysis 变化后回归 LSP 的受影响消费者，现有只检查部分名称的测试不证明原生排序或插入完整。[L01–L02]

未来让 LSP 复用候选核心时另做 transport-neutral 数据与协议 TextEdit 适配，不让 server 依赖 LookupElement；这不作为本次原生补全前置。

#### B12 分层测试和产品验收

- **Analysis**：共享 component 基座和 generator，覆盖 scope、签名、可见性/适用性、导入、dangling。
- **上游 completion**：按 `test/testResources` 验位置分类、候选转换、排序数据、指针生命周期及服务契约。
- **宿主 base**：复用 light fixture，真 PSI/项目触发，验存在/缺席/数量/顺序、BASIC/SMART、after/caret、修改失效和取消。
- **产品**：仿真实 quick-fix 接线测试检查 production descriptor 中 contributor/service 唯一性，再实际触发与插入。不得手工注册替身掩盖装配缺失。[T05–T08]
- 借鉴 Kotlin EXIST/ABSENT/NUMBER/NOTHING_ELSE/WITH_ORDER/INVOCATION_COUNT DSL，语法及期望来自仓颉。[T09]
- 生成类不手改。未完成编辑态用恢复 fixture，不塞进要求合法源码的普通诊断数据。

### D2 语言差异

| Kotlin 参考点 | 仓颉处理 | 依据及验收 |
|---|---|---|
| extension callable | extend 目标、实例化、where；复用 compiler matcher | 官方 direct_extension；A4 |
| enum entry/构造器 | 无参值、有参构造器、模式区分；允许同名不同参数数目 | 官方 enum；B4/B7 |
| `$name` 与 `${...}` | 使用仓颉 `${...}`；原始字符串不插值 | 官方 strings；B2 |
| 命名实参 `name =` | 仅命名参数可用，调用插入 `name:`，默认值按仓颉 | 官方 define_functions/call_functions |
| when/companion/expect-actual/SAM/JVM static | Kotlin 专属不实现；适用部分另映射 match、enum、静态成员 | 逐项登记，不按名称自动映射 |
| import/FQN | `org::pkg` 与表达式名称分离，alias 后使用别名 | 官方 import；A5/B7 |
| JVM 库符号 | .cjo、仓颉 SDK/模块可见性，不用 class fixture 替代 | 官方 cjo_artifacts；A8 |
| 宏 | Tokens 输入与展开代码分流，可靠映射下才提供展开语义 | 官方 implementation_of_macros |
| expected-type 特例 | 不搬 Kotlin delegated supertype/表达式体等专属语法 | A7 公开 API 与编辑态双层用例 |

官方本地文档路径见 [源码依据](evidence.md)。2026-10-03 实施前复核的 25 个固定 contributor、额外入口及 API 消费关系见 [消费矩阵](consumer-matrix.md)。不借“不适用”缩减仓颉适用的高级补全范围。

补充语义边界：仓颉支持尾随 lambda，参数名建议仍属 B8，使用 `=>` 而非 Kotlin `->`；排除的是 implicit `it`、componentN 等专属规则，不是整个候选家族。Kotlin `::foo` 形式不移植，但仓颉普通函数值候选必须保留。Kotlin XML 额外注册的 IDE command-completion（重构/导航等命令面板）不属于本设计的语言候选范围，不以“仓颉语义不适用”描述。

调用恢复优先复用 `CaErrorCallInfo.candidateCalls`：它包含本次解析保留的候选，不等同于 Kotlin 完整 `collectAllCandidates` 查询。只有各保留候选都能提供一致、已确定的参数约束时才返回 expected type；命名实参/组合候选若需要额外收集能力，再按 A4/A7 的窄接缝原则补充。

## 风险 / 权衡

| 风险 | 缓解措施 |
|---|---|
| 同名 API 被误认同语义 | 每项绑定输入、输出、实现、消费者与反例，不以 KDoc 定性 |
| 缺公共桥接被误判为缺 resolver | 复用 LL ContextCollector、receiver scopes、accessibility、extend matcher |
| 对齐返回类型破坏旧调用者 | 新增入口和显式迁移，联动生成器/基类/消费者再弃用 |
| 插入发生 alias/shadow 冲突 | 使用点复验身份，分析计划和写事务分离，失效重请求 |
| 副本或并发会话污染 | A6 准入、串行先行、取消传播、并行与串行等价测试 |
| .cjo/泛型/primitive 签名丢失 | 原始类型、身份和替换共同传递，源码/库同矩阵 |
| 空结果掩盖异常 | 区分不适用、不可访问、未知、取消和基础设施失败 |
| 测试替身可用但产品失败 | 生产 XML、唯一性、实际插入和两种制品分别验收 |
| worktree 上游路径错误 | 显式配置并核验，不假定相邻目录可构建 |
| 停在最小 demo | tasks 包含 SMART、chain、语言特有和发布准入 |

## 实施顺序与准入

| 阶段 | 工作 | 准入条件 |
|---|---|---|
| G0 基线与装配 | 源码指纹、接口矩阵、上游路径、模块/制品骨架 | 依赖与资源可核验，骨架不算功能完成 |
| G1 Analysis 基础 | A6、A1/A2、A9 | 局部/导入/副本正反例，既有 scope 不无说明扩大 |
| G2 Analysis 语义 | A3/A4/A5/A7/A8 | receiver 签名、extend、权限/shadow、期望类型、源码/.cjo 有新执行结果 |
| G3 原生基础闭环 | B1–B7 串行、B9、B10 基础接线 | 无 LSP 的真实产品可触发、展示、插入、撤销，验 import/caret |
| G4 完整场景 | B8、完整 SMART、并行准入 | 高级场景、取消、顺序和失效满足规格，不混入任意链搜索 |
| G5 发布验证 | B10/B11/B12 完整矩阵 | 受影响模块、分发包、承诺平台均有新验证记录 |

G0 可并行准备 B1 骨架。G2 的独立组件可分开实施，但先稳定公共契约。详细执行项见 [任务清单](tasks.md)，所有实现任务初始未完成。

## 迁移与停用策略

新增 API 优先，保留三态 API、file scope 消费者及 LSP 行为；变更契约时迁移生成器、实现和调用者。

native completion 设独立准入开关，G3 验证后再考虑默认启用。SMART/并行分别准入，计划编写阶段不改任何开关。

若实施后需停用，关闭新入口或停用新补全模块，保留兼容的 Analysis 增量和旧服务；禁止用 Git 回滚命令撤销用户修改。不直接删除旧 import plan，不向不匹配的分发插件暴露新 API。

## 未决验证项与处理规则

这些是实施时的验收项，不是等待用户重述需求：

1. **平台 Completion API 制品/签名**：G0 对真实目标 SDK 定向核验最小依赖，不用新版 Kotlin 推定旧平台支持。
2. **索引查询成本**：A8 测大项目与无源码依赖；不达预算则优化 provider，不在 contributor 缓存全项目 PSI。
3. **不完整调用约束**：A7 用合法对照和编辑态 fixture 验证；未知显式降级，不任取重载。
4. **宏映射、缺 SDK、受限分析**：B8/B9 分类验收；只有可靠映射才展示相应语义，未通过不能冒充完整支持。
5. **并行与性能阈值**：先串行基线再评估；验证前并行保持关闭。
