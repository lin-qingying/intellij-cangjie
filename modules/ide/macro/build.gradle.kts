import org.jetbrains.intellij.platform.gradle.TestFrameworkType
import org.jetbrains.intellij.platform.gradle.extensions.IntelliJPlatformDependenciesExtension

plugins {
    id("cangjie.intellij-module")
}

dependencies.extensions
    .getByType(IntelliJPlatformDependenciesExtension::class.java)
    .apply {
        testFramework(TestFrameworkType.Platform)
        plugin("com.redhat.devtools.lsp4ij:${providers.gradleProperty("lsp4ijPluginVersion").get()}")
    }

dependencies {
    implementation(project(":modules:foundation"))
    implementation(project(":modules:ide:ux"))
    // 宿主符号索引（CangJieStubIndexKeys / CangJieStubIndexService）住在 base：
    // 行标判定「名字是否指向宏声明」读的就是 base 侧的顶层可调用索引。
    implementation(project(":modules:ide:base"))
    implementation(project(":modules:domain:toolchain"))
    implementation(project(":modules:domain:project-model"))
    // `--debug-macro` 的构建开关编辑 CJPM `package.compile-option` TOML PSI。
    implementation(project(":modules:domain:package-manager"))
    implementation(project(":modules:ide:debugger-api"))
    compileOnly(libs.cangjiePsiForIde)
    compileOnly(libs.cangjieCommonForIde)
    // 宏调用引用加入上游的仓颉 reference-provider / Find Usages 协议。
    compileOnly(libs.cangjieAnalysisApiForIde)
    // 语义宏构造接入真实 LL-CFIR session 与 compiler/frontend stable-splice 服务。
    compileOnly(libs.cangjieAnalysisApiCfirForIde)
    compileOnly(libs.cangjieCfirForIde)
    // 语义 construction 复用协议 executor；预览 MacroExpansionProvider 不承担 CFIR expansion。
    implementation(libs.cangjieMacroProcess) {
        // IntelliJ 已在宿主类加载器初始化 JNA；插件再次打包 jna 核心会在 Windows 命名管道初始化时
        // 由隔离的插件类加载器重复加载 jnidispatch.dll，导致 JNA 报无法定位本机支持库。
        exclude(group = "net.java.dev.jna", module = "jna")
    }
    // 合法 Tokens 转义由 PSI 上下文 annotator 应用共享高亮 key。
    compileOnly(libs.cangjieCodeInsightHighlightingForIde)
    // 宏诊断 K2 quick-fix registrar 依赖 quick-fix 框架 API 与 factory 协议（P2 双轨收敛）。
    compileOnly(libs.cangjieCodeInsightForIde)
    implementation(libs.flatbuffers.java)
    // 宏 LSP 协议消息体（`MacroMsgFormat.*`）来自上游 flatbuffers 生成工程，
    // 由 settings.gradle.kts 的 substitution 指到 `:flatbuffers-gen`。
    implementation(libs.cangjieFlatbuffersGen)

    // 单测是纯逻辑的（失败分类、编译器输出解析、`.macrocall` 锚点对齐），但被测代码会经
    // `CangJieMacroBundle` 取文案，最终落到平台的 `DynamicBundle`——因此测试运行期仍需平台类。
    testImplementation(kotlin("test"))
    testImplementation(libs.junit4)
}
