# 内部 API 发布验收

正式运行 `52578468111` 上传的 `2.2.0-ij261/262/263` 被判为 Compatible，但内部 API 清单分别有 4、18、18 项。全部来自宿主代码，主仓前端门面无需重新发布。

修复版使用 `2.2.0-r1-ij261/262/263`，继续消费已完成的主仓 `1.2.0-r1-ij<平台>` 发布集，关联主仓运行 `52557684176`。已有 Maven 坐标和 Marketplace update 保持其原始发布身份。

| 原依赖 | 公开平台边界 | 验收 |
|---|---|---|
| `PluginManagerCore.getPlugin` | `PluginAware` 注入的唯一所属插件描述符；`CangJiePluginRuntime` 扩展提供版本与安装目录 | 实际产品描述符与注入值逐项匹配 |
| `PluginManagerCore.isUnitTestMode` | `Application.isUnitTestMode` | 全量产品、后台高亮与通知测试 |
| `WorkspaceModelTopics.CHANGED` | 项目作用域订阅 `WorkspaceModel.eventLog`，保留外部实体过滤和写动作失效协议 | 外部库、模块依赖变化及退出 dumb mode 的会话恢复 |
| `Logger.shouldRethrow` | `rethrowControlFlowException` | 原始取消/控制流异常身份与 visitor 后续复用 |
| `psiDocumentationTargets` | 按扩展顺序调用公开现代 provider；公开 legacy 文档桥 | 指针、图片、外部文档、文件属性、主题/位置/容器和二进制文档 |
| `UnixProcessManager.sendSignal` | 公开进程 API 执行系统 `/bin/kill`，保留 0/-1 返回协议 | Linux 真实子进程 TERM/INT/STOP/CONT、非法信号；Windows 原有不支持合同 |

`verifyPlugin` 明确启用 `INTERNAL_API_USAGES` 失败级别。发布前必须同时通过全量 Windows 产品测试、独立真实宏测试、Linux 信号测试，以及最终 ZIP 对匹配平台的 Plugin Verifier。验收要读取 `internal-api-usages.txt` 和 `verification-verdict.txt`，不能仅凭 Compatible 或进程退出码判断内部 API 已清零。

`release.yml` 向全量测试、复用宏测试和最终 ZIP 传递同一个发布版本。Unix 信号测试在 Linux Verifier 作业内执行；测试失败或任一平台发现内部 API，三平台发布作业均不能启动。
