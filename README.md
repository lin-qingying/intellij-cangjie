# Cangjie Language Plugin for IntelliJ Platform

[中文文档](README.zh-CN.md)

A Cangjie language host plugin for IntelliJ-based IDEs. It packages IntelliJ extension wiring, project and toolchain integration, run/debug support, and editor-facing integration while consuming published Cangjie frontend artifacts from GitHub Packages.

[Get it from JetBrains Marketplace](https://plugins.jetbrains.com/plugin/26907-cangjie)

### Repositories

[Gitee ![star](https://gitee.com/Lin_Qing_Ying/intellij-cangjie/badge/star.svg?theme=dark)](https://gitee.com/Lin_Qing_Ying/intellij-cangjie)

[GitCode Cangjie-SIG ![star](https://gitcode.com/Cangjie-SIG/intellij-cangjie/star/badge.svg)](https://gitcode.com/Cangjie-SIG/intellij-cangjie)

[GitCode Open Cangjie Community ![star](https://gitcode.com/OpenCangjieCommunity/intellij-cangjie/star/badge.svg)](https://gitcode.com/OpenCangjieCommunity/intellij-cangjie)

[CangNova - IntelliJ-based IDE ![star](https://gitcode.com/OpenCangjieCommunity/CangNova/star/badge.svg)](https://gitcode.com/OpenCangjieCommunity/CangNova)

---

## Installation

Search for **CangJie** in the Plugins marketplace of your IntelliJ-based IDE and install it.

![img_2.png](https://gitee.com/Lin_Qing_Ying/intellij-cangjie/raw/analyze/img/img_2.png)

To create a project, use the **CangJie** template.

---

## Integrated capabilities

| Area | Host-plugin responsibility |
|---|---|
| Language and editor integration | Registers IntelliJ integration and consumes upstream PSI, Analysis API, and code-insight dependencies |
| Project and toolchain | Cangjie project model, CJPM integration, toolchain configuration, and workspace integration |
| Run and debug | Command/program configurations, build-task integration, DAP and protocol debugger modules |
| Language services | IntelliJ Platform native LSP client and IDE-facing macro integration |
| Product | Plugin metadata, extension XML, sandbox execution, and distribution packaging |

The exact module ownership is documented in [PROJECT_STRUCTURE.md](PROJECT_STRUCTURE.md) and the [host/upstream responsibility matrix](docs/host-upstream-responsibility-matrix.md).

---

## Project Architecture

For detailed project structure, see [PROJECT_STRUCTURE.md](PROJECT_STRUCTURE.md).

**Tech Stack:**
- [Kotlin](https://kotlinlang.org/) 2.4.21 compiler + [Gradle](https://gradle.org/) Kotlin DSL; SDK runtime libraries are selected per platform profile
- [IntelliJ Platform SDK](https://plugins.jetbrains.com/docs/intellij/welcome.html) 

---

## Development Guide

The main repository builds complete IDE frontend releases for platform branches 261, 262, and 263. This checkout consumes the matching immutable `ij<platform>` Maven release and its completion contract, and does not require a main-repository source checkout. See [frontend platform releases](platform/FRONTEND_RELEASES.md).

### Building the Project

The settings build requires `GITHUB_PACKAGES_USERNAME` and `GITHUB_PACKAGES_TOKEN` as Gradle properties or environment variables. Cangjie dependencies resolve from GitHub Packages using the complete release version in `gradle-<platform>.properties`. Select `-PplatformVersion=261/262/263`; local Maven acceptance uses `-PcangjieLocalRepository=<path>` and a matching `cangjieFrontendVersion` override.

```bash
# Full build
./gradlew build

# Run plugin in IDE sandbox
./gradlew runIde

# Build plugin distribution
./gradlew buildPlugin
```

### Running Tests

```bash
# Run all tests
./gradlew test

# Run specific module tests
./gradlew :modules:ide:project:test
```

### Multi-Version Support

The IntelliJ Platform baseline is 261 (IntelliJ IDEA 2026.1). The plugin uses the 2026.1 native LSP client API.

```bash
./gradlew build -PplatformVersion=261
```

---

## Contributing

If you find any issues or missing features, contributions are welcome!

### How to Contribute

1. Fork the repository
2. Create your feature branch (`git checkout -b feature/AmazingFeature`)
3. Commit your changes (`git commit -m 'Add some AmazingFeature'`)
4. Push to the branch (`git push origin feature/AmazingFeature`)
5. Open a Pull Request

---

## License

This project is licensed under the [Apache License 2.0](LICENSE).

You are free to use, modify, and distribute this software under the terms of the license. The license permits:
- Commercial use
- Modification
- Distribution
- Patent use
- Private use

For full license details, see the [LICENSE](LICENSE) file or visit [Apache License 2.0](http://www.apache.org/licenses/LICENSE-2.0).

---

<br>
Thank you for your support!
