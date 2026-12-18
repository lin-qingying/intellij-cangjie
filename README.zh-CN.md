# Cangjie Language Plugin for IntelliJ Platform

[English](README.md)

适用于 IntelliJ 平台的仓颉语言 host plugin。它负责 IntelliJ 扩展点接线、项目与工具链集成、运行/调试和编辑器侧集成，并从 GitHub Packages 消费已发布的仓颉前端工件。

[从 JetBrains Marketplace 获取](https://plugins.jetbrains.com/plugin/26907-cangjie)

### 仓库

[码云 ![star](https://gitee.com/Lin_Qing_Ying/intellij-cangjie/badge/star.svg?theme=dark)](https://gitee.com/Lin_Qing_Ying/intellij-cangjie)

[GitCode Cangjie-SIG ![star](https://gitcode.com/Cangjie-SIG/intellij-cangjie/star/badge.svg)](https://gitcode.com/Cangjie-SIG/intellij-cangjie)

[GitCode 开源仓颉第三方开发者社区 ![star](https://gitcode.com/OpenCangjieCommunity/intellij-cangjie/star/badge.svg)](https://gitcode.com/OpenCangjieCommunity/intellij-cangjie)

[CangNova 基于 IntelliJ 集成的 IDE ![star](https://gitcode.com/OpenCangjieCommunity/CangNova/star/badge.svg)](https://gitcode.com/OpenCangjieCommunity/CangNova)

---

## 安装和使用

在 IntelliJ 平台的插件界面，搜索 **CangJie** 安装即可。

![img_2.png](https://gitee.com/Lin_Qing_Ying/intellij-cangjie/raw/analyze/img/img_2.png)

要创建项目，请使用 **CangJie** 模板。

---

## 集成能力

| 区域 | Host-plugin 职责 |
|---|---|
| 语言与编辑器集成 | 注册 IntelliJ 集成，并消费上游 PSI、Analysis API 和 code insight 依赖 |
| 项目与工具链 | 仓颉项目模型、CJPM 集成、工具链配置与工作区集成 |
| 运行与调试 | 命令/程序运行配置、构建任务集成、DAP 与协议调试模块 |
| 语言服务 | IntelliJ Platform 原生 LSP 客户端集成和面向 IDE 的宏集成 |
| 产品 | 插件元数据、扩展 XML、沙箱运行和分发打包 |

精确模块归属见 [PROJECT_STRUCTURE.md](PROJECT_STRUCTURE.md) 与[host/upstream 职责矩阵](docs/host-upstream-responsibility-matrix.md)。

---

## 项目架构

详细项目结构请参阅 [PROJECT_STRUCTURE.md](PROJECT_STRUCTURE.md)。

**技术栈：**
- [Kotlin](https://kotlinlang.org/) 2.2.0 + [Gradle](https://gradle.org/) Kotlin DSL
- [IntelliJ Platform SDK](https://plugins.jetbrains.com/docs/intellij/welcome.html) 

---

## 开发指南

主仓库 IDE 门面工件由主仓库的发布工作流维护。本仓库通过 `dev-SNAPSHOT` 坐标消费最新开发版；构建和开发不需要主仓库源码 checkout。

### 构建项目

settings 构建需要通过 Gradle 属性或环境变量提供 `GITHUB_PACKAGES_USERNAME` 与 `GITHUB_PACKAGES_TOKEN`。仓颉依赖通过 `gradle/libs.versions.toml` 中配置的 `dev-SNAPSHOT` 坐标从 GitHub Packages 解析；本仓库可独立于主仓库构建。

```bash
# 完整构建
./gradlew build

# 在 IDE 沙箱中运行插件
./gradlew runIde

# 构建插件分发包
./gradlew buildPlugin
```

 

### 运行测试

```bash
# 运行所有测试
./gradlew test

# 运行特定模块测试
./gradlew :modules:ide:project:test
```

### 多版本支持

当前 IntelliJ Platform 基线为 261（IntelliJ IDEA 2026.1），插件使用 2026.1 原生 LSP 客户端 API：

```bash
./gradlew build -PplatformVersion=261
```

---

## 贡献

如果您发现任何问题或缺少功能，欢迎您为插件做出贡献。

### 如何贡献

1. Fork 本仓库
2. 创建您的功能分支 (`git checkout -b feature/AmazingFeature`)
3. 提交您的更改 (`git commit -m 'Add some AmazingFeature'`)
4. 推送到分支 (`git push origin feature/AmazingFeature`)
5. 打开 Pull Request

---

## 许可证

本项目采用 [Apache License 2.0](LICENSE) 许可证。

您可以在许可证条款下自由使用、修改和分发本软件。该许可证允许：
- 商业使用
- 修改
- 分发
- 专利使用
- 私人使用

完整许可证详情请参阅 [LICENSE](LICENSE) 文件或访问 [Apache License 2.0](http://www.apache.org/licenses/LICENSE-2.0)。

---
## 打赏支持
如果对您有帮助，请捐赠以表支持，谢谢,捐赠时请备注,并留下id或姓名，我会添加到下方捐赠列表中
<br> 
<img alt="a9777a62426b943b1a810bf0468ac4d.jpg"   src="./img/a9777a62426b943b1a810bf0468ac4d.jpg" width="200"/>
<br> 
<img alt="1e42688904365c08bfbf4c21f196c01.jpg"   src="./img/1e42688904365c08bfbf4c21f196c01.jpg" width="200"/>
<br>
<b>支持名单</b>
<br>


| ID                                          | 金额  |
|---------------------------------------------|-----|
| [@daitougege](https://gitee.com/daitougege) | 101 |
| [@laditor](https://gitee.com/laditor)       | 10  |
| [@brack_45](https://gitee.com/brack_45)     | 50  |
| [支付宝 ]**亮                                   | 50  |
| [@zx2289](https://gitee.com/zx2289)         | 101 |
| [微信] windhc                                 | 50  |
| [微信] *苏                                     | 30  |
| [微信] s*o                                    | 20  |
| [微信] *A                                     | 10   |

<br>
感谢所有的捐赠者!感谢您的支持！
