import org.jetbrains.intellij.platform.gradle.extensions.IntelliJPlatformDependenciesExtension

plugins {
    id("cangjie.intellij-product")
}

group = "org.cangnova.cangjie"
version = providers.gradleProperty("pluginVersion")
    .zip(providers.gradleProperty("versionSuffix").orElse("")) { pluginVersion, versionSuffix ->
        "$pluginVersion$versionSuffix"
    }
    .get()

subprojects {
    group = rootProject.group
    version = rootProject.version
}

val intellijPlatformDependencies = dependencies.extensions
    .getByType(IntelliJPlatformDependenciesExtension::class.java)
val pluginModulePaths = listOf(
    ":modules:foundation",
    ":modules:domain:toolchain",
    ":modules:domain:project-model",
    ":modules:domain:package-manager",
    ":modules:domain:telemetry",
    ":modules:ide:ux",
    ":modules:ide:base",
    ":modules:ide:project",
    ":modules:ide:run",
    ":modules:ide:lsp",
    ":modules:ide:debugger-api",
    ":modules:ide:debugger-dap",
    ":modules:ide:debugger-proto",
    ":modules:ide:macro",
)

dependencies {
    // 产品保持经典插件类加载器；Gradle 子模块在构建时合并进唯一宿主插件 JAR。
    pluginModulePaths.forEach { modulePath ->
        intellijPlatformDependencies.pluginComposedModule(implementation(project(modulePath)))
    }

    // 产品层统一声明并打包外部运行时制品。
    // 业务模块只声明编译所需依赖，真正随插件分发的第三方与前端产物在这里收口。
    runtimeOnly(libs.cangjieCommonForIde)
    runtimeOnly(libs.cangjiePsiForIde)
    runtimeOnly(libs.cangjieCodeInsightForIde)
    runtimeOnly(libs.cangjieCodeInsightCompletionForIde)
    runtimeOnly(libs.cangjieCodeInsightFormattingForIde)
    runtimeOnly(libs.cangjieCodeInsightFoldingForIde)
    runtimeOnly(libs.cangjieCodeInsightHintsForIde)
    runtimeOnly(libs.cangjieCodeInsightHighlightingForIde)
    runtimeOnly(libs.cangjieCodeInsightRefactoringForIde)
    runtimeOnly(libs.cangjieCfirForIde)
    runtimeOnly(libs.cangjieAnalysisApiForIde)
    runtimeOnly(libs.cangjieAnalysisApiCfirForIde)
    runtimeOnly(libs.cangjieAnalysisApiStandaloneForIde)
    runtimeOnly(libs.bundles.jackson)
    runtimeOnly(libs.toml4j)
    runtimeOnly(libs.jansi)
    runtimeOnly(libs.vavr)
    runtimeOnly(libs.lsp4j.debug)
    runtimeOnly(libs.bundles.protobuf)
    runtimeOnly("com.squareup.okio:okio:3.9.0")
    runtimeOnly("io.github.oshai:kotlin-logging-jvm:6.0.9")
    runtimeOnly("org.slf4j:slf4j-api:2.0.13")
    runtimeOnly("org.slf4j:slf4j-simple:2.0.13")

    testImplementation(testFixtures(project(":modules:test-support")))
    testImplementation(libs.junit4)
    testImplementation(kotlin("test"))
    testImplementation(libs.cangjieCommonForIde)
    testImplementation(libs.cangjiePsiForIde)
    testImplementation(libs.cangjieCodeInsightForIde)
    testImplementation(libs.cangjieCodeInsightCompletionForIde)
    testImplementation(libs.cangjieCodeInsightFormattingForIde)
    testImplementation(libs.cangjieCodeInsightFoldingForIde)
    testImplementation(libs.cangjieCodeInsightHintsForIde)
    testImplementation(libs.cangjieCodeInsightHighlightingForIde)
    testImplementation(libs.cangjieCodeInsightRefactoringForIde)
    testImplementation(libs.cangjieCfirForIde)
    testImplementation(libs.cangjieAnalysisApiForIde)
    testImplementation(libs.cangjieAnalysisApiCfirForIde)
    testImplementation(libs.cangjieAnalysisApiStandaloneForIde)
    // 宿主插件的宏语义集成测试注入协议级 MacroExecutor，而不是调用外部 server。
    testImplementation(libs.cangjieMacroProcess)
}



