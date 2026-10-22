plugins {
    `kotlin-dsl`
}

// 本地验证较新 IntelliJ 平台时，让 Kotlin 编译器读取平台自身的 Kotlin metadata 版本；
// 未显式指定时仍使用当前声明平台 253 的工具链版本。
val kotlinGradlePluginVersion = providers.gradleProperty("kotlinGradlePluginVersion")
    .orElse(providers.environmentVariable("KOTLIN_GRADLE_PLUGIN_VERSION"))
    .orElse("2.2.0")
    .get()

repositories {
    gradlePluginPortal()
    mavenCentral()
}

dependencies {
    implementation("org.jetbrains.intellij.platform:intellij-platform-gradle-plugin:2.19.0")
    implementation("org.jetbrains.kotlin:kotlin-gradle-plugin:$kotlinGradlePluginVersion")
    implementation("org.jetbrains.kotlin:kotlin-serialization:$kotlinGradlePluginVersion")
    implementation("org.gradle.test-retry:org.gradle.test-retry.gradle.plugin:1.6.0")
    implementation("com.google.protobuf:protobuf-gradle-plugin:0.9.4")
}
