import org.jetbrains.intellij.platform.gradle.TestFrameworkType
import org.jetbrains.intellij.platform.gradle.extensions.IntelliJPlatformDependenciesExtension

plugins {
    id("cangjie.intellij-module")
}

dependencies.extensions
    .getByType(IntelliJPlatformDependenciesExtension::class.java)
    .apply {
        testFramework(TestFrameworkType.Platform)
        bundledModules("com.intellij.modules.jcef")
    }

val testHostPluginDescriptorFiles = configurations.create("testHostPluginDescriptorFiles") {
    isCanBeConsumed = false
    isCanBeResolved = true
}

dependencies {
    implementation(project(":modules:foundation"))
    implementation(project(":modules:ide:ux"))
    implementation(project(":modules:domain:toolchain"))
    implementation(project(":modules:domain:project-model"))
    implementation(project(":modules:domain:telemetry"))

    compileOnly(libs.cangjieCommonForIde)
    compileOnly(libs.cangjiePsiForIde)
    compileOnly(libs.cangjieCodeInsightForIde)
    compileOnly(libs.cangjieCodeInsightCompletionForIde)
    compileOnly(libs.cangjieCodeInsightFormattingForIde)
    compileOnly(libs.cangjieCodeInsightFoldingForIde)
    compileOnly(libs.cangjieCodeInsightHintsForIde)
    compileOnly(libs.cangjieCodeInsightHighlightingForIde)
    compileOnly(libs.cangjieCodeInsightRefactoringForIde)


    compileOnly(libs.cangjieCfirForIde)
    compileOnly(libs.cangjieAnalysisApiForIde)
    compileOnly(libs.cangjieAnalysisApiCfirForIde)
    compileOnly(libs.cangjieAnalysisApiStandaloneForIde)
    implementation(libs.bundles.jackson)
    implementation(libs.toml4j)
    implementation(libs.jansi)
    testImplementation(testFixtures(project(":modules:test-support")))
    // Quick Doc 等 IDE 集成测试需要生产 extension/service/stub 注册片段组成的完整宿主。
    add(testHostPluginDescriptorFiles.name, project(path = ":modules:test-support", configuration = "testHostPluginDescriptor"))
    testRuntimeOnly(files(testHostPluginDescriptorFiles))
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
}
