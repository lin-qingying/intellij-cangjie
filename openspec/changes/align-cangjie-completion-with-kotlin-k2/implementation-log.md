# 实施与验证记录

## 工作副本（2026-10-03）

- 宿主：本工作树 `claude/musing-bun-5ae793`，初始 HEAD `48c416ddf6a12162dc54422ea00f04106ba9810f`。
- 上游：`D:/code/intellij/cangjie/.claude/worktrees/completion-k2-musing-bun`，分支 `claude/completion-k2-musing-bun`，初始 HEAD `b10638242d4ad36878350c4e58154542a45e19f7`。
- 主检出上的 7 个已修改文件未迁移、未覆盖；实现不写入主检出。
- 原计划、源码指纹保持为实施前证据；本记录用于跟踪新的执行结果。未运行项目不得标记已验证。

## 1.1 源码基线复核

2026-10-03 使用 Python `pathlib`/`hashlib.sha256` 逐项读取 `source-baseline.json` 的 85 个条目，按 `roots` 映射核对实际内容。结果：**85/85 文件存在且 SHA-256 一致，0 项漂移**。主检出及宿主 HEAD 均与设计相同。两份 Kotlin 参考包含在 85 项指纹检查中。此结果仅确认设计依据未漂移，不证明功能已通过测试。

## 1.2 上游根路径配置

修改 `settings.gradle.kts`：

- 优先读取 `cangjie.upstream.root` Gradle 属性，其次 `CANGJIE_UPSTREAM_ROOT` 环境变量，默认 `..`。
- 相对路径以宿主 settings 目录解析；校验选中上游的 `settings.gradle.kts` 存在。
- 复合构建和本地 `build/repo` 使用同一上游根，不嵌入本机路径。
- 同步 `docs/architecture-host-plugin.md` 的配置契约。

已执行（宿主工作树）：

```bash
./gradlew help -Pcangjie.upstream.root=D:/code/intellij/cangjie/.claude/worktrees/completion-k2-musing-bun --offline --console=plain
```

结果：**BUILD SUCCESSFUL**（1m 38s，19 tasks executed），确认绝对路径可配置。日志：会话后台任务 `bz8858yoj`。该命令只验证 settings/build logic 配置，不是 Analysis 或 completion 编译测试。

追加验证（2026-10-03，日志任务 `btpalruap`）：

```bash
CANGJIE_UPSTREAM_ROOT=../../../../.claude/worktrees/completion-k2-musing-bun ./gradlew help --offline --console=plain
```

结果：**BUILD SUCCESSFUL**（4s），证明不依赖绝对开发机路径。

```bash
./gradlew help -Pcangjie.upstream.root=./missing-upstream-for-validation --offline --console=plain
```

结果：按预期 **BUILD FAILED**（1s），错误为 `Cangjie upstream settings.gradle.kts not found ... Set -Pcangjie.upstream.root=<upstream-checkout> or CANGJIE_UPSTREAM_ROOT.`，未继续进入下游构建。

## 1.3 / 1.5 消费矩阵

见 [消费矩阵](consumer-matrix.md)：25 个固定 contributor、chain 与 command-completion 边界、旧 API 调用者与兼容策略、以及本机实测的 SDK 制品归属。

## 4.3 / 4.4 签名连续替换与变量种类

改动：

- 新增 `cfir/cfir-cones/.../substitution/CfirChainedSubstitutor.kt`：顺序应用两次替换，对齐 Kotlin `ChainedSubstitutor`。
- `CaCfirSubstitutedSignatureModel.kt`：函数与变量签名不再对二次非空替换抛错；改为链式替换，并按 substitutor 参与 `equals`/`hashCode`（此前替换前后签名恒等，无法区分不同实例化）。
- `CaCfirSignatureModel.kt`：`renderVariableSignature` 放宽为 `CfirCallableSymbol`，property 不再因强转 `CfirVariableSymbol` 失败。

执行（上游工作树）：

```bash
./gradlew :analysis:analysis-api-cfir:test --tests '*AnalysisApiSignatureExecutionTest*' --offline --console=plain
```

结果：**PASS**（`chainedFunctionAndVariableSignatures`）。覆盖顶层泛型函数 `T -> U -> User` 顺序替换、反序不合并、prop/field/局部变量三类替换、空替换返回自身、声明身份与 PSI 一致。

夹具 `analysis/analysis-api-cfir/testData/signatures/chainedFunctionAndVariableSignatures.cj` 已用官方 `cjc 1.1.3`（`cangjie-sdk-windows-x64-1.1.3/cangjie/envsetup.sh`）验证 `--output-type=staticlib` 成功，仅有 unused-variable 警告。

## 字段成员缺失缺陷：已修复并加回归锁定

上一轮定位到：`CfirClassDeclaredMemberScope`、`CfirExtendMemberScope`、`CfirClassSubstitutionScope` 都只把变量放进索引并经 `processCallablesByName` 透出，没有覆写 `processVariablesByName`；而 Analysis 的 `getCallableSymbols` 走的正是后者。三处补齐后症状仍在，继续沿链下探找到真正的包装层：**`CfirClassUseSiteMemberScope`** —— `CaType.scope` 实际落到的就是它，同样只覆写了 callable、属性与名称集合。补上其 `processVariablesByName`（复用 `processCallablesByName` 的可见集合，保证两者完全一致）后，字段候选出现。

补齐字段后共享 `memberScope` 套件立刻暴露第二个缺口：**`CaCfirFieldSymbol.createPointer` 直接抛 `Field symbol cannot create a stable pointer`**，成员作用域一旦真的暴露字段就无法被渲染。已按 `CaCfirMemberFunctionSymbolPointer` 的形状实现 `CaCfirMemberFieldSymbolPointer`（owner 指针 + 字段短名，从 owner 的声明成员作用域按名恢复；找不到返回 `null` 不伪造符号），并在字段符号侧改为真实创建指针——缺 owner 类标识或 owner 不是声明容器时如实报错。

回归锁定：共享夹具 `analysis/analysis-api/testData/components/scopeProvider/memberScope/memberScopeQueries.cj` 此前**只含函数**，从未覆盖字段。现补入 `public var field` 与 `public let state`，并为声明成员作用域加入 `field`/`state` 的可用名与按名查询指令。golden 用框架自带的 `-Dupdate.test.data=true` 重生成，`MemberScope` 渲染结果现在包含 `CaCfirFieldSymbol` 条目。use-site member scope 的 `field`/`state` 指令暂未加入，原因记录在夹具注释中。

```bash
./gradlew :analysis:analysis-api-cfir:test --tests '*MemberScopeTestGenerated*' \
  --tests '*DeclaredMemberScopeTestGenerated*' -Dupdate.test.data=true --offline --console=plain
./gradlew :analysis:analysis-api-cfir:test --tests '*ScopeTestGenerated*' \
  --tests '*MemberScopeTestGenerated*' --tests '*DeclaredMemberScopeTestGenerated*' \
  --tests '*CombinedDeclaredMemberScopeTestGenerated*' --tests '*TypeScopeTestGenerated*' \
  --tests '*AnalysisApiCfirComponentExecutionTest*' \
  --tests '*CfirLocalScopeCompletionSectionTest*' --tests '*CfirMemberCompletionSectionTest*' \
  --tests '*CfirTopLevelCompletionSectionTest*' --offline --console=plain
```

结果：**BUILD SUCCESSFUL，79 tests / 0 failures**。字段成员缺陷修复并被共享套件锁定；`CfirMemberCompletionSectionTest.memberCandidates` 随之转绿。

字段指针的补齐同时解除了 10.2 的一个硬前置：候选快照要「分析结束后按指针重新进入分析」，此前字段成员根本没有可用指针。

## 9.2 成员与 extend 候选区段（通过）

`impl-cfir` 新增 `CfirMemberCompletionSection`（优先级 20）：候选来自 Analysis 的类型作用域与 extend 提供者；每个候选先过 use-site 可见性检查，extend 成员先过适用性检查。`Unknown` 一律视为「可能适用/可能可见」——把未判定项一起丢弃会让补全缺失合法候选。

```bash
./gradlew :code-insight:completion:impl-cfir:test --tests '*CfirMemberCompletionSectionTest*' --offline --console=plain
```

结果：**3/4 PASS**（可见成员出现、private 过滤、前缀过滤、非成员访问位置不产出成员候选通过；`memberCandidatesIncludeExtend` 仍失败，只看到 `[MEMBER]`，没有任何 `EXTEND_MEMBER`）。

> 更正：本节此前记录过「4/4 PASS」，那是**错误结论**。当时的命令行同时带了两个 `--tests` 过滤，其中成员区段用例未真正执行，Gradle 因另一个过滤命中而整体成功。此后单独运行确认 extend 用例仍失败。9.2 已撤回勾选。教训：一次运行里混用多个 `--tests` 时必须核对 XML 中实际执行了多少用例，不能只看 BUILD SUCCESSFUL。

过程中修掉一处已确认缺陷（另一处未解决）：

1. **字段成员缺失**：见上一节，根因是四层作用域都没覆写 `processVariablesByName`，实际落点是 `CfirClassUseSiteMemberScope`。连带补齐字段稳定指针。
2. **extend 成员被适用性检查全部过滤（仍未解决）**：适用性检查此前通过 `extendSymbol.psi as? CjExtend` 反查 PSI 再推进阶段，而区段用的是 `getExtendSymbols(classId)` 的 **provider 派生** extend 符号——这类符号可能没有 PSI，推进无效，`extendedTypeRef.coneTypeOrNull` 恒为 `null`，判定退化为 `ReceiverMismatch`/`Unknown`。已改为直接对 CFIR 元素调用 `lazyResolveToPhase(CfirResolvePhase.TYPES)`（5.1/5.2 用例通过），但区段侧 extend 成员**仍未出现**，说明还有第二处原因：可能是 `getExtendSymbols` 对同文件 extend 返回空、适用性结论仍为否定、或 extend 成员的作用域过滤过严。未继续定位。

Analysis 侧合并窄集：**BUILD SUCCESSFUL，269 tests / 0 failures**（作用域上下文、可见性、extend 适用性、期望类型与其生成套件、签名、副本分析、dangling 生成用例、文件/声明/组合/类型作用域套件、既有候选三态执行测试、三个补全区段测试）。

## 9.5 关键字与声明名候选区段（部分通过）

`impl-cfir` 新增 `CfirKeywordCompletionSection`（优先级 5，最先执行）：关键字是语言语法事实、声明名是包内已有符号的拼写，两者都**不从作用域取**——从作用域取会让关键字永远缺席或让声明名脱离可见性。

设计上的关键约束已落到代码：`this` 只在位置上下文确实存在隐式接收者时提供，缺失即不提供。

```bash
./gradlew :code-insight:completion:impl-cfir:test --tests '*CfirKeywordCompletionSectionTest*' --offline --console=plain
```

结果：**4/4 PASS**（已核对 XML 中实际执行 4 个用例）：函数体位置给 `return`/`let`、成员访问位置给 `this`、**无接收者位置不给 `this`**（缺席断言）、声明名位置给 `func` 且只给关键字、任何位置都不出现 Kotlin 专属关键字 `suspend`/`companion`/`by`/`out`/`reified` 等。

过程中发现并规避一个真实递归缺陷：最初在**声明名位置**也去取导入作用域以建议类型名，实测触发 `StackOverflowError`——在声明标识符上取导入作用域会与正在解析的声明互相递归。已把类型名建议限制在类型位置，并在代码注释与测试 KDoc 中写明该边界。

因此 9.5 **不勾选**：关键字侧完整，声明名/类型建议侧只覆盖类型位置。

## 9.3 顶层与导入候选区段（通过）

`impl-cfir` 新增 `CfirTopLevelCompletionSection`（优先级 30），候选来自 Analysis 的**导入作用域上下文**：该上下文已按编译器顺序组合本文件顶层声明、同包成员、显式导入（含别名）与语言默认导入。按 PSI 声明列表自行拼候选会丢掉导入别名与来源优先级，也无法区分「已导入」与「需要导入」。已导入候选权重高于需导入候选——导入成本是排序的一部分。

测试 `CfirTopLevelCompletionSectionTest`（4 个用例 + 4 个编辑态夹具，夹具的未解析标识符经 cjc 确认为语义错误而非语法错误）：

```bash
./gradlew :code-insight:completion:impl-cfir:test --tests '*CompletionSectionTest*' --offline --console=plain
```

结果：**BUILD SUCCESSFUL（8/8，含 9.1 的 4 个）**。覆盖顶层声明可见、前缀过滤、同名重载保留、非成员访问位置前提成立。

过程中修掉的一个真实缺陷：顶层 callable 候选最初不渲染签名，`tailText` 为空串，去重键退化成「显示名」，**同名重载被合并成一个候选**——正是设计禁止的「按 label 去重」。已改为在分析内渲染公开签名视图作为尾文本，签名同时承担身份区分。

## 9.1 局部作用域候选区段（部分通过，缺口已定位）

`impl-cfir` 新增 `CfirLocalScopeCompletionSection`（优先级 10）与 `CfirCompletionService`：候选来自 Analysis 的位置作用域上下文而非 PSI 祖先遍历；签名渲染在**分析内**完成，快照离开会话后不持有符号或类型。成员访问与 import 位置不使用词法候选。

测试 `CfirLocalScopeCompletionSectionTest`（4 个用例 + 4 个夹具，`code-insight/completion/impl-cfir/testData/sections`，夹具经官方 cjc 1.1.3 编译通过）：

```bash
./gradlew :code-insight:completion:impl-cfir:test --tests '*CfirLocalScopeCompletionSectionTest*' --offline --console=plain
```

结果：**BUILD SUCCESSFUL（4/4）**，但其中两条断言固定的是**已知缺口**而非目标行为：

- 函数参数 `param` 可见、前缀过滤正确、快照脱离会话后仍可重复读取、另一函数内的局部不泄漏 —— 这四条是**已验证通过**的。
- **块内 `let` 局部 `local` 仍不可见**，测试显式断言其不可见并注明底层修复后应改为断言可见。这与 3.x 记录的「块内局部声明未进入解析塔快照」是同一个 LL 缺陷，在补全区段上表现为局部候选缺失。

因此 9.1 **不勾选**：目标行为（局部声明可见）尚未成立。

过程中修掉的一个真实缺陷：区段最初用 `scope.callables(emptySet())` 枚举候选，**空名称集合只会返回空结果**，导致所有局部候选消失；已改为 `callables { true }` 名称过滤器枚举。

## 8.4 dummy 修正（实现完成，产品级验证仍被平台夹具阻塞）

`impl-shared` 新增 `CaCompletionDummyIdentifierProvider`：平台已把 `IntellijIdeaRulezzz` 插进**文件副本**，但这串文本在仓颉语法里通常不是合法表达式（未完成调用 `toDummy`、未闭合实参列表），会让解析与作用域解析失败——表现为**候选为空且不报任何错**。实现按位置形态把光标处表达式替换为语法合法的占位表达式（调用类位置用可调用占位符，类型/声明名等位置保持裸标识符以免改变候选形态），并排除原始字符串（不插值）。只做仓颉需要的形态，未复制 Kotlin 的 KDoc、`$name` 或尾随 lambda 规则。

平台入口 `CaCangJieCompletionContributor.fillCompletionVariants` 已改为**先做 dummy 修正再调用服务**，请求的位置、前缀与替换区间全部来自修正后的副本；`offset` 单独保留编辑器偏移并在 KDoc 说明与 PSI 偏移不可混用。

```bash
./gradlew :code-insight:completion:impl-shared:compileKotlin --offline --console=plain   # BUILD SUCCESSFUL
```

产品级验证（`CangJieCompletionRegistrationTest`）当前**仍失败**，但失败原因已从「候选为空」变成平台夹具层问题：

```
Invalid PSI Element: LeafPsiElement because: different providers:
com.intellij.psi.DummyHolderViewProvider{ vFile=LightVirtualFile: \DummyHolder ... }
```

平台把 `DummyHolder` 而非真实仓颉文件交给了 contributor，说明该轻量夹具下 `CompletionParameters` 未绑定到 `CjFile`。这是 14.2 的真实端到端验收要解决的问题（真实产品中由 IDE 编辑器提供绑定文件），当前未定位到根因，**不猜测修复**。

因此 8.4 与 12.5 仍不勾选：实现已完成，但端到端候选产出未被证明。

## 12.5 产品级补全接线验证（部分通过，候选产出被 8.4 阻塞）

新增 `CfirCompletionServiceProvider`（项目级服务，首次访问时装入注册表）：上游实现是否随插件分发成为唯一装配开关，宿主不需要知道任何内部区段。产品测试 `CangJieCompletionRegistrationTest`（宿主 `product/idea-plugin`，3 个用例）。

```bash
./gradlew :product:idea-plugin:test --tests '*CangJieCompletionRegistrationTest*' \
  -Pcangjie.upstream.root=D:/code/intellij/cangjie/.claude/worktrees/completion-k2-musing-bun \
  --offline --console=plain
```

结果：**3 个用例中 1 PASS / 2 FAIL**。

- **PASS** `testCompletionServiceIsAvailableInProduct`：产品环境能取到上游补全服务，证明描述符注册、服务提供者与制品装配在真实产品 classpath 中成立。
- **FAIL** 两个候选用例：平台补全不再报 PSI 错误，但产出候选为**空列表**。

过程中修掉三个真实缺陷：

1. **模块命名冲突**：`:code-insight:completion:api` 与既有 `:code-insight:api` **叶子名相同**，Gradle 在复合构建依赖图中把两者折叠为同一项目（`project ':code-insight:completion:api' -> project ':code-insight:api'`），导致宿主测试编译期看不到 `CaCangJieCompletionService`。已重命名为 `:code-insight:completion:contracts` 并同步 settings、module-catalog、README、两种制品与两个实现模块的依赖。
2. **dummy 位置是叶子错误元素**：平台插入 dummy 标识符后 `parameters.position` 是 `LeafPsiElement`，直接强转 `CjElement` 会触发平台 PSI 断言。已改为向上取最近的仓颉元素作为分析锚点。
3. **PSI 偏移与文档偏移混用**：轻量夹具中二者属于不同坐标系，混用产生 `Range [94, 21) out of bounds`。已把替换区间与前缀截取统一到 PSI 偏移，`offset` 保留编辑器偏移并在 KDoc 说明两者不可混用。

**剩余阻塞**：候选为空是 **8.4（dummy 标识符与位置修正）尚未实现**的直接后果——平台插入的 dummy 标识符仍在分析位置里，作用域上下文因此拿不到局部候选。在 dummy 修正落地前，端到端候选产出不能声称通过，因此 12.5 与 8.4 均不勾选。

## 8.7 生产 XML 接线（接线与宿主编译已验证，运行期触发未验证）

上游新增生产描述符 `code-insight/completion/impl-cfir/resources/META-INF/code-insight/cangjie-code-insight-completion.xml`，只注册**单职责入口** `CangJieCfirCompletionContributor`（继承平台 `CompletionContributor`，从项目级 `CaCangJieCompletionServiceRegistry` 取服务）。内部区段由服务显式列表组织，没有为每个区段增加扩展点。

宿主 `modules/ide/base/src/main/resources/org.cangnova.cangjie.ide.base.xml` 增加一行 `xi:include`。该描述符同时被产品 `plugin.xml` 与测试宿主聚合，因此接线对产品与测试环境一致生效。

```bash
./gradlew :code-insight:completion:impl-cfir:compileKotlin \
          :code-insight:completion:impl-cfir:processResources --offline --console=plain   # BUILD SUCCESSFUL
./gradlew :modules:ide:base:compileKotlin \
          -Pcangjie.upstream.root=D:/code/intellij/cangjie/.claude/worktrees/completion-k2-musing-bun \
          --offline --console=plain                                                       # BUILD SUCCESSFUL (11m13s)
```

宿主编译结果证明：制品坐标、substitution、compileOnly/runtimeOnly 依赖与描述符 include 路径**在真实复合构建中成立**（225 tasks executed）。

运行期触发与候选产出见上方 12.5：服务装配已验证通过，候选产出被 8.4 的 dummy 修正阻塞。

## 8.5 补全位置分类（通过）

`impl-shared` 新增 `CaCompletionPositionContext` / `CaCompletionPositionKind` / `CaCompletionPositionContexts`：只判定位置**形态**，不产出候选、不做可见性判断。仓颉特有形态（命名实参、CDoc、包名）单独登记，未按 Kotlin 的 `when`/trailing lambda 直接映射。

分类实现中三个实测得出的判定约束：

- 限定表达式只有**光标落在选择器一侧**才是成员访问；落在接收者一侧是普通位置。
- 初始化槽位只看**直接父节点**：`CjNamedFunction` 本身也是 `CjDeclarationWithInitializer`，沿祖先链上溯会把整个函数体误判成初始化位置。
- 成员访问判定必须**穿过 `CjContainerNode`**：条件与分支体常挂在容器之下。

测试 `CaCompletionPositionContextTest`（3 个用例，`code-insight/completion/impl-shared/test`）覆盖成员访问两侧的区分、函数体位置与 import 位置。

```bash
./gradlew :code-insight:completion:impl-shared:test --tests '*CaCompletionPositionContextTest*' --offline --console=plain
```

结果：**BUILD SUCCESSFUL（3/3）**。测试基建依赖 `:tests:test-infrastructure` 已加入 `impl-shared`。

## 8.1 / 8.2 / 8.3 / 8.6 补全模块骨架与调度（骨架已编译，行为未验证）

建立三个上游模块并接入 `settings.gradle.kts`、`docs/module-catalog.md`、`code-insight/README.md`：

- `:code-insight:completion:contracts`：`CaCangJieCompletionService`（跨模块唯一服务契约）、`CaCompletionRequest`（只保存 PSI/区间/计数，**不持有会话、符号、类型或分析序列**）、`CaCompletionSnapshot`（不可变展示数据）、`CaCompletionItemKind`、`CaCangJieCompletionServiceRegistry`（项目级注册表）。
- `:code-insight:completion:impl-shared`：`CaCompletionSection` / `CaCompletionResultSink` / `CaCompletionRunner` 与 `CaSerialCompletionRunner`；平台入口基类 `CaCangJieCompletionContributor`；平台参数翻译 `CaPlatformCompletionRequest`。
- `:code-insight:completion:impl-cfir`：`CfirCompletionSection` 基座（分析内完成语义渲染，只推快照）。
- 两种制品：`cangjie-frontend-code-insight-completion-for-ide`（fat jar，显式合并三模块）与 `-module`（源码桥接）。

设计约束在代码中被强制表达：

- 执行优先级（`executionPriority`）与展示权重分离；区段只推快照。
- 串行是唯一启用路径，并行需先过会话隔离/确定顺序/取消/等价四项准入。
- 区段**不得吞异常后返回空批次**：空结果与失败必须可区分，否则真实缺陷会伪装成「没有候选」。
- 平台入口在服务未注册时**不产出候选**，明确暴露「未接入」而不是用词补全冒充语义补全。
- 前缀由源码按光标位置自行截取，不直接采用平台 prefix：平台不同入口提供的 prefix 可能为空，直接采用会让同一位置在不同触发方式下得到不同替换区间。

```bash
./gradlew :code-insight:completion:api:compileKotlin \
          :code-insight:completion:impl-shared:compileKotlin \
          :code-insight:completion:impl-cfir:compileKotlin --offline --console=plain
```

结果：**BUILD SUCCESSFUL**。

```bash
./gradlew validateDocumentation --offline --console=plain
```

结果：**BUILD FAILED，16 处违规**。在基线工作树 `baseline-b1063824`（detached `b10638242`，无本次改动）执行同一任务得到**完全相同的 16 处违规**（`docs/module-catalog.md: missing Gradle modules :compiler:cli, :compiler:cli:cli-base` 以及工作树缺少相邻 `deveco`/`intellij-ide` 目录导致的链接校验）。新增的 completion 模块**未**出现在违规列表中，说明目录文档条目正确且未引入新违规。

**8.1 尚未完成**：模块已建且可编译，但生产 XML 接线（8.7）、实际候选生成与端到端补全均未实现，按设计「骨架不算功能完成」，因此 8.1–8.6 暂不勾选。

## 5.3 use-site 可见性适配（通过）

`CaCfirVisibilityChecker` 删除自维护的 public/internal/private/protected 分支，改为构造 `CfirAccessContext` 委托编译器唯一的 `CfirAccessibilityChecker`：

- 传入服务需要的完整 use-site 事实：使用点文件、外围声明链、接收者类型（当前 Analysis 侧未提供显式 receiver，保留为 `null` 并在 KDoc 说明）、查找来源。
- 按声明种类选择 `checkCallable` / `checkClassLike` 与 `CfirAccessKind`（class-like → TYPE，extend → EXTEND，字段 → NAMED_VALUE，其余 → CALLABLE）。
- **唯一保留在本层的规则是 `Visibilities.Local`**：它是词法可见时机问题，编译器服务按 `else -> false` 处理，不表达局部声明的时间边界。该规则连同删除的三个辅助函数都在 KDoc 中写明原因。

测试 `AnalysisApiCfirUseSiteVisibilityTest`（3 个用例 + 3 个夹具，`analysis/analysis-api-cfir/testData/components/useSiteVisibility`）：private 字段在其它类型不可见、在 owner 内部可见、internal 成员同包可见。反例夹具经官方 cjc 1.1.3 确认报 `can not access field 'secret'`，与本仓判定一致。

```bash
./gradlew :analysis:analysis-api-cfir:test --tests '*AnalysisApiCfirUseSiteVisibilityTest*' --offline --console=plain
```

结果：**BUILD SUCCESSFUL**。

合并窄集：**229 tests / 0 failures**。

过程中一次合并运行出现 `CfirIdeNormalAnalysisCodeFragmentModuleTypeScopeTestGenerated > testTypeScopeQueries` 失败（`Symbol was not restored: CaCfirConstructorSymbol`）。单独重跑该套件通过，重跑合并窄集也通过，因此判定为**同 JVM 内跨套件缓存/顺序相关的偶发**，不是本次改动的确定性回归。该偶发尚未定位根因，已记为待查项。

## 5.1 / 5.2 extend 候选适用性 A4（通过）

新增公开契约 `analysis-api/.../completion/CaCompletionExtensionCandidateChecker.kt`：

- `CaExtensionApplicabilityResult` 四态：`Applicable(substitutor)`、`ReceiverMismatch`、`ConstraintUnsatisfied`、`Unknown`。
- KDoc 明确它与 `CaCompletionCandidateStatus` 三态**不是超集关系**：三态回答「名字能否直接用/是否需导入/是否不可见」，本结论回答「该 extend 在此 receiver 上是否成立」。一个候选可以完全可见但不适用。
- `Unknown` 的语义被显式规定：**不等于不适用**，消费方不得据此过滤。

实现 `CaCfirCompletionExtensionCandidateChecker`（analysis-api-cfir），并按 A9 联动 `CaSession` / `CaBaseSession` / `CaCfirSession` 完成装配。实现要点：

- 放行只用 `findExtendDeclarationSubstitution`（在 receiver 上界与直接父类型链上匹配目标模式**并**校验 extend 约束）；失败分类才用 `createExtendDeclarationSubstitutionForConstraintDerivation` 区分「目标不匹配」与「约束不成立」。绝不用宽松入口放行。
- **必须先把 extend 声明推进到 `CfirResolvePhase.TYPES`**：目标类型是 `CfirUserTypeRefImpl` 惰性引用，未推进时 `coneTypeOrNull` 为 `null`，所有匹配都会退化成 `Unknown`。这是实测定位到的关键前置条件。
- 接收者为错误类型/问号类型/存根类型时返回 `Unknown`，既不判不匹配也不判适用。
- compiler 替换结果不保证暴露类型参数映射，因此公开投影统一为 `CaCfirGenericSubstitutor`，KDoc 写明调用方不能据此读回实例化结果。

测试 `AnalysisApiCfirExtensionApplicabilityTest`（4 个用例 + 4 个夹具，`analysis/analysis-api-cfir/testData/components/extensionApplicability`）：完全实例化 extend 适用、泛型 extend 适用并携带有效替换器、目标类型不匹配给出确定的 `ReceiverMismatch`、非 extend 符号返回 `Unknown` 且不影响同点适用性。夹具中两个反例为**语义错误**（`'unwrap' is not a member of class 'Crate'`、`undeclared identifier`），已确认不是语法错误，符合「语法错误属解析测试」的约定。

```bash
./gradlew :analysis:analysis-api-cfir:test --tests '*AnalysisApiCfirExtensionApplicabilityTest*' --offline --console=plain
```

结果：**BUILD SUCCESSFUL**。含 A4 的合并窄集：**222 tests / 0 failures**（新增 extend provider 套件回归一并通过）。

## 6.x 期望类型 A7（通过）

`CaCfirExpressionTypeProvider.expectedType` 扩充为按约束来源确定度排序的链路：调用实参/return（既有）→ 显式类型初始化器、赋值右侧、命名参数默认值 → `if`/`while` 普通条件 → 带 `else` 的 `if` 分支与 `match` 分支块 → 不完整调用的候选恢复。

关键实现约束（均经测试固定）：

- `if` 的条件、分支体等常挂在 `CjContainerNode` 之下，必须穿过容器再比对槽位，否则会漏掉确定存在的期望类型。
- 分支结果传播在遇到「约束来源」时终止：初始化器声明类型、命名参数声明类型、`return` 所属函数返回类型；块非末项、无 `else` 的 `if`、无外部约束的 `match` 分支一律 `null`。**不复制 Kotlin「无外部期望类型时取兄弟分支实际类型」的策略**，仓颉在这些位置按最小公共父类型求值。
- 未标注类型的声明属于推导方向，不能把初始化器类型当作期望类型。
- 候选恢复只使用 `CaCallInfo.calls`（成功调用或错误调用的 `candidateCalls`），按 `CaFunctionCall.valueArgumentMapping` / `CaEnumConstructorCall.payloadArgumentMapping` 取类型；任一候选缺映射、含错误类型/未定类型变量，或候选间 `semanticallyEquals` 不一致时返回 `null`。

夹具与生成：共享基类 `AbstractExpectedExpressionTypeTest` 增加 `<expr>…</expr>` 选择定位（无选择时仍用 caret，保持既有 `propertyInitializer` 的 callee 定位不变）。新增合法夹具 8 个并执行真实生成任务：

```bash
./gradlew :analysis:analysis-api-cfir:generateTestGeneratorTests --offline --console=plain   # BUILD SUCCESSFUL
./gradlew :analysis:analysis-api-cfir:test --tests '*ExpectedExpressionTypeTestGenerated*' --offline --console=plain
```

结果：**98 tests / 0 failures**（7 种模块配置 × 14 个用例）。所有新夹具均经官方 cjc 1.1.3 验证可编译；`ifBranchWithoutElse` 最初写成 `let chosen: User = if (flag) { … }`，被官方编译器拒绝（无 `else` 的 `if` 为 `Unit`），已改为语句位置形式。

错误态恢复测试 `AnalysisApiCfirExpectedTypeRecoveryTest`（4 个用例 + 4 个编辑态夹具）：唯一候选恢复 `completion/expectedtype/Alpha`；重载参数类型不一致、无保留候选、无实参表达式三种情况均返回 `null`。

窄集合并回归：**BUILD SUCCESSFUL，217 tests / 0 failures**（期望类型生成套件 + 恢复测试 + 签名 + 作用域 + 副本分析 + 70 个 dangling 生成用例 + 文件/类型作用域生成套件 + 既有候选三态执行测试）。

## 2.x 副本分析与模式控制（部分通过）

已落地 `analyzeCopy`、按文件/线程隔离且可嵌套的模式覆盖（finally 恢复）、provider 消费覆盖、`unwrapCopy` 统一副本来源，以及 `AnalysisApiDanglingFileExecutionTest`（6 个用例、6 个夹具）。

窄集（上游工作树）：

```bash
./gradlew :analysis:analysis-api-cfir:test \
  --tests '*AnalysisApiDanglingFileExecutionTest*' --tests '*ScopeContextExecutionTest*' \
  --tests '*AnalysisApiSignatureExecutionTest*' --tests '*DanglingFileCollectDiagnosticsTestGenerated*' \
  --tests '*FileScopeTestGenerated*' --tests '*TypeScopeTestGenerated*' \
  --tests '*AnalysisApiCfirComponentExecutionTest*' --tests '*ImportGroupReference*' --offline --console=plain
```

结果：**BUILD SUCCESSFUL，119 tests / 0 failures**（含 70 个 dangling 生成用例、文件/类型作用域生成套件、既有候选三态与导入计划执行测试）。

### 过程中发现并修复的回归

初次实现把 `AbstractDanglingFileCollectDiagnosticsTest` 改成「仅在 `IGNORE_SELF_MODE` 时设置 `originalFile`」（对齐 Kotlin 参考），使 3 个夹具改走 PREFER_SELF，结果 21 个生成用例失败（`getNotNullValueForNotNullContext` Failed requirement）。已核对 `b10638242` 基线全部通过，确认是本次引入。处理：回退该行为并在 KDoc 记录原因与恢复条件。

同时回退 `CaCfirSessionProvider` 中「不稳定副本绕过 Analysis 会话缓存」的改动：绕过并不能解决失效问题，还会触发同一 LL 缓存缺陷；保持模块缓存不变，并在代码注释说明修复必须落在 LL 的副本失效链路上。

### 已知缺口（2.4 / 2.5 未完成）

1. **dangling 副本 PREFER_SELF 非局部解析返回 `null`**：副本内顶层声明在 PREFER_SELF 下不可见；IGNORE_SELF 正确落到原件。这是低层 dangling PREFER_SELF 路径缺陷，不是 Analysis 投影问题。
2. **副本 PSI 改动不触发会话失效**：修改副本后 Analysis 会话与指针继续复用旧快照（指针对应到原件函数）。Kotlin 通过让不稳定副本绕过上层缓存解决，但仓颉侧绕开会撞上第 1 条的 LL 缓存缺陷。
3. 本测试环境会把文档修改同步提交到 PSI，无法构造真正的「未提交文档」状态；用例改为验证「副本文本取自当前文档」与「analyzeCopy 不回写原文件」。

## 3.x 位置与导入作用域（部分通过）

新增公开契约 `analysis-api/.../components/CaScopeContext.kt`（`CaScopeContext`/`CaScopeWithKind`/`CaScopeKind`/`CaImplicitReceiver`）、`CaScopeProvider` 上半新增 `scopeContext(position)`、`importingScopeContext`、`asCompositeScope`、`compositeScope`，以及 CFIR 侧 `CaCfirScopeContext`、`CaCfirCompositeScope` 与 provider 实现。

```bash
./gradlew :analysis:analysis-api:compileKotlin --offline --console=plain     # BUILD SUCCESSFUL
./gradlew :analysis:analysis-api-cfir:compileKotlin --offline --console=plain # BUILD SUCCESSFUL
./gradlew :analysis:analysis-api-cfir:test --tests '*ScopeContextExecutionTest*' --offline --console=plain
```

结果：**4/4 PASS**（`lexicalScopeContextAtPosition`、`overloadsKeepIdentity`、`memberScopeExposesImplicitReceiver`、`importingScopeContextIsIndependentFromFileScope`）。4 个夹具 `.cj` 全部经官方 cjc 1.1.3 编译通过。

实现要点：

- 解析塔快照只含词法层与隐式接收者，不含文件级查找层；`scopes` 因此为「解析塔层（倒序，高优先级到低优先级）+ 文件级层」。实测 kinds 为 `[LOCAL_SCOPE, LOCAL_SCOPE, FILE_SCOPE, PACKAGE_MEMBER_SCOPE]`，优先级单调。
- 无 import 声明的文件在 IMPORTS 阶段没有绑定记录，直接调用 `createFileLookupScopes` 会抛 `File import bindings are missing`。实现按 `importBindingStore.getBindings(file) != null` 分支：无绑定时只暴露文件顶层声明、包成员与内建类型，不退回 provider 现场重放导入。
- 隐式接收者剔除 `producesInapplicableCandidate()` 的不可用接收者；权限判定仍由可见性组件在使用点给出。

### 已知缺口（3.4 / 3.6 未完成）

1. **块内局部声明未进入解析塔快照**：在 `let localValue = value` 之后的位置，两层 `LOCAL_SCOPE` 名称集合分别为空与只含参数，`localValue` 不可见。测试以显式断言记录该现状，底层修复后须改为正例断言。
2. **同名重载被判为同一符号**：`CaCfirSymbolRelationProvider.isEquivalentTo` 依赖 `publicSymbolCacheKeyOrNull`，非局部 `CfirNamedFunctionSymbol` 的键只含 `callableId`（包名 + 短名），不含参数列表，两个重载因此等价。该缺陷同时影响既有三态 `checkCompletionCandidate` 的去重。本次的 `CaCfirCompositeScope` 改用声明 PSI 去重以绕开，但**符号身份模型本身需要单独修复**，不得靠调用方规避。

`3.4`（static/instance 成员查询）未实现且未加入公开接口，避免暴露无法兑现的契约。

## 第 10 组续作：Lookup / 排序 / 过滤 / 插入 / 导入（2026-10-04）

前会话在修复 `CaImportPlanApplier` 编译错时被推理网关错误中断；本次从该断点接续，完成第 10 组的实现接线与首批测试。

### 断点修复

- `CaImportPlanApplier.kt`：类体内的 `private const val NEW_LINE` 违反 Kotlin 规则（`const` 只能位于顶层/对象/伴生对象），且 `0x0A` 是 `Int` 而非 `Char`；移到文件顶层并改 `'\n'`。三模块编译（含测试源集）恢复全绿。
- 同文件：`insertImport` 在文档缺失时静默返回，但 `apply` 仍把路径记入 `added`——报告会声称「已写入」而文档未变，把基础设施错误伪装成成功。改为显式抛错（调用方必须传编辑器中的文件）。

### 接线（此前只有契约与散件，未接入调用链）

- `CaCangJieCompletionContributor.toLookupElement` 改为走 `CaLookupElementFactory.create`：图标、尾文本、插入处理器、平台优先级与快照回挂由此统一。
- `CfirCompletionService.complete` 固定「按身份去重 → 期望类型过滤 → 按分析期权重稳定排序」；过滤器注入式（默认 `CfirExpectedTypeCompletionFilter`）。去重放在过滤前（类型位置的类型建议同时来自关键字与顶层区段），排序放在过滤后（过滤会按匹配结论重写权重）。
- documentStamp 全链路：`CaCompletionRequest.documentStamp`（取**原始文件**修改戳，`caCompletionRequestFrom` 捕获；分析副本的戳与用户文档无关）→ 四个区段写入快照 → `CaInsertionValidator` 比对；`CaCompletionInsertion.documentStamp` 由 `Int` 改为 `Long`（平台修改戳是 `Long`，截断会产生比较假阳性）。`CaTestCompletionRequest` 同步补覆写。

### 过程中修掉的真实缺陷

1. **平台 `LookupElementBuilder` 在本版本不可变**（javap 实测：字段全 `final`，`with*` 走 `copyPresentation()` + `cloneWithUserData(...)` 返回新实例）。工厂把 `withTailText`/`withTypeText` 当语句调用、丢掉了返回值——**尾文本与类型文本在生产代码里静默丢失**，弹窗里同名重载长得一模一样。已改为接住返回值；`CaLookupElementFactoryTest.mapsSnapshotFields` 锁定。
2. **导入插入点语义**：原实现插在行终止换行之后，import 区后有空行时新 import 会被推过空行、贴到后续声明上。改为插在换行**之前**（配合写入文本自带的开头换行），新 import 与上一条相邻成行。`addsMissingImportAfterLastDirective` 锁定。
3. 插入校验与过滤器在接线前的行为契约由测试固定：关键字免版本戳、过期/越界拒绝写入；BASIC 不查期望类型、SMART 未知时与 BASIC 同集合、TYPE 位置只留类型身份、触发次数不参与过滤。

### 新增测试与执行结果（一次一个测试类，逐轮读 XML）

| 测试类 | 模块 | XML 结果 |
|---|---|---|
| CaLookupElementFactoryTest | impl-shared | tests=9 failures=0 errors=0 |
| CaInsertionValidatorTest | impl-shared | tests=5 failures=0 errors=0 |
| CaPsiImportPlanApplierTest | impl-shared | tests=6 failures=0 errors=0 |
| CaCompletionPositionContextTest（回归） | impl-shared | tests=3 failures=0 errors=0 |
| CfirExpectedTypeCompletionFilterTest | impl-cfir | tests=4 failures=0 errors=0 |
| CfirKeywordCompletionSectionTest（回归） | impl-cfir | tests=4 failures=0 errors=0 |
| CfirLocalScopeCompletionSectionTest（回归） | impl-cfir | tests=4 failures=0 errors=0 |
| CfirMemberCompletionSectionTest（回归） | impl-cfir | tests=4 failures=0 errors=0 |
| CfirTopLevelCompletionSectionTest（回归） | impl-cfir | tests=4 failures=0 errors=0 |

命令形如（逐类执行，`--rerun` 保证真实执行）：

```bash
./gradlew :code-insight:completion:impl-shared:test --tests '*CaLookupElementFactoryTest*' --rerun --offline --console=plain
```

每轮从 `build/test-results/test/TEST-*.xml` 核对 `tests=` / `failures=` / `errors=`（结果目录逐轮覆盖，必须跑完一类读一次）。平台环境注意：轻量夹具不注册 `EditorFactory`；PSI 文档写入要求 EDT + 命令上下文（测试用 `EventQueue.invokeAndWait` + `WriteCommandAction`）。

### 新增夹具与 cjc 取证

`impl-cfir/testData/filter/` 四个夹具（basicPassesThrough / smartKeepsBasicSetWhenExpectedTypeUnknown / smartFiltersAtTypePosition / smartExpressionMatchPromotesWeight）经官方 cjc 1.1.3 逐文件验证（`--output-type=staticlib`，TMP/TEMP 指向 D 盘）：均只报 `undeclared identifier 'completionTarget'`（语义错误），无语法错误，符合编辑态夹具约定。

### 勾选回写

- 勾选：**10.1**（lookup 工厂 + 接线 + 9/9 测试）、**10.4**（SMART 过滤 + 未知降级 + 四条契约 4/4 测试）。
- 未勾选（部分完成，缺口明确）：
  - **10.3**：权重折算（来源 > 导入成本 > 类型匹配 > 声明次序）与稳定排序已测；设计 B6 列出的**类别/弃用/参数匹配维度未进权重公式**。
  - **10.5 / 10.7**：三种导入策略、组织名/alias、冲突退回限定名、幂等均已测（6/6）；**插入路径接线待候选生产者**（当前无区段产出 AddImport 计划），单次撤销仅结构性成立。
  - **10.6**：插入处理器已实现（括号/已填实参/命名冒号/caret）；**端到端触发与插入未验证**（待 14.2 host fixture）。
  - **10.2**：版本/区间校验已实现并测试；**`CaCompletionRecoveryService` 的 pointer 恢复实现仍缺**（接口已就位，无实现）。
  - **10.8**：工厂/校验/应用器/过滤器单元级测试已补；**「真实触发并选择」的端到端测试仍缺**。

## 尚未执行的准入

- G1/G2 Analysis 语义、G3 原生闭环、G4 高级场景、G5 制品/平台矩阵均未通过。
- 没有启动 IDE 沙箱、没有启用 LSP/native/SMART/并行开关。
