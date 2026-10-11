## 1. 前置基线与工作树准备

依据：[设计](design.md)、[Analysis 规格](specs/analysis-completion-support/spec.md)、[插件规格](specs/ide-completion-support/spec.md)。下列复选框全部代表后续实施任务，不是本轮规划进度。每项完成须记录改动、当前源码下的验证命令/结果及失败边界。

- [x] 1.1 对照 source-baseline.json 复核主仓库、宿主和两份 Kotlin 参考，若文件变化则更新受影响结论与任务，不沿用旧断言。
- [x] 1.2 确认实际工作树上游目录配置；增加显式 upstream root 配置，保留普通 checkout 的相邻主仓库默认值，并对不存在的 settings 给出明确错误。禁止写死开发机路径。
- [x] 1.3 建立 Kotlin contributor/API 消费矩阵，区分已有、缺契约、实现受限、待验证及不适用项，固定 D2 的仓颉差异。
- [x] 1.4 核验目标平台的 Completion/Lookup/测试 API 所属制品，确定最小编译依赖及 baseline；属性文件存在不能视为兼容测试通过。
- [x] 1.5 列出现有 scope、candidate decision、shortener、signature、dangling 的调用者及测试基线，记录兼容策略；不得直接把旧 file scope 扩大为全可见声明。

## 2. Analysis：副本分析与模式控制 A6

依赖：第 1 组。落点：analysis-api 的 analyze/projectStructure，平台 projectStructure provider，low-level-api-cfir session/provider，已有 dangling 测试。

- [x] 2.1 定义作用域化解析模式覆盖的输入、线程隔离、嵌套、取消恢复及非法原件/副本组合契约，复用既有 CaDanglingFileModule。
- [x] 2.2 实现模式覆盖和 analyzeCopy 便捷入口，并让模块创建读取该模式；不只增加一个不被 provider 消费的包装函数。
- [x] 2.3 核对 LL 的 disregardSelfDeclarations、context session 依赖与缓存键，增加不同模式/副本互不污染的验证。
- [ ] 2.4 修正或扩展现有声明了 IGNORE_SELF_MODE 却未消费指令的测试准备逻辑；分别验证两种模式、原件不变与副本局部声明可见。
- [ ] 2.5 增加嵌套、异常/取消恢复、并行模式隔离和文档变化后的 session/pointer 失效测试。

## 3. Analysis：位置、导入与静态/实例作用域 A1/A2

依赖：第 2 组公开契约；正常文件适配可先于副本压力测试实施。落点：CaScopeProvider、CFIR scopes、LL ContextCollector；保留现有 LL 原件/副本测试。

- [x] 3.1 新增 CaScopeContext、CaScopeWithKind、CaScopeKind 和隐式接收者公共视图，明确层级次序、owner、生命周期和声明类别。
- [x] 3.2 实现按文件和位置查询，通过 LL ContextCollector 投影词法 scope 和接收者，不在插件遍历 PSI 重写名称解析。
- [x] 3.3 增加 importing scope context 与组合查询，复用 CfirFileLookupScopes 的同包、显式/星号/默认绑定及别名，保留来源优先级。
- [x] 3.4 增补补全所需的 static/instance 成员查询或筛选契约，区分类限定访问、实例访问、this/super 与 extend 使用点。
- [x] 3.5 修正文档中 file scope 与 importing scope 混淆的表述，并保持既有文件声明查询的兼容结果。
- [ ] 3.6 增加公开层的局部/参数/类型参数、嵌套块、同名遮蔽、match 绑定、receiver 和原件/副本测试，断言 scope 次序及候选身份。

## 4. Analysis：类型 scope 和签名 A3

依赖：第 3 组数据模型。落点：CaScopeProvider、拟新增 CaTypeScope、CFIR receiver scope 接缝、signatures。

- [ ] 4.1 增加保留具体接收者的类型作用域/签名查询契约，明确与旧 CaType.scope 的兼容关系，列出后续迁移点。
- [ ] 4.2 从 compiler typeToScope/collectTypeScopes 抽取必要的内部复用入口，接入真实类型实参、上界、intersection、builtin extend 和继承替换，避免复制实现。
- [x] 4.3 补齐已替换签名再次 substitute 的组合实现，保留原声明身份和类型替换顺序。
- [x] 4.4 修正或适配变量签名对底层符号种类的限制，覆盖 field、prop、局部变量，不将 property 当 CfirVariableSymbol 强转。
- [ ] 4.5 增加泛型本类/父类、连续替换、property、完全实例化 extend 和非 class-like receiver 的签名测试；当前非泛型继承 fixture 继续保留。

## 5. Analysis：适用性、访问、可达性 A4/A5

依赖：第 2–4 组。落点：候选/可见性组件、CaCfirImportPlanning、公共 CFIR accessibility 和 extend substitution 接缝。

- [x] 5.1 增加绑定原文件、副本位置及 receiver 的适用性检查 API，结果表达适用性与 substitutor，保留旧三态入口。
- [x] 5.2 实现仓颉 extend 精确类型匹配和泛型约束适配，复用带约束的 createExtendDeclarationSubstitution；不得使用 constraint-derivation 模式绕过约束。
- [x] 5.3 将公开 use-site 可见性适配到 compiler 公共 accessibility 服务，传入需要的文件、声明链、receiver 类型、lookup 来源和 provenance，避免维护两套访问分支。
- [ ] 5.4 将短名可达性与 A1/A2 的位置 scope、shadow 和 alias 关联，补齐局部/成员候选，不只扫描文件同名符号。
- [ ] 5.5 增补导入/缩短计划中的目标身份、组织名/alias 与冲突复验信息，区分不可访问、不适用、未知和需要导入；实际写入留给第 10 组。
- [ ] 5.6 增加正反测试：receiver 不匹配、约束失败、权限、private extend、同名导入/局部 shadow、旧三态调用者与缩短回归。

## 6. Analysis：期望类型与名称发现 A7/A8

依赖：第 2–5 组。索引契约设计可与第 4 组并行，最终结果依赖可见性/签名。

- [x] 6.1 在现有表达式类型组件补 typed initializer、赋值 RHS、普通 Bool 条件、命名参数默认值；保留 return/成功调用既有入口。
- [x] 6.2 按仓颉合法语义补适用分支/块结果场景，并定义没有期望约束时的未知结果，禁止搬入 Kotlin 独有语法。
- [x] 6.3 增加不完整调用的可恢复约束查询，明确重载歧义行为，不以第一个候选的参数类型作为确定答案。
- [x] 6.4 新增明确 RHS 定位的 expected-type fixture；保留 propertyInitializer 的 callee 定位专项，不无脑修改 null golden。未完成调用另放补全恢复 fixture。
- [ ] 6.5 在现有 declaration/package 平台接口上补按名称过滤和范围查询的必要契约，统一声明定位到 symbol 的转换；保留已有包枚举和 stub index。
- [ ] 6.6 实现 IDE/standalone 对应适配，受 analysisScope、模块/库依赖和变更失效约束；前缀查询不得每次物化全项目 PSI。
- [ ] 6.7 增加多模块同名、未打开源码、SDK/.cjo、typealias、同名重载与 enum 构造器发现测试，记录查询量、取消及失效。

## 7. Analysis：API 组装、生成与准入 A9

依赖：第 2–6 组各任务可分批接入，不等待全部结束才更新生成器。

- [ ] 7.1 联动 CaSession/CaBaseSession/CaCfirSession、组件工厂及接口继承，把每个新契约接到实际实现。
- [ ] 7.2 定位并更新现有桥接/测试生成入口和模型，执行真实生成器；禁止手改生成文件或臆造 Gradle 生成任务名。
- [ ] 7.3 在共享 Analysis component 基座/testData 增加新契约测试，CFIR 专用回归保留于相应实现套件；更新必要 API surface baseline 与模块文档。
- [ ] 7.4 在当前源码下运行受影响 Analysis/LL 窄集并记录结果，覆盖已有 callers。没有新执行记录不得宣布 G1/G2 完成。

## 8. 插件侧：模块、入口与调度 B1/B2/B3

依赖：第 1 组可先建骨架；语义接入依赖 G1，完整候选依赖 G2。落点：拟新增 code-insight/completion 的 api、impl-shared、impl-cfir。

- [ ] 8.1 建立三个模块及 src/resources/test/testResources，增加 settings/module-catalog；通过现有 convention 配置最小依赖。
- [ ] 8.2 定义跨模块服务和策略接口、内部 contribution/section/runner/sink，不给每个内部贡献者增加公共 EP。
- [ ] 8.3 实现原件/副本、offset、prefix、invocation count、BASIC/SMART 和替换区间的参数包装。
- [ ] 8.4 实现 dummy 与位置修正，覆盖泛型、未完成调用/类型、字符串插值及文档，协调 typed-handler 自动触发。
- [x] 8.5 实现仓颉 PSI position context 分类器及正反测试，不复制 Kotlin 专属上下文。
- [ ] 8.6 实现可取消的串行优先级 runner、按批 sink 和延迟阶段，保持执行优先级与展示权重分离。
- [ ] 8.7 注册上游原生 contributor/dummy/char-filter 等生产资源，测试真实入口确实调用新管线，错误态与安全排除位置不崩溃。

## 9. 插件侧：候选生成 B4

依赖：第 7–8 组相应契约。

- [ ] 9.1 实现局部、参数、类型参数与隐式 receiver 候选，按位置/前缀/访问过滤并保留身份。
- [x] 9.2 实现显式 receiver、继承、extend、super 及静态候选，使用实例化签名和适用性结果。
- [x] 9.3 实现类型、顶层 callable、包和 import 候选，区分已导入、alias、未导入和来源。
- [ ] 9.4 实现仓颉命名实参与合法实参组合候选，排除已使用参数，不提供 Kotlin 等号形式。
- [ ] 9.5 实现关键字、声明名称/类型建议、操作符等适用位置候选；每种类型都有 absence 测试。
- [ ] 9.6 实现 enum 值/有参构造器/模式候选，按身份和签名去重，同名不同参数个数必须保留。

## 10. 插件侧：Lookup、排序与插入 B5/B6/B7

依赖：第 9 组可分候选家族逐步接入，不以只展示名字作为完成。

- [x] 10.1 建立稳定 lookup 数据与各类工厂，在 analyze 内完成语义渲染，UI 不捕获裸 symbol/type/session 或分析 Sequence。
- [ ] 10.2 实现 pointer 恢复、文本版本/区间校验，覆盖 analyze 已结束后的展示与选择，失效候选不得写文档。
- [ ] 10.3 实现分析期权重及平台 sorter 组合，验证来源、import 成本、类型匹配、类别与稳定顺序，不为所有 weigher 注册 XML。
- [x] 10.4 实现 SMART 期望类型过滤/构造与未知降级，和 BASIC 的集合预期分开验证，不因重复调用放开访问权限。
- [ ] 10.5 实现 no-import/add-import/qualified-then-shorten 策略与使用点目标复验，复用现有 PSI 构造但不依赖未实现 shortening 的 bind 方法。
- [ ] 10.6 实现 Enter/Tab/字符选择的括号、已填实参、命名冒号、caret 和替换处理。
- [ ] 10.7 实现组织名/alias、分组 import、冲突处理和幂等导入；分析方案与写事务分离，完整支持单次撤销。
- [ ] 10.8 增加各候选家族的 after/caret/目标身份/import 测试，真实触发并选择，覆盖插入前已编辑文档的情况。

## 11. 插件侧：完整高级场景 B8

依赖：第 9–10 组；全部属于最终范围，不得只交付基础闭环后遗漏。

- [ ] 11.1 完成构造/实例化候选、适用泛型参数与实参组合的展示、过滤和插入。
- [ ] 11.2 给现有 override-implement 生成能力提取必要窄接口并由补全复用，验证成员生成结果，禁止跨模块访问 internal 实现。
- [ ] 11.3 完成 super/声明建议及仓颉 match、enum、extend 相关上下文，按官方语义维护差异表。
- [ ] 11.4 完成 CDoc 标签/参数/引用补全与源码定位，不原样复制 KDoc 规则。
- [ ] 11.5 完成宏 Tokens/普通表达式/可靠展开映射的上下文分流，并覆盖 .cjo 无源码及缺 SDK 降级。
- [ ] 11.6 实现未解析/未导入 receiver 的精确名称恢复和普通成员重补全，协调导入及最终插入，设置取消和预算；不扩展成任意深度表达式链搜索。

## 12. 插件侧：两种制品与宿主装配 B10

依赖：第 1、8 组可先配制品；最终加载/行为验收依赖第 9–11 组。

- [ ] 12.1 创建 completion fat jar 和 module 制品，显式列出 API/shared/impl-cfir 合并输入，复用现有 publishing helper。
- [ ] 12.2 更新主 settings/目录文档及宿主 Version Catalog/substitution，避免重复打包已有 common/psi/analysis 类。
- [ ] 12.3 更新 base compileOnly/test、product runtimeOnly/test 和 test-support 测试运行时依赖，禁止将测试 plugin.xml 混入产品。
- [ ] 12.4 从当前 base 模块描述符 include 单职责补全 XML，验证所有 class/resource 可加载且只注册一次，不使用不存在的 cangjie-all.xml。
- [ ] 12.5 加入真实产品 contributor/service 接线测试，仿 quick-fix 生产描述符测试模式，随后真正触发并插入。
- [ ] 12.6 分别验源码桥接与发布制品、最终插件 ZIP 的类/XML 唯一性；确认非开发机绝对路径也可解析依赖。
- [ ] 12.7 将平台 API 差异置于 platform 对应目录并验证承诺的平台矩阵，未测平台不得声明兼容。

## 13. 插件侧：并行、降级及性能 B3/B9

依赖：第 2、8、10 组串行正确性；并行未通过前维持关闭。

- [ ] 13.1 增加 dumb/restricted-analysis/no-SDK/cancelled/failure 分流，无索引时只提供约定安全候选，禁止全项目扫描兜底。
- [ ] 13.2 实现阶段耗时、候选量、索引查询和取消统计，不记录完整源码；建立冷/热、小/大项目可复测基线及预算。
- [ ] 13.3 实现独立 Analysis 会话与 section sink 的并行执行器，以稳定顺序归并结果，禁止共享裸会话状态。
- [ ] 13.4 比较串并行候选、排序、取消、异常和增量失效结果，达成性能与隔离准入后才允许开启并行选项。

## 14. 插件侧及跨层最终验收 B11/B12

依赖：前述全部对应项。

- [ ] 14.1 移植适用的 EXIST/ABSENT/NUMBER/NOTHING_ELSE/WITH_ORDER/INVOCATION_COUNT 测试 DSL，源码用仓颉语法，不复制 Kotlin fixture 答案。
- [ ] 14.2 用 host light fixture 验真实 BASIC/SMART、自动/手动、增量修改、after/caret/import/undo，覆盖源码/库与正反候选。
- [ ] 14.3 在 LSP 未启动条件下验 native contributor；回归 Analysis 变更影响的 LSP 方法和真实语义测试，不用协议假实现替代原生验收。
- [ ] 14.4 执行受影响模块窄集后再执行跨层回归，记录命令、提交/文件基线、结果及未覆盖项；修复失败后重新运行对应集合。
- [ ] 14.5 授权运行时，在真实 sandbox 与最终分发插件中验加载、触发、排序、插入、撤销、错误态与平台矩阵，保存可复查记录。
- [ ] 14.6 仅在各准入完成后调整 native/SMART 默认开关，保留独立停用路径；更新责任域和用户文档，逐项确认没有以阶段完成代替整体完成。

## 15. 后续验证命令与完成记录

以下命令仅为**实施阶段待运行**清单，本轮没有执行。主仓库命令须从授权的主仓库工作副本运行；宿主命令须先完成 1.2 的上游路径配置。不为运行命令切回原工作树覆盖用户修改。

先运行现有的窄范围分析测试：

```bash
./gradlew :analysis:analysis-api-cfir:test --tests '*AnalysisApiCfirComponentExecutionTest*'
```

```bash
./gradlew :analysis:low-level-api-cfir:test --tests '*ContextCollectorTest*'
```

新增模块建立后，执行相应测试任务；下面的 completion 模块当前仍是拟新增：

```bash
./gradlew :code-insight:completion:impl-cfir:test
```

宿主测试和产品装配：

```bash
./gradlew :modules:ide:base:test
```

```bash
./gradlew :product:idea-plugin:test
```

```bash
./gradlew :product:idea-plugin:buildPlugin
```

```bash
./gradlew :product:idea-plugin:verifyPlugin
```

受影响 LSP 回归：

```bash
./gradlew :lsp:test --tests '*CangjieSemanticFeatureIntegrationTest*'
```

生成桥接/生成测试必须先在 7.2 定位真实 launcher/task，再记录对应命令；不能把 diagnostics generator 当成所有 API/test 的生成器。平台矩阵需根据项目实际配置逐版本运行，不以一次默认构建代替。

每项验收记录至少包含：任务编号、源码基线、测试类/fixture、完整命令、结果、失败修复记录及仍未覆盖边界。只有新增执行结果满足正反断言后才能勾选任务。
