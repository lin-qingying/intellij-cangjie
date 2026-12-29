# 前端平台发布集

宿主以 `platformVersion=261/262/263` 选择同名 Gradle profile，默认消费 `1.2.0-ij<branch>` 完整 Maven 发布集。这个目标版本须由主仓库先发布所有 JAR/POM、校验远端内容，最后发布 `cangjie-frontend-ide-release` 的 `.properties` 完成契约。切换正式发布指针前，必须通过对应平台产品测试和 Plugin Verifier。

三个平台共用 Kotlin 2.4.21 编译器和语言/API 2.3。261 使用 JDK/JVM 21，262/263 使用 JDK/JVM 25，以读取 SDK 的 Java 25 类并内联同目标的公共 API；主仓前端集与宿主目标必须一致。Kotlin 标准库和协程 core 使用对应 SDK 的版本，生产插件依靠 IDE 提供这些运行库。

真实宏验收由 `macro-acceptance.yml` 在 Windows runner 上执行，使用 `.github/actions/setup-macro-acceptance-sdk` 固定的官方 1.1.3 SDK；必须得到两项用例实际通过的 XML 报告。PR 测试、正式发布和夜间发布都接入此门槛，Linux 上未配置 SDK 的跳过结果不能代替产品验收。

全量测试和真实宏 CI 显式检出固定主仓提交中的 `cfir/cfir-serialization/testResources`，并将宿主置于 `intellij-ide` 子目录，保持已有测试夹具的数据路径。这个输入只提供标准库和 CJO 数据；编译、打包及发布全部消费 Maven 完整发布集。更新测试输入时须核对 Git 子模块配置和数据目录的 tree 身份，不能以工作分支的变动替换已验证输入。测试重试器统一为 1.6.6，以支持 JVM 25 与当前 Gradle。

同时触发两仓正式发布时，为宿主 `Release` 填写主仓 `publish-github-packages` 的 `frontendReleaseRunId`。宿主会先等待三平台 Maven 完成契约，并核对平台、SDK、版本及关联运行的 `buildId`，再执行完整发布集校验、产品测试及 Marketplace 发布。完成契约缺失时，插件发布门禁等待至超时并停止。

```powershell
.\gradlew-queue.bat validateFrontendReleaseSet buildPlugin -PplatformVersion=262 -PcangjieFrontendVersion=1.2.0-ij262 -PcangjieLocalRepository=D:/code/intellij/cangjie/build/ide-acceptance/maven --no-configuration-cache
```

本地 Maven 验收仍需现有 Packages 凭据配置。独立 checkout 可以使用自身 `gradlew` 单进程构建；前端依赖仅从 Maven 获取，不能 includeBuild 相邻主仓源码。构建、测试和打包前验证全部八个生产门面、两个测试门面及完成契约；平台、SDK、身份或摘要不一致直接失败。

各模块输出置于 `build/intellij/<branch>`；插件版本为 `<pluginVersion><versionSuffix>-ij<branch>`。每份插件只声明同一分支，最低兼容 build 等于编译 SDK。三个平台必须分别跑产品测试和 Plugin Verifier。
