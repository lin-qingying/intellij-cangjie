# 内部 API 发布验收

正式运行 `52578468111` 上传的 `2.2.0-ij261/262/263` 被判为 Compatible，但内部 API 清单分别有 4、18、18 项。全部来自宿主代码，主仓前端门面无需重新发布。

修复版使用 `2.2.0-r1-ij261/262/263`，继续消费已完成的主仓 `1.2.0-r1-ij<平台>` 发布集，关联主仓运行 `52557684176`。已有 Maven 坐标和 Marketplace update 保持其原始发布身份。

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
