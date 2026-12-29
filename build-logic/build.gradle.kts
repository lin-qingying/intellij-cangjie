import java.util.Properties

plugins {
    `kotlin-dsl`
}

// Kotlin 编译器需兼容目标 IntelliJ 平台的 Kotlin metadata，并支持项目中的无符号常量折叠。
// 未显式指定时使用 IntelliJ Platform 261 已验证的工具链版本。
val hostToolchain = Properties().apply {
    rootDir.parentFile.resolve("gradle.properties").reader(Charsets.UTF_8).use { load(it) }
}
val unifiedKotlinCompiler = requireNotNull(hostToolchain.getProperty("kotlinGradlePluginVersion"))
val kotlinGradlePluginVersion = providers.gradleProperty("kotlinGradlePluginVersion")
    .orElse(providers.environmentVariable("KOTLIN_GRADLE_PLUGIN_VERSION"))
    .orElse(unifiedKotlinCompiler)
    .get()
require(kotlinGradlePluginVersion == unifiedKotlinCompiler) {
    "Kotlin 编译器覆盖值 $kotlinGradlePluginVersion 与宿主统一工具链 $unifiedKotlinCompiler 冲突"
}

repositories {
    gradlePluginPortal()
    mavenCentral()
}

dependencies {
    implementation("org.jetbrains.intellij.platform:intellij-platform-gradle-plugin:2.19.0")
    implementation("org.jetbrains.kotlin:kotlin-gradle-plugin:$kotlinGradlePluginVersion")
    implementation("org.jetbrains.kotlin:kotlin-serialization:$kotlinGradlePluginVersion")
    implementation("org.gradle.test-retry:org.gradle.test-retry.gradle.plugin:1.6.6")
    implementation("com.google.protobuf:protobuf-gradle-plugin:0.9.4")
    implementation("org.ow2.asm:asm-tree:9.9")
    testImplementation("junit:junit:4.13.2")
}
