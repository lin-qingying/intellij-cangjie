# 前端平台发布集

`1.2.0-r1-ij261/262/263` 已由主仓正式发布运行 `52557684176` 完成发布；三份完成契约、30 个 JAR 摘要和 33 个 POM 已独立核验。插件 `2.2.0` 的后续发布关联此运行。

插件正式发布运行 `52578468111`（源码 `6bfb37143a0ff44b3fd7e1e92050887c63933a17`）的全部 14 个作业成功，三个平台均完成全量测试、真实宏、Verifier 与默认渠道上传。每个平台 522 个独立用例最终失败为 0；261 有两项、262 有一项重试后通过，263 首次通过；每个平台只有原有可选调试用例跳过，强制真实宏两项均通过且无跳过。

Marketplace 已接收 `2.2.0-ij261/262/263`，update ID 分别为 `1243799/1243800/1243801`。2026 年 12 月 30 日登录管理页核验三项均为 `Under review`，兼容范围分别是 `261.27258.48 — 261.*`、`262.13339.17 — 262.*`、`263.9005.84 — 263.*`。上传已经成功，商店公开仍需 JetBrains 审核；审核期间不重复发布同版本。

项目级声明索引按实际 PSI 模块归属筛选非物理文件，补全副本不能成为原源码模块的声明输入。游离和外部模块的首次发现只更新模块枚举；源码、根与显式模块修改继续按原失效协议处理，避免只读声明查询不断使导入清单失效。产品补全验收允许 EDT 执行宏发布写动作，并等待平台候选计算或插入完成阶段。真实宏源码编译测试在测试项目内显式授予按需编译许可，结束后恢复设置。

宿主以 `platformVersion=261/262/263` 选择同名 Gradle profile，默认消费 `1.2.0-r1-ij<branch>` 完整 Maven 发布集。这个目标版本须由主仓库先发布所有 JAR/POM、校验远端内容，最后发布 `cangjie-frontend-ide-release` 的 `.properties` 完成契约。切换正式发布指针前，必须通过对应平台产品测试和 Plugin Verifier。

主仓普通 `1.2.0` 与原平台集 `1.2.0-ij<branch>` 已正式发布。插件完整门禁发现类型修复在后台取消重试时反复创建表达式片段，修复使用独立平台修订 `1.2.0-r1-ij<branch>`，保留已有不可变坐标。插件正式基础版本仍为 `2.2.0`。主仓现有发布入口以 `idePlatformOnly=true` 独立处理平台集，`publishIde=false` 执行完整三平台验收，`publishIde=true` 在验收通过后上传；关联运行编号必须来自实际上传完成契约的运行。

三个平台共用 Kotlin 2.4.21 编译器和语言/API 2.3。261 使用 JDK/JVM 21，262/263 使用 JDK/JVM 25，以读取 SDK 的 Java 25 类并内联同目标的公共 API；主仓前端集与宿主目标必须一致。Kotlin 标准库和协程 core 使用对应 SDK 的版本，生产插件依靠 IDE 提供这些运行库。

真实宏验收由 `macro-acceptance.yml` 在 Windows runner 上执行，使用 `.github/actions/setup-macro-acceptance-sdk` 固定的官方 1.1.3 SDK；必须得到两项用例实际通过的 XML 报告。PR 测试、正式发布和夜间发布都接入此门槛，Linux 上未配置 SDK 的跳过结果不能代替产品验收。

全量测试和真实宏 CI 显式检出固定主仓提交中的 `cfir/cfir-serialization/testResources`，并将宿主置于 `intellij-ide` 子目录，保持已有测试夹具的数据路径。这个输入只提供标准库和 CJO 数据；编译、打包及发布全部消费 Maven 完整发布集。更新测试输入时须核对 Git 子模块配置和数据目录的 tree 身份，不能以工作分支的变动替换已验证输入。测试重试器统一为 1.6.6，以支持 JVM 25 与当前 Gradle。

全量发布门禁在 Windows 上安装官方固定 SDK 1.1.3 与 stdx 1.1.3.1，校验发行 ZIP 摘要和包内 `cjc_version`、`version`，向测试提供完整的 `CANGJIE_HOME` 和 `CANGJIE_STDX_PATH`，实际运行要求 Windows SDK 的产品用例。Verifier 继续在 Linux 上检查三个匹配平台。SDK 的标准库根由实际 `std.cjo` 布局确定，保留 llvm / cjnative 目标身份；不得假定库根与 CI runner 的操作系统相同。真实宏导航用测试自身源码调用 cjc 编译 CJO，不消费开发机的预构建文件。

宏测试的发布屏障必须在 EDT 写动作内执行，等待构造、取消和刷新时必须允许派发该写动作。产品 quick-fix 的 fixture 高亮在真实宏构造和刷新完成后执行，保留平台禁止高亮期间修改 dirty scope 的断言。

真实宏工件更新测试在保存文档后调用同步 VFS 刷新，等待 IJ262/263 的异步文件写入落盘，再校验磁盘并触发重编译。Go to Declaration 测试派发 EDT 事件并等待后台导航把编辑器定位到实际宏调用，随后核对物理文件、光标范围及引用来源。两个屏障均保留实际产品入口和原断言。

真实 SDK 进程测试也必须通过平台 fixture 初始化 IntelliJ Application，SDK 环境构造与资源服务不能在普通 JVM 测试中直接调用。完整发布测试在每个 runner 上用单个 Gradle worker 串行执行各模块，编译器使用同一进程，保留所有测试和失败门禁。

SDK 可执行文件有效性与标准库完整性分别判定。缺失标准库时，依赖解析明确返回失败包，项目模型移除标准库及关联依赖；失效 SDK 不得命中旧 builtins 根缓存。类型修复创建的同名表达式片段按 PSI 身份拥有独立模块，片段发现仅更新模块枚举，不能推进源码会话的全局失效计数。

同时触发两仓正式发布时，为宿主 `Release` 填写主仓 `publish-github-packages` 的 `frontendReleaseRunId`。宿主会先等待三平台 Maven 完成契约，并核对平台、SDK、版本及关联运行的 `buildId`，再执行完整发布集校验、产品测试及 Marketplace 发布。完成契约缺失时，插件发布门禁等待至超时并停止。

```powershell
.\gradlew-queue.bat validateFrontendReleaseSet buildPlugin -PplatformVersion=262 '-PcangjieFrontendVersion=1.2.0-r1-ij262' '-PcangjieLocalRepository=D:/code/intellij/cangjie/build/ide-acceptance/maven' --no-configuration-cache
```

本地 Maven 验收仍需现有 Packages 凭据配置。独立 checkout 可以使用自身 `gradlew` 单进程构建；前端依赖仅从 Maven 获取，不能 includeBuild 相邻主仓源码。构建、测试和打包前验证全部八个生产门面、两个测试门面及完成契约；平台、SDK、身份或摘要不一致直接失败。

各模块输出置于 `build/intellij/<branch>`；插件版本为 `<pluginVersion><versionSuffix>-ij<branch>`。每份插件只声明同一分支，最低兼容 build 等于编译 SDK。三个平台必须分别跑产品测试和 Plugin Verifier。
