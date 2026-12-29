# Changelog

## Unreleased

## 2.2.0-r1

### Fixed

- 使用平台公开协议提供插件元数据、Workspace Model 变更监听、控制流异常传播和 POSIX 信号发送。
- 文档链接通过公开的文档动作数据协议分发原始平台 target，保留现代 provider、legacy 文档、图片、外部文档、主题展示及完整文件说明。

### Changed

- 将内部 API 使用纳入三平台 Plugin Verifier 的正式发布失败门禁。
- Linux 门禁验证真实子进程的 SIGTERM、SIGINT、SIGSTOP、SIGCONT 与无效信号；Windows 验证原有的不支持合同。
- 全量产品测试、真实宏和最终发布工件使用相同的显式发布版本。

## 2.2.0

### Changed

- IntelliJ 261、262、263 分别构建与发布，使用对应平台的仓颉前端 `1.2.0-ij<平台>` 完整工件集。
- Kotlin 编译器统一为 2.4.21，编译 JDK、JVM 目标和运行库按 IntelliJ 平台配置。
- 编译、测试及打包前校验前端完成契约、来源身份和全部 JAR 摘要。
- 正式发布增加真实 Windows 宏测试与三平台 Plugin Verifier 验收。

### Fixed

- 适配 TOML 图标、PTY4J、XDebugger 和文档提交等待入口的平台差异。

## 2.1.4

### Added
 

### Changed


### Fixed
- 修复调试器会话异常关闭的问题
## 2.1.0

### Added

- 适配2025.3

### Changed


### Fixed

- 优化一些问题
## 2.0.0

### Added

- 增加基于 DAP 协议的官方调试器支持
- 增加 LLDB 插件提供的调试器支持
- 新增调试引擎功能

### Changed

- 重构项目模型架构
- 重构构建系统

### Fixed

- 优化一些问题

## 1.2.0

### Fixed

- [gitcode@issue#19](https://gitcode.com/OpenCangjieCommunity/intellij-cangjie/issues/19)
- 优化psi错误报告形式
- 修复宏表达式属性的错误解析
- 修复数字字面量处理_时的解析错误

## 1.1.0

## 1.0.9

### Fixed

- 修复代码样式面板与某些格式化代码无效的问题。

## 1.0.8

### Added

- 增加遥测

## 1.0.7

### Added

- 支持单测的运行与调试。

### Fixed

- 修复区间表达式的意外错误。

## 1.0.0

### Added

- 初始版本发布。
