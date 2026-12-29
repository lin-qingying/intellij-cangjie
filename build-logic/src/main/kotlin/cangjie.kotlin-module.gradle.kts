import org.jetbrains.kotlin.gradle.dsl.JvmDefaultMode
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    kotlin("jvm")
    id("org.gradle.test-retry")
}

dependencies {
    // 统一补齐 Vintage，引导 IntelliJ 插件侧仍然沿用的 JUnit3/JUnit4 测试基类进入 JUnit Platform。
    testRuntimeOnly("org.junit.vintage:junit-vintage-engine:5.10.0")
}

kotlin {
    // Kotlin 编译器统一，JDK 按 SDK 的实际 classfile 版本选择；字节码目标仍独立固定。
    jvmToolchain(requireNotNull(project.findProperty("buildJdk")).toString().toInt())
}

val isCI = System.getenv("CI") != null

tasks.withType<KotlinCompile>().configureEach {
    compilerOptions {
        jvmTarget.set(JvmTarget.fromTarget(requireNotNull(project.findProperty("jvmTarget")).toString()))
        languageVersion.set(KotlinVersion.fromVersion(providers.gradleProperty("kotlinLanguageVersion").get()))
        apiVersion.set(KotlinVersion.fromVersion(providers.gradleProperty("kotlinApiVersion").get()))
        jvmDefault.set(JvmDefaultMode.NO_COMPATIBILITY)
        freeCompilerArgs.add("-Xcontext-parameters")
        // 上游 for-ide 依赖包含 prerelease Kotlin 元数据，统一放开检查以保证整仓可编译。
        freeCompilerArgs.add("-Xskip-prerelease-check")
    }
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(requireNotNull(project.findProperty("jvmTarget")).toString().toInt())
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    systemProperty("cangjie.intellij.platform", providers.gradleProperty("platformVersion").get())
    systemProperty("java.awt.headless", "true")
    if (isCI) {
        // 全量门禁保留每项测试的开始位置与完整失败堆栈，便于定位分析阻塞。
        testLogging {
            events("started", "failed", "skipped")
            exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        }
        retry {
            maxRetries.set(3)
            maxFailures.set(5)
        }
    }
}
