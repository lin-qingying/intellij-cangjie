import org.jetbrains.intellij.platform.gradle.TestFrameworkType
import org.jetbrains.intellij.platform.gradle.extensions.IntelliJPlatformDependenciesExtension
plugins {
    id("cangjie.intellij-module")
}

dependencies.extensions
    .getByType(IntelliJPlatformDependenciesExtension::class.java)
    .testFramework(TestFrameworkType.Platform)

val testHostPluginDescriptorFiles = configurations.create("testHostPluginDescriptorFiles") {
    isCanBeConsumed = false
    isCanBeResolved = true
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
    // 编译期 JNA API 与 foundation 模块保持 5.14.0 一致；运行期使用 IntelliJ 261 宿主类加载器提供的 JNA。
    compileOnly("net.java.dev.jna:jna:5.14.0")
    compileOnly("net.java.dev.jna:jna-platform:5.14.0")
    implementation(libs.cangjieMacroProcess) {
        // standalone macro-process 使用 JNA 5.17；IDE 插件不携带该版本的 core/platform，
        // 避免插件类加载器与 IntelliJ 主机拆分 Native、Win32 API 和 jnidispatch.dll。
        exclude(group = "net.java.dev.jna")
    }
    // 合法 Tokens 转义由 PSI 上下文 annotator 应用共享高亮 key；
    // 宏诊断 K2 quick-fix registrar 依赖 quick-fix 框架 API 与 factory 协议（P2 双轨收敛）。
    compileOnly(libs.cangjieCodeInsightForIde)
    implementation(libs.flatbuffers.java)
    // 宏 LSP 协议消息体（`MacroMsgFormat.*`）来自上游 flatbuffers 生成工程，
    // 由 settings.gradle.kts 的 substitution 指到 `:flatbuffers-gen`。
    implementation(libs.cangjieFlatbuffersGen)

    // 单测是纯逻辑的（失败分类、编译器输出解析、`.macrocall` 锚点对齐），但被测代码会经
    // `CangJieMacroBundle` 取文案，最终落到平台的 `DynamicBundle`——因此测试运行期仍需平台类。
    testImplementation(kotlin("test"))
    // PSI 光标测试归本模块，用共享平台 fixture，保持生产目标选择器的内部边界。
    testImplementation(testFixtures(project(":modules:test-support")))
    // 在平台索引初始化前装配生产 stub/type/service 注册，与 IDE base 的模块测试宿主一致。
    add(testHostPluginDescriptorFiles.name,
        project(path = ":modules:test-support", configuration = "testHostPluginDescriptor"))
    testRuntimeOnly(files(testHostPluginDescriptorFiles))
    testRuntimeOnly(libs.cangjieCodeInsightForIde)
    testImplementation(libs.junit4)
}
