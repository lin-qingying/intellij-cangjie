import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType
import org.jetbrains.intellij.platform.gradle.TestFrameworkType
import org.jetbrains.intellij.platform.gradle.extensions.IntelliJPlatformDependenciesExtension
import org.jetbrains.intellij.platform.gradle.extensions.intellijPlatform
import org.jetbrains.intellij.platform.gradle.tasks.BuildPluginTask
import org.jetbrains.intellij.platform.gradle.tasks.RunIdeTask
import org.jetbrains.intellij.platform.gradle.tasks.TestIdeUiTask
import org.gradle.api.tasks.bundling.Jar
import org.gradle.api.tasks.bundling.Zip
import org.gradle.api.tasks.testing.Test
import org.cangnova.build.intellij.PrepareRunIdeDumpDirectoryTask

plugins {
    id("cangjie.kotlin-module")
    id("org.jetbrains.intellij.platform")
}

sourceSets {
    main {
        resources.srcDir("product/idea-plugin/src/main/resources")
    }
    test {
        resources.srcDir("product/idea-plugin/src/test/resources")
    }
    create("integrationTest") {
        runtimeClasspath += output + compileClasspath
        java.srcDir("product/idea-plugin/src/integrationTest/java")
        resources.srcDir("product/idea-plugin/src/integrationTest/resources")
    }
    create("uiTestHooks") {
        compileClasspath += configurations.getByName("intellijPlatformClasspath")
        runtimeClasspath += output + compileClasspath
        java.srcDir("product/idea-plugin/src/uiTestHooks/java")
        resources.srcDir("product/idea-plugin/src/uiTestHooks/resources")
    }
}

kotlin {
    sourceSets {
        named("test") {
            kotlin.srcDir("product/idea-plugin/src/test/kotlin")
        }
        named("integrationTest") {
            kotlin.srcDir("product/idea-plugin/src/integrationTest/kotlin")
        }
        named("uiTestHooks") {
            kotlin.srcDir("product/idea-plugin/src/uiTestHooks/kotlin")
        }
    }
}

val ideToRunType = providers.gradleProperty("ideToRunType")
    .orElse(providers.gradleProperty("baseIDE"))
val ideRunVersion = providers.gradleProperty("ideRunVersion")
val ideLocalPath = providers.gradleProperty("ideLocalPath")
val sinceBuildProp = providers.gradleProperty("sinceBuild")
val untilBuildProp = providers.gradleProperty("untilBuild")
val lsp4ijPluginVersion = providers.gradleProperty("lsp4ijPluginVersion").get()
val devPlugins = listOf(
    providers.gradleProperty("psiViewerPlugin"),
    providers.gradleProperty("indexViewPlugin"),
)

intellijPlatform {
    // 253 平台在 sandbox 启动早期为 dynamic plugin 目录建立 VFS 监听时会触发 LoadingState 违规；
    // host 插件开发期先关闭自动热重载，避免 runIde 启动阶段落入平台的过早 Registry/VFS 刷新路径。
    autoReload = false

    pluginConfiguration {
        id = "org.cangnova.cangjie"
        name = "CangJie"
        version = provider { project.version.toString() }
        description = provider {
            project.layout.projectDirectory.file("product/idea-plugin/description.html")
                .asFile.readText(Charsets.UTF_8).trim()
        }
        vendor {
            name = "Lin_Qing_Ying"
            email = "lin17624294976@outlook.com"
            url = "https://github.com/lin-qingying"
        }
        ideaVersion {
            sinceBuild.set(sinceBuildProp)
            untilBuild.set(untilBuildProp)
        }
    }

    // 对最终分发制品运行 JetBrains Plugin Verifier，供插件兼容性核验使用。
    // 被测平台与声明矩阵同源（ideToRunType / ideRunVersion，即 sinceBuild=253 对应的那一个），
    // 已测平台之外的兼容性不做声明，与 PlatformMatrixDeclarationTest 的口径一致。
    pluginVerification {
        ides {
            create(IntelliJPlatformType.fromCode(ideToRunType.get()), ideRunVersion.get())
        }
    }
}

val intellijPlatformDependencies = dependencies.extensions
    .getByType(IntelliJPlatformDependenciesExtension::class.java)
val platformPluginDependencies = configurations.getByName("intellijPlatformPluginDependency")

intellijPlatformDependencies.apply {
    // 产品测试可以显式指向完整本地 IDEA，以便在用户实际运行的 IDE 版本上执行平台集成测试。
    if (ideLocalPath.isPresent) {
        local(ideLocalPath.get())
    } else {
        create(IntelliJPlatformType.fromCode(ideToRunType.get()), ideRunVersion.get())
    }
    testFramework(TestFrameworkType.Platform)
    testFramework(TestFrameworkType.Starter, configurationName = "integrationTestImplementation")
    plugin("com.redhat.devtools.lsp4ij:$lsp4ijPluginVersion")
    // 开发调试工具插件（PsiViewer 查看 PSI 树、IndexViewer 查看索引），只在 runIde 沙箱中加载，
    // 打包插件分发（buildPlugin）时不携带，避免把调试工具发布给终端用户。
    val activeDevPlugins = devPlugins.filter { it.isPresent }.map { it.get() }
    if (activeDevPlugins.isNotEmpty()) {
        plugins(*activeDevPlugins.toTypedArray())
    }
    bundledPlugins(
        "org.toml.lang",
        "com.intellij.copyright",
    )
    bundledModules("com.intellij.modules.json", "com.intellij.modules.jcef")
}

// UI automation is an isolated source set: these dependencies and classes never enter buildPlugin.
dependencies {
    add("integrationTestImplementation", "org.junit.jupiter:junit-jupiter:5.12.0")
    add("integrationTestRuntimeOnly", "org.junit.platform:junit-platform-launcher:1.12.0")
    add("integrationTestRuntimeOnly", "org.jetbrains.kotlin:kotlin-reflect:2.2.0")
    add("integrationTestImplementation", "org.kodein.di:kodein-di-jvm:7.20.2")
    add("integrationTestImplementation", "org.jetbrains.kotlinx:kotlinx-coroutines-core-jvm:1.10.1")
    add("uiTestHooksCompileOnly", project(":modules:domain:toolchain"))
    add("uiTestHooksCompileOnly", project(":modules:ide:base"))
    add("uiTestHooksCompileOnly", project(":modules:ide:macro"))
    val cangjieVersion = providers.gradleProperty("cangjieVersion").get()
    add("uiTestHooksCompileOnly", "org.cangnova.cangjie:cangjie-frontend-analysis-api-for-ide:$cangjieVersion")
    add("uiTestHooksCompileOnly", "org.cangnova.cangjie:cangjie-frontend-analysis-api-cfir-for-ide:$cangjieVersion")
    add("uiTestHooksCompileOnly", "org.cangnova.cangjie:cangjie-frontend-cfir-for-ide:$cangjieVersion")
}

val uiTestHooksJar = tasks.register<Jar>("uiTestHooksJar") {
    dependsOn(tasks.named("uiTestHooksClasses"))
    archiveBaseName.set("cangjie-ui-test-hooks")
    destinationDirectory.set(layout.buildDirectory.dir("ui-test-hooks/plugin/lib"))
    val uiTestHooksSourceSet = sourceSets.getByName("uiTestHooks")
    from(uiTestHooksSourceSet.output.classesDirs)
    from("product/idea-plugin/src/uiTestHooks/resources")
}

val packageUiTestHooksPlugin = tasks.register<Zip>("packageUiTestHooksPlugin") {
    dependsOn(uiTestHooksJar)
    archiveFileName.set("cangjie-ui-test-hooks.zip")
    destinationDirectory.set(layout.buildDirectory.dir("ui-test-hooks"))
    from(layout.buildDirectory.file("ui-test-hooks/plugin")) {
        into("cangjie-ui-test-hooks")
    }
}

val testIdeUi by intellijPlatformTesting.testIdeUi.registering {
    task {
        dependsOn(tasks.named("buildPlugin"), packageUiTestHooksPlugin)
        val integrationTestSourceSet = sourceSets.getByName("integrationTest")
        testClassesDirs = integrationTestSourceSet.output.classesDirs
        classpath = integrationTestSourceSet.runtimeClasspath
        useJUnitPlatform()
        maxParallelForks = 1
        forkEvery = 1
        systemProperty("java.awt.headless", "false")
        systemProperty("cangjie.ui.test.artifact.dir", layout.buildDirectory.dir("reports/ide-ui-tests").get().asFile.absolutePath)
        systemProperty(
            "path.to.build.plugin",
            tasks.named<BuildPluginTask>("buildPlugin").get().archiveFile.get().asFile.absolutePath,
        )
        systemProperty(
            "cangjie.ui.test.plugin.dependencies",
            platformPluginDependencies.files.joinToString(File.pathSeparator) { it.absolutePath },
        )
        systemProperty("cangjie.ui.test.hooks.plugin", packageUiTestHooksPlugin.get().archiveFile.get().asFile.absolutePath)
        systemProperty("cangjie.ui.test.ide.version", ideRunVersion.get())
        systemProperty(
            "cangjie.ui.test.sandbox.root",
            layout.projectDirectory.dir("out/ide-tests/tests").asFile.absolutePath,
        )
        systemProperty("junit.jupiter.execution.parallel.enabled", "false")
    }
}

// TestIdeUiTask extends Gradle Test. Set execution properties on the concrete task
// after the IntelliJ Platform DSL has registered it, so project-wide Test defaults
// cannot restore headless mode or parallel forks.
tasks.named<TestIdeUiTask>("testIdeUi") {
    maxParallelForks = 1
    forkEvery = 1
    systemProperty("java.awt.headless", "false")
    systemProperty("junit.jupiter.execution.parallel.enabled", "false")
    retry {
        maxRetries.set(0)
        maxFailures.set(1)
    }
    doFirst {
        systemProperty("cangjie.ui.test.ide.path", platformPath.toString())
    }
}

tasks.named<BuildPluginTask>("buildPlugin") {
    archiveBaseName.set("intellij-cangjie")
}

val prepareRunIdeDumpDirectory = tasks.register<PrepareRunIdeDumpDirectoryTask>("prepareRunIdeDumpDirectory") {
    dumpDirectory.set(layout.buildDirectory.dir("dumpTmp"))
}

tasks.named<RunIdeTask>("runIde") {
    dependsOn(prepareRunIdeDumpDirectory)
    jvmArgs(getIdeJvmArgs())
}

fun getIdeJvmArgs(): List<String> {
    val dumpDir = layout.buildDirectory.dir("dumpTmp").get().asFile
    return listOf(
        "-Xms512m",
        "-Xmx6144m",
        "-XX:+UseG1GC",
        "-XX:+ExitOnOutOfMemoryError",
        "-XX:MaxMetaspaceSize=512m",
        "-Didea.is.internal=true",
        "-Didea.debug.mode=true",
        "-Dfile.encoding=UTF-8",
        "-XX:HeapDumpPath=${dumpDir.absolutePath}",
    )
}
