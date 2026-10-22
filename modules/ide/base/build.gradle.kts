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
    testImplementation(libs.junit4)
    testImplementation(kotlin("test"))
    testImplementation(libs.cangjieCommonForIde)
    testImplementation(libs.cangjiePsiForIde)
    testImplementation(libs.cangjieCodeInsightForIde)
    testImplementation(libs.cangjieCodeInsightCompletionForIde)
    testImplementation(libs.cangjieCodeInsightFormattingForIde)
    testImplementation(libs.cangjieCodeInsightFoldingForIde)
    testImplementation(libs.cangjieCodeInsightHighlightingForIde)
    testImplementation(libs.cangjieCodeInsightRefactoringForIde)
    testImplementation(libs.cangjieCfirForIde)
    testImplementation(libs.cangjieAnalysisApiForIde)
    testImplementation(libs.cangjieAnalysisApiCfirForIde)
    testImplementation(libs.cangjieAnalysisApiStandaloneForIde)
}
