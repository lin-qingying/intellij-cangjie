# AGENTS.md

This file provides guidance to Codex (Codex.ai/code) when working with code in this repository.

## 语言偏好

- 始终使用中文回复用户
- 代码注释可以使用中文或英文
- Git commit 信息使用中文

## ⚠️ 严格禁止的操作

**绝对禁止使用任何 Git 回滚命令：**

- 严禁执行 `git reset`
- 严禁执行 `git checkout -- <file>`
- 严禁执行 `git restore`
- 严禁执行任何会撤销用户手动修改的 Git 命令

**原因**：用户可能在 Codex 工作期间手动编辑文件，任何 Git 回滚操作都会导致用户的工作丢失。

**如果发现文件被修改**：这些修改可能来自用户手动编辑、IDE 自动格式化 / Linter、其他工具自动处理。**正确做法**：永远不要试图"恢复"文件到之前的状态，而是在当前状态的基础上继续工作。

## 项目概述

这是基于 IntelliJ Platform Gradle Plugin 2.x 的仓颉语言 **host plugin**（IDE 宿主插件）。
仓库**不承载本地 PSI / Parser / Analysis 实现**——这些能力由主仓库构建并发布为 Maven 工件，本仓库只从 GitHub Packages 消费发布版本，负责 IDE 集成壳、产品装配和扩展点接线。构建不依赖相邻主仓库 checkout。

**关键技术栈**：

- Kotlin + Gradle Kotlin DSL（构建逻辑通过 `build-logic/` 中的 convention plugin 统一）
- IntelliJ Platform Gradle Plugin 2.19.0
- 独立构建 profile 为 `platformVersion=261/262/263`，每个 profile 只消费匹配平台的完整 Maven 前端发布集
- Java 工具链由 `foojay-resolver-convention` 自动 provisioning

**架构原则**（见 `docs/architecture-host-plugin.md` 与 `docs/host-upstream-responsibility-matrix.md`）：

- Host：插件装配、IntelliJ 扩展接线、项目集成、调试器 / LSP / formatter / highlighting 集成壳、消息 / 通知 / 遥测 / 图标支撑
- Upstream（主仓库）：PSI 实现、Parser 实现、Analysis API 实现、stubs / decompiled / light declarations
- **禁止**将上游能力 reintroduce 为本仓库的本地模块（不要新建本地 `analysis/`、`psi/`、`descriptors/`、`common/`、`util/`、`metadata/`、`macro/`）

## 模块结构

模块清单以 `settings.gradle.kts` 为准。当前接入构建的模块：

**产品装配**
- `:` — 唯一插件入口，应用 Platform 插件并负责最终打包
- `product/idea-plugin/` — 插件描述符、商店描述和产品级集成测试的源码目录，由根项目 source set 接入

**Foundation**
- `:modules:foundation` — 基础设施与公共能力（含历史 `common` / `util` / `messages` / `namedpipe` 已收敛能力）

**Domain（领域能力）**
- `:modules:domain:toolchain` — 工具链管理
- `:modules:domain:project-model` — 仓颉项目模型与依赖解析
- `:modules:domain:package-manager` — CJPM 集成（TOML 配置、依赖、仓库提供）
- `:modules:domain:telemetry` — 遥测数据收集

**IDE（IDE 集成层）**
- `:modules:ide:base` — IDE 基础壳（含历史 `core` / `formatter` / `highlighter` 主链路）
- `:modules:ide:project` — 项目交互（项目识别、Workspace Model 同步、视图）
- `:modules:ide:run` — 运行 / 调试运行配置
- `:modules:ide:lsp` — IntelliJ Platform 原生 LSP 客户端集成
- `:modules:ide:debugger-api` — 调试器 API
- `:modules:ide:debugger-dap` — DAP 调试实现
- `:modules:ide:debugger-proto` — Protobuf 协议调试实现
- `:modules:ide:macro` — 宏相关 IDE 能力
- `:modules:ide:ux` — UX（图标、通知等）

**测试支撑**
- `:modules:test-support` — 共享测试基建

**构建逻辑**
- `build-logic/` — Gradle convention plugins（独立 included build）

## 主仓库发布工件

`settings.gradle.kts` 通过 GitHub Packages 解析主仓库 Maven 工件；完整版本由 `gradle-<platform>.properties` 中的 `cangjieFrontendVersion` 指定，允许显式覆盖为同平台的已完成发布集。当前依赖包括 common、PSI、code insight、CFIR、Analysis API 和 macro IDE 门面工件。打包与编译前必须通过 `validateFrontendReleaseSet` 校验十个生产/测试门面及 Maven 完成契约。新增平台或切换版本的流程见 `platform/FRONTEND_RELEASES.md`。

本仓库不做源码替换。主仓库接口变更须先完成主仓库验证并发布新工件，再由此仓库消费该发布版本。

## 常用开发命令

### 构建和运行

```bash
./gradlew build                              # 完整构建
./gradlew runIde                             # 在 IDE 沙箱中运行插件
./gradlew buildPlugin                        # 构建插件分发包
./gradlew verifyPlugin                       # 验证插件兼容性
./gradlew prepareSandbox                      # 仅准备沙箱
./gradlew clean
```

不要主动执行编译测试，除非明确要求。

### 多版本平台支持

三个平台各自编译和验收，Kotlin 编译器统一为 2.4.21；261 使用 JDK/JVM 21，262/263 使用 JDK/JVM 25，以匹配 SDK 的公共 inline API：

```bash
./gradlew build -PplatformVersion=261
./gradlew build -PplatformVersion=262
./gradlew build -PplatformVersion=263
```

版本特定的兼容层位于 `platform/<version>/`；业务模块内**不应**散落 if-version 分支。主仓库的 PSI/Analysis/headless 平台差异由主仓库编译期接口实现承担，宿主消费匹配的二进制工件。

### 测试

```bash
./gradlew test                                          # 全部测试
./gradlew :modules:ide:project:test                     # 单模块测试
./gradlew :modules:ide:lsp:test --tests "ClassName"     # 单测试类
./gradlew test -PshowStandardStreams=true               # 显示 stdout/stderr
CI=true ./gradlew test                                  # CI 模式（启用失败重试）
```

### 上游工件更新

如果主仓库刚发布的快照没有被解析：

1. 确认主仓库 `publish-dev` 成功，并且版本目录使用 `dev-SNAPSHOT`。
2. 在本仓库执行 `./gradlew --refresh-dependencies` 后重新同步或运行 `runIde`。

## 插件配置系统

### XML 接线布局

主入口：`product/idea-plugin/src/main/resources/META-INF/plugin.xml`
主描述符通过 `xi:include` 引入各 Gradle 模块的接线描述符；这些模块由根项目合并进经典插件 JAR。

| 配置 | 职责 |
|---|---|
| `cangjie-product.xml` | startup、configurables、host product 服务 |
| `cangjie-language-shell.xml` | parser definition、language shell |
| `cangjie-editor.xml` | editor handlers、editor shell |
| `cangjie-ide-features.xml` | 高亮等 IDE 集成 |
| `cangjie-extensionPoints.xml` | host 自定义扩展点 |
| `cangjie-project.xml` / `cangjie-dependency.xml` / `cangjie-toolchain.xml` | 项目集成 |
| `cangjie-run.xml` | 运行集成 |
| `cangjie-debugger.xml` | 调试器集成 |
| `cangjie-analysis-entry.xml` | 仅 include 上游 analysis |

详见 `docs/xml-wiring-layout.md`。

### 规则

- 每个 XML 文件只描述一个责任域
- 不允许新增"catch-all"型集中注册文件
- 上游能力（PSI、Parser、Analysis）的扩展点接线允许，但**不允许**在本仓库重写实现

## 包命名约定

- 核心包：`org.cangnova.cangjie`
- IDE 功能：`org.cangnova.cangjie.ide.*`
- 项目管理：`org.cangnova.cangjie.project`
- 调试器：`org.cangnova.cangjie.debugger`
- LSP：`org.cangnova.cangjie.lsp`

## 国际化

消息 Bundle 位置：`<module>/src/main/resources/messages/`，主要 Bundle：

- `CangJieBundle.properties` — 主要 UI 消息
- `CjBuildBundle.properties` — 构建相关消息

使用：

```kotlin
import org.cangnova.cangjie.CangJieBundle
val message = CangJieBundle.message("key.in.properties")
```

## 资源文件约定

```
<module>/src/main/resources/
├── META-INF/              # 插件配置（仅 product/idea-plugin）
├── messages/              # 国际化消息
├── icons/                 # 图标资源
├── fileTemplates/         # 文件模板
├── intentionDescriptions/ # 意图描述
├── inspectionDescriptions/# 检查描述
└── liveTemplates/         # 实时模板
```

## 关键依赖

- **IntelliJ Platform**：通过 `intellijPlatform { ... }` 配置块
- **Kotlin**：来自 build-logic toolchain
- **LSP4J**：用于 DAP / LSP 协议
- **IntelliJ Platform LSP API**：2025.3 起统一 IntelliJ IDEA 免费层可用；官方开源构建不含该模块
- **Jackson**：TOML / JSON 解析

主仓库 IDE 依赖通过 GitHub Packages 发布工件接入（见上文）。

## 调试

```bash
./gradlew runIde   # 启动调试模式 IDE
```

启用日志：Help → Diagnostic Tools → Debug Log Settings → 添加 `#org.cangnova.cangjie`。

日志位置：
- Windows：`%APPDATA%\JetBrains\<IDE>\log\idea.log`
- Linux：`~/.local/share/JetBrains/<IDE>/log/idea.log`
- macOS：`~/Library/Logs/JetBrains/<IDE>/idea.log`

## 常见排查

### Gradle 同步失败

- 删除 `.gradle/` 和 `build/` 重新导入
- 检查 `gradle.properties` 中 `platformVersion` 是否与 `gradle-<version>.properties` 匹配
- GitHub Packages 凭据缺失：`GITHUB_PACKAGES_USERNAME` / `GITHUB_PACKAGES_TOKEN` 需要在 `~/.gradle/gradle.properties` 或环境变量中提供

### 主仓库工件未更新

- 确认主仓库发布工作流成功
- 确认 `gradle/libs.versions.toml` 指向要消费的版本
- 运行 `./gradlew --refresh-dependencies` 后重新同步

### 插件无法加载

- 检查 `plugin.xml` 的 `<id>` 与 `<dependencies>`
- 验证所有 `xi:include` 引用的文件都存在
- `./gradlew verifyPlugin`

### 测试失败

- 确认在无头模式：`java.awt.headless=true`
- 测试资源在 `<module>/src/test/resources/`
- `-PshowStandardStreams=true` 查看详细输出

## 相关文档

- `README.md` / `README_zh.md` — 用户视角的插件介绍
- `PROJECT_STRUCTURE.md` — 详细项目结构说明
- `PROJECT_RESTRUCTURE.md` — IntelliJ Platform Gradle Plugin 2.x 重构进度
- `docs/architecture-host-plugin.md` — Host 插件架构原则
- `docs/host-upstream-responsibility-matrix.md` — Host / Upstream 职责矩阵
- `docs/xml-wiring-layout.md` — XML 接线约定
- `docs/macro-psi-replacement-design.md` — 宏 PSI 替换设计
- `docs/design/binary-stub-building-design.md`、`docs/design/cjo-service-module-design.md` — 子系统设计
- `docs/type/*` — 仓颉类型系统参考文档（基于官方实现）
