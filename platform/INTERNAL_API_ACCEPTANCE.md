# 内部 API 发布验收

正式运行 `52578468111` 上传的 `2.2.0-ij261/262/263` 被判为 Compatible，但内部 API 清单分别有 4、18、18 项。全部来自宿主代码，主仓前端门面无需重新发布。

内部 API 修复过程曾使用 `2.2.0-r1-ij261/262/263`。该插件版本后缀未经用户要求，现已按原要求从 main 发布 `2.2.0-ij261/262/263`，并隐藏错误 r1 更新。前端仍消费已经完成、不可覆盖的 `1.2.0-r1-ij<平台>` Maven 发布集，关联主仓运行 `52557684176`。

| 原依赖 | 公开平台边界 | 验收 |
|---|---|---|
| `PluginManagerCore.getPlugin` | `PluginAware` 注入的唯一所属插件描述符；`CangJiePluginRuntime` 扩展提供版本与安装目录 | 实际产品描述符与注入值逐项匹配 |
| `PluginManagerCore.isUnitTestMode` | `Application.isUnitTestMode` | 全量产品、后台高亮与通知测试 |
| `WorkspaceModelTopics.CHANGED` | 项目作用域订阅 `WorkspaceModel.eventLog`，保留外部实体过滤和写动作失效协议 | 外部库、模块依赖变化及退出 dumb mode 的会话恢复 |
| `Logger.shouldRethrow`；261 中仍为内部 API 的 `LoggerKt.rethrowControlFlowException` | 公共 `ControlFlowException`、JDK `CancellationException` 与 `ExceptionUtilRt.addRethrownStackAsSuppressed` | 原始取消/控制流异常身份、实际重新抛出位置与 visitor 后续复用 |
| `psiDocumentationTargets` 与 `SingleTargetElementInfo` | 公开 `DOCUMENTATION_TARGETS` 动作数据键与 `CustomizedDataContext.withSnapshot` 创建原始平台 target；宿主只提供已选中 PSI 的请求上下文 | 指针、图片、外部文档、文件属性、主题/位置/容器和二进制文档 |
| `UnixProcessManager.sendSignal` | 公开进程 API 执行系统 `/bin/kill`，保留 0/-1 返回协议 | Linux 真实子进程 TERM/INT/STOP/CONT、非法信号；Windows 原有不支持合同 |

`verifyPlugin` 明确启用 `INTERNAL_API_USAGES` 与 `OVERRIDE_ONLY_API_USAGES` 失败级别。发布前必须同时通过全量 Windows 产品测试、独立真实宏测试、Linux 信号测试，以及最终 ZIP 对匹配平台的 Plugin Verifier。验收要读取 `internal-api-usages.txt` 和 `verification-verdict.txt`，不能仅凭 Compatible 或进程退出码判断内部 API 已清零。

`release.yml` 向全量测试、复用宏测试和最终 ZIP 传递同一个发布版本。Unix 信号测试在 Linux Verifier 作业内执行；测试失败或任一平台发现内部 API，三平台发布作业均不能启动。

文档链接按已解析 PSI 的动作语义提供 `PROJECT` 和 `PSI_ELEMENT`，由平台标准数据规则返回原始 target。该动作没有编辑器使用点，现代 provider 的 `originalElement` 按公开合同为 `null`；原 CDoc 源以智能指针控制异步请求生命周期。图片、外部文档、提示、文件说明和展示继续由同一个平台 target 提供。

WorkspaceModel 订阅以装配时的 `currentSnapshot` 为基线。公开 `eventLog` 会重放历史更新，发射协程也可能尚未交付基线以前的事件；这些更新已体现在初始模块图中。观察者沿 `storageBefore/storageAfter` 对齐基线后才发布新的分析失效，保留后续外部库、模块与源码根的全部变更，并防止冷启动历史重放取消刚创建的宏源码会话。

## 修订版正式发布门禁（历史候选）

运行 `52609581701` 使用发布源码 `5371ffd06b17b45deec8195ae4ab550159eaa302`。三平台完整 Windows 测试、独立真实 SDK 宏测试和 Linux Plugin Verifier 作业全部通过；以下结果来自同一提交的实际 XML 与 Verifier 工件，均已核对下载摘要。

| 平台 | 精确 IDE SDK | 独立测试用例 | 最终失败 | Internal API | Override-only | Linux 真实信号测试 |
|---|---|---:|---:|---:|---:|---:|
| 261 | `261.27258.48` | 532 | 0 | 0 | 0 | 2 通过 |
| 262 | `262.13339.17` | 532 | 0 | 0 | 0 | 2 通过 |
| 263 | `263.9005.84` | 532 | 0 | 0 | 0 | 2 通过 |

每个平台的强制真实宏测试均为 2 项通过、无跳过。完整测试各保留 1 项原有的可选调试器跳过。261 的组织限定宏导入补全与宏声明/转义高亮各在一次重试后通过；262 的组织限定宏导入补全在一次重试后通过；263 没有重试。按同一用例执行顺序核对最终状态，不将重试前失败计为最终失败，也不隐去原始执行记录。

完整测试工件编号依次为 `18182377858`、`18183672744`、`18182612590`；Verifier 工件编号依次为 `18182876373`、`18181438497`、`18181887870`。三个插件均被判为 Compatible，内部 API 和 Override-only 清单均为空。

## 正式上传与最终工件（历史 r1 发布）

2026 年 12 月 30 日，运行 `52609581701` 的全部 14 个作业成功，三平台 `publishPlugin` 均实际执行成功，渠道为 `default`。已登录的 Marketplace 管理页独立确认如下回执，三个版本均处于 **Under review**；上传成功不表示人工审核已完成或已公开可下载。

| 插件版本 | Marketplace update | 最终 ZIP SHA256 |
|---|---:|---|
| `2.2.0-r1-ij261` | 1243938 | `7c4009d6aef39bac4b2fcb61ae3e883644c624433505b95a5c269d29a3495af4` |
| `2.2.0-r1-ij262` | 1243939 | `6cdbfb278f85de94683da34da90e25546870924c49701e539331004fd99f79d0` |
| `2.2.0-r1-ij263` | 1243940 | `62b28b266a7eaaf095da906dfd0e96a7ab8356136ac96166cfbb70e874c82a02` |

已下载并核对三个最终 CI 归档，工件编号依次为 `18182983405`、`18185070032`、`18183647643`。外层归档摘要与 GitHub API 一致，插件 ID、版本和 since/until 范围逐项匹配。每份插件含唯一的 8 个生产前端门面、不含测试门面，均来自对应平台 `1.2.0-r1-ij<平台>` 完成发布集，主仓源码为 `8919d28906e24314edd6096e0cd2803c00c20b33`、构建身份为 `52557684176.1`。

原主仓 `1.2.0` 与 `1.2.0-r1` Maven 工件保持不变。原插件 `2.2.0-ij261/262/263` 更新编号 `1243799`、`1243800`、`1243801` 保持原始身份，本次修订没有覆盖或重复上传这些版本。

## 纠正正式版编号与 main 发布

2026 年 12 月 30 日，登录管理页确认旧更新 `1243799`、`1243800`、`1243801` 均返回 `Can't find Update`。内部 API 修复已快进合并到宿主远端 main，随后提交 `1dbb278d1ca61006015a69bff5921da6a4d72dc1` 加入正式门禁：默认渠道只接受 `X.Y.Z`，并且必须从 main 发布；平台后缀由构建 profile 追加。五种真实 bash 输入场景已核验，拒绝 r1、rc 和非 main 的默认渠道发布。

从 main 触发的正式运行 `52648368104` 全部 14 作业成功，三个 Marketplace 上传步骤实际成功。登录后台确认新更新身份和兼容范围；上传时均为 **Under review**。2026 年 12 月 30 日 13:24（UTC+8）重新读取官方更新 API，262 已审批并公开，261 和 263 仍待审核。

| 插件版本 | 新 Marketplace update | 当前审核状态 | 最终插件 ZIP SHA256 |
| --- | ---: | --- | --- |
| `2.2.0-ij261` | 1243995 | 待审核，未公开 | `0fd698a271064a968489ab8fcc16250dbb757ed2f6b3e6fc57768dcb2589811e` |
| `2.2.0-ij262` | 1243996 | 已审批、已公开 | `1e15d6f5b1306c20149032535407349312beaab6a03848759134091ca4a59943` |
| `2.2.0-ij263` | 1243997 | 待审核，未公开 | `998785fca2eb35f9db6269b74090687d07462b453bd8622c3fa330cef5e96c1e` |

对应最终 CI 工件为 `18200176399`、`18198369868`、`18198599767`。下载后核对外层 GitHub artifact SHA256、插件 ID、真实版本及兼容范围；每包均含 8 个唯一生产前端门面、无测试门面，来源仍为前端源码 `8919d28906e24314edd6096e0cd2803c00c20b33` 和发布身份 `52557684176.1`。

三平台完整测试各 532 个独立用例、最终失败为 0、原有可选 DAP 跳过 1 项，强制真实宏各 2 项通过且无跳过。261 的组织限定宏补全和宏声明/转义高亮各在一次重试后通过；262、263 首次全部通过。三平台最终 Verifier 报告独立核验均为 Compatible、Internal API 0、Override-only 0，真实 Unix 信号各 2 项通过。

此前错误的 `2.2.0-r1-ij261/262/263` 更新 `1243938`、`1243939`、`1243940` 已通过 Marketplace 可逆隐藏入口处理，逐件核对为 **Approved Hidden**。没有执行永久删除，也没有改写已发布工件的内部版本。

## 主仓 main 整合

2026 年 12 月 30 日，主仓 PR #53 已 squash 合并到远端 main，提交为 `02ce932edff45bbea20a64bf0307537adace3952`。实际读取远端后核对 main 的源码树与已验收的 PR head `a264d54d6c48df1afc451a279980600225f5b430` 完全一致；`gradle.properties` 和 release-please manifest 均记录 `1.2.0`。合并前 `commit-check`、`conventional-commits`、`ktlint` 和 `tests / complete` 四项必需检查全部成功，CodeQL、Qodana 也已通过，没有未解决的评审线程。

主仓完整测试的 23 份归档已独立核对 GitHub SHA256 与实际 XML，全部无失败。完整 Analysis API 3,259 项、SDK 1.2.1 必需宏 586 项，以及 PSI/LightTree 四组诊断 6,858 项均无失败或跳过；CJMP 重跑 905 项无失败，保留原有 3 项跳过。第一次 CJMP 作业卡在 Ubuntu 镜像下载，只重跑该未完成作业，其余成功结果保留。

平台矩阵 `52684023163` 第二轮全部四个作业成功，以同一源码树构建三份完整前端发布集。第一次失败于固定官方 Windows SDK 下载 EOF；重跑保留原 URL、SHA256 和强制两项真实宏验收。三平台归档均独立核对 GitHub SHA256、完整十件前端契约和实际插件包：各 96 项测试、无失败或跳过，两项真实 Windows 宏测试全部执行；包内唯一的 8 个生产前端门面逐件匹配完成契约的 JAR 摘要，未携带测试门面。三个最终 Verifier 报告均为 Compatible、Internal API 0、Override-only 0。验证运行不发布正式工件，插件产品版本仍为 `2.2.0-ij<平台>`。

| 平台 | 验证归档 | 归档 SHA256 | 验证插件 ZIP SHA256 |
| --- | ---: | --- | --- |
| 261 | 18215895662 | `7d14fa08147cbd701b2c9c916c92c923b55342637d89868d972d0e9f96d509cb` | `ec57949173a09076b542c5ecdad561f6a19efb02e4d43343d420c5462e694ddc` |
| 262 | 18213584531 | `b9552b1ba0e34ff820256529aff040f947e1b7613da24543a73d13c5a313911b` | `1fad891d7a561ec4d653d649a4079752eaec5009acbb596ffb57948355a31c0f` |
| 263 | 18215294351 | `a3d587b8e849ec3553bd50761ba2c24b491af839a7776f07b1a27a80a8dbd801` | `600ec141643dc5a25b5989f42724321bba988295dbad3e8ac97d16b8cde3b740` |

本表是主仓整合源码的验证包；正式 Marketplace 上传仍使用前文 `52648368104` 的三份不可变 ZIP 和更新编号。默认正式渠道门禁禁止 r1、rc 等产品后缀，且只允许从 main 发布。
