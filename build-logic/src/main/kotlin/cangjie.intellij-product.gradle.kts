import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType
import org.jetbrains.intellij.platform.gradle.TestFrameworkType
import org.jetbrains.intellij.platform.gradle.extensions.IntelliJPlatformDependenciesExtension
import org.jetbrains.intellij.platform.gradle.extensions.intellijPlatform
import org.jetbrains.intellij.platform.gradle.tasks.BuildPluginTask
import org.jetbrains.intellij.platform.gradle.tasks.RunIdeTask
import org.jetbrains.intellij.platform.gradle.tasks.TestIdeUiTask
import org.jetbrains.intellij.platform.gradle.tasks.VerifyPluginTask.FailureLevel
import org.gradle.api.artifacts.VersionCatalogsExtension
import org.gradle.api.tasks.bundling.Jar
import org.gradle.api.tasks.bundling.Zip
import org.gradle.api.tasks.testing.Test
import org.cangnova.build.intellij.BindIdeUiPathAction
import org.cangnova.build.intellij.ChangelogRenderer
import org.cangnova.build.intellij.CleanIdeUiSandboxesTask
import org.cangnova.build.intellij.PrepareRunIdeDumpDirectoryTask
import org.cangnova.build.intellij.PrepareUiTestScreenshotPolicyTask
import org.cangnova.build.intellij.FrontendReleaseSet
import org.cangnova.build.intellij.ValidateFrontendReleaseSetTask

plugins {
    id("cangjie.kotlin-module")
    id("org.jetbrains.intellij.platform")
}

sourceSets {
    main {
        resources.srcDir("product/idea-plugin/src/main/resources")
        resources.srcDir("platform/${providers.gradleProperty("platformVersion").get()}/resources")
    }
    test {
        resources.srcDir("product/idea-plugin/src/test/resources")
    }
    create("uiTestCommon") {
        runtimeClasspath += output + compileClasspath
    }
    create("integrationTest") {
        runtimeClasspath += output + compileClasspath
        resources.srcDir("product/idea-plugin/src/integrationTest/resources")
    }
    create("uiTestHooks") {
        compileClasspath += configurations.getByName("intellijPlatformClasspath")
        runtimeClasspath += output + compileClasspath
        resources.srcDir("product/idea-plugin/src/uiTestHooks/resources")
    }
}

kotlin {
    sourceSets {
        named("test") {
            kotlin.srcDir("product/idea-plugin/src/test/kotlin")
        }
        named("uiTestCommon") {
            kotlin.srcDir("product/idea-plugin/src/uiTestCommon/kotlin")
        }
        named("integrationTest") {
            kotlin.srcDir("product/idea-plugin/src/integrationTest/kotlin")
        }
        named("uiTestHooks") {
            kotlin.srcDir("product/idea-plugin/src/uiTestHooks/kotlin")
        }
    }
}

val ideToRunType = (project.findProperty("ideToRunType") ?: project.findProperty("baseIDE"))
    ?.toString()
    ?: error("Missing Gradle project property 'ideToRunType' or 'baseIDE'")
val ideRunVersion = project.findProperty("ideRunVersion")?.toString()
    ?: error("Missing Gradle project property 'ideRunVersion'")
val ideLocalPath = providers.gradleProperty("ideLocalPath")
if (ideLocalPath.isPresent) FrontendReleaseSet.validateLocalIde(file(ideLocalPath.get()), ideRunVersion)
val sinceBuildProp = project.findProperty("sinceBuild")?.toString()
    ?: error("Missing Gradle project property 'sinceBuild'")
val untilBuildProp = project.findProperty("untilBuild")?.toString()
    ?: error("Missing Gradle project property 'untilBuild'")
val platformBranch = providers.gradleProperty("platformVersion").get()
val frontendVersion = providers.gradleProperty("cangjieFrontendVersion")
    .orElse(provider { requireNotNull(project.findProperty("cangjieFrontendVersion")).toString() }).get()
require(ideRunVersion.startsWith("$platformBranch.") && sinceBuildProp == ideRunVersion && untilBuildProp == "$platformBranch.*") {
    "产品 SDK、平台分支及完整兼容范围必须一致"
}
val frontendContract = configurations.create("cangjieFrontendReleaseContract") {
    isCanBeConsumed = false
    isCanBeResolved = true
    isTransitive = false
}
val frontendReleaseJars = configurations.create("cangjieFrontendReleaseJars") {
    isCanBeConsumed = false
    isCanBeResolved = true
    isTransitive = false
}
dependencies {
    add(frontendContract.name, "org.cangnova.cangjie:cangjie-frontend-ide-release:$frontendVersion@properties")
    FrontendReleaseSet.artifacts.forEach { id ->
        add(frontendReleaseJars.name, "org.cangnova.cangjie:$id:$frontendVersion") {
            version { strictly(frontendVersion) }
        }
    }
}
val validateFrontendReleaseSet = tasks.register<ValidateFrontendReleaseSetTask>("validateFrontendReleaseSet") {
    group = "verification"
    description = "Validate the complete Maven frontend release before compilation and packaging."
    contractFiles.from(frontendContract)
    frontendJars.from(frontendReleaseJars)
    expected.set(mapOf(
        "platform" to platformBranch, "sdk" to ideRunVersion, "sinceBuild" to sinceBuildProp,
        "untilBuild" to untilBuildProp, "version" to frontendVersion,
        "kotlinCompiler" to providers.gradleProperty("kotlinGradlePluginVersion").get(),
        "kotlinRuntime" to requireNotNull(project.findProperty("kotlinRuntime")).toString(),
        "kotlinLanguage" to providers.gradleProperty("kotlinLanguageVersion").get(),
        "kotlinApi" to providers.gradleProperty("kotlinApiVersion").get(),
        "buildJdk" to requireNotNull(project.findProperty("buildJdk")).toString(),
        "jvmTarget" to requireNotNull(project.findProperty("jvmTarget")).toString(),
    ))
}
tasks.named("check") { dependsOn(validateFrontendReleaseSet) }
tasks.matching { it.name in setOf("prepareSandbox", "prepareTestSandbox", "buildPlugin") }.configureEach {
    dependsOn(validateFrontendReleaseSet)
}
val devPlugins = listOf(
    project.findProperty("psiViewerPlugin")?.toString(),
    project.findProperty("indexViewPlugin")?.toString(),
).filterNotNull()
val resolvedPluginVersion = providers.gradleProperty("pluginVersion")
    .zip(providers.gradleProperty("versionSuffix").orElse("")) { pluginVersion, versionSuffix ->
        "$pluginVersion$versionSuffix"
    }
    .orElse("0.0.0")
val changelogMarkdown = providers.fileContents(
    layout.projectDirectory.file("CHANGELOG.md"),
).asText.orElse("")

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
        changeNotes.set(
            changelogMarkdown.zip(resolvedPluginVersion) { markdown, currentVersion ->
                ChangelogRenderer.renderHtml(markdown, currentVersion)
            },
        )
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

    // 插件签名凭据由环境变量按需注入；未配置时 SignPluginTask 会自动跳过，不阻断发布。
    signing {
        certificateChain.set(
            providers.environmentVariable("CERTIFICATE_CHAIN").filter { it.isNotBlank() },
        )
        privateKey.set(
            providers.environmentVariable("PRIVATE_KEY").filter { it.isNotBlank() },
        )
        password.set(
            providers.environmentVariable("PRIVATE_KEY_PASSWORD").filter { it.isNotBlank() },
        )
    }

    // 发布配置统一收口在根宿主插件（:publishPlugin）：
    // 优先使用 PUBLISH_TOKEN，同时兼容历史环境变量 JETBRAINS_MARKETPLACE_TOKEN；
    // 发布渠道由 -Pchannel 控制（支持逗号分隔多渠道），未传时默认回退至 default。
    publishing {
        token.set(
            providers.environmentVariable("PUBLISH_TOKEN")
                .filter { it.isNotBlank() }
                .orElse(
                    providers.environmentVariable("JETBRAINS_MARKETPLACE_TOKEN")
                        .filter { it.isNotBlank() },
                ),
        )
        channels.set(
            providers.gradleProperty("channel")
                .orElse("default")
                .map { raw ->
                    raw.split(',')
                        .map(String::trim)
                        .filter(String::isNotEmpty)
                        .ifEmpty { listOf("default") }
                },
        )
    }

    // 对最终分发制品运行 JetBrains Plugin Verifier，供插件兼容性核验使用。
    // 被测平台与声明矩阵同源（ideToRunType / ideRunVersion，即 sinceBuild=261 对应的那一个），
    // 已测平台之外的兼容性不做声明，与 PlatformMatrixDeclarationTest 的口径一致。
    pluginVerification {
        // 内部 API 不属于插件兼容合同，必须在发布前作为失败处理，禁止以 Compatible 总判据忽略它。
        failureLevel.set(listOf(
            FailureLevel.COMPATIBILITY_PROBLEMS,
            FailureLevel.INVALID_PLUGIN,
            FailureLevel.MISSING_DEPENDENCIES,
            FailureLevel.INTERNAL_API_USAGES,
            FailureLevel.OVERRIDE_ONLY_API_USAGES,
        ))
        // 使用完整官方 IDE 的本地依赖，避免 Marketplace 查询影响同一套离线兼容性判据。
        freeArgs.add("-offline")
        ides {
            // 验证正在用于编译/测试的完整 IDE；本地 SDK 与远端 SDK 均服从同一 profile。
            current()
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
        create(IntelliJPlatformType.fromCode(ideToRunType), ideRunVersion)
    }
    testFramework(TestFrameworkType.Platform)
    testFramework(TestFrameworkType.Starter, configurationName = "integrationTestImplementation")
    // 开发调试工具插件（PsiViewer 查看 PSI 树、IndexViewer 查看索引），只在 runIde 沙箱中加载，
    // 打包插件分发（buildPlugin）时不携带，避免把调试工具发布给终端用户。
    if (devPlugins.isNotEmpty()) {
        plugins(*devPlugins.toTypedArray())
    }
    bundledPlugins(
        "org.toml.lang",
        "com.intellij.copyright",
        *requireNotNull(project.findProperty("platformBundledPlugins")).toString().split(',').filter(String::isNotBlank).toTypedArray(),
    )
    bundledModules(
        "com.intellij.modules.json",
        "com.intellij.modules.jcef",
        "intellij.platform.lsp",
        // 产品集成测试直接使用 XDebugger API 和源码位置类型。
        "intellij.platform.debugger",
        "intellij.platform.debugger.impl.shared",
        "intellij.platform.debugger.impl.ui",
    )
}

// UI automation is an isolated source set: these dependencies and classes never enter buildPlugin.
val versionCatalog = extensions.getByType(VersionCatalogsExtension::class.java).named("libs")
dependencies {
    val uiTestCommonOutput = sourceSets.getByName("uiTestCommon").output
    add("uiTestCommonImplementation", versionCatalog.findLibrary("kotlin-stdlib").get())
    add("integrationTestImplementation", versionCatalog.findLibrary("kotlin-stdlib").get())
    add("uiTestHooksCompileOnly", versionCatalog.findLibrary("kotlin-stdlib").get())
    add("integrationTestImplementation", uiTestCommonOutput)
    add("uiTestHooksImplementation", uiTestCommonOutput)

    add("integrationTestImplementation", versionCatalog.findLibrary("junit-jupiter").get())
    add("integrationTestRuntimeOnly", versionCatalog.findLibrary("junit-platform-launcher").get())
    add("integrationTestRuntimeOnly", versionCatalog.findLibrary("kotlin-reflect").get())
    add("integrationTestImplementation", versionCatalog.findLibrary("kodein-di-jvm").get())
    add("integrationTestImplementation", versionCatalog.findLibrary("kotlinx-coroutines-core").get())
    add("uiTestHooksCompileOnly", project(":modules:domain:toolchain"))
    add("uiTestHooksCompileOnly", project(":modules:ide:base"))
    add("uiTestHooksCompileOnly", project(":modules:ide:macro"))
    add("uiTestHooksCompileOnly", versionCatalog.findLibrary("cangjiePsiForIde").get())
    add("uiTestHooksCompileOnly", versionCatalog.findLibrary("cangjieAnalysisApiForIde").get())
}

val uiTestHooksJar = tasks.register<Jar>("uiTestHooksJar") {
    dependsOn(tasks.named("uiTestHooksClasses"), tasks.named("uiTestCommonClasses"))
    archiveBaseName.set("cangjie-ui-test-hooks")
    destinationDirectory.set(layout.buildDirectory.dir("ui-test-hooks/plugin/lib"))
    val uiTestHooksSourceSet = sourceSets.getByName("uiTestHooks")
    val uiTestCommonSourceSet = sourceSets.getByName("uiTestCommon")
    from(uiTestHooksSourceSet.output.classesDirs)
    from(uiTestCommonSourceSet.output.classesDirs)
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

val uiTestScreenshotsEnabled = providers.gradleProperty("cangjie.ui.test.screenshots.enabled")
    .orElse(providers.systemProperty("cangjie.ui.test.screenshots.enabled"))
    .map(String::toBooleanStrict)
    .getOrElse(false)
val prepareUiTestScreenshotPolicy = tasks.register<PrepareUiTestScreenshotPolicyTask>("prepareUiTestScreenshotPolicy") {
    starterClasspath.from(configurations.named("integrationTestRuntimeClasspath"))
    outputDirectory.set(layout.buildDirectory.dir("ui-test-screenshot-policy"))
}

val testIdeUi by intellijPlatformTesting.testIdeUi.registering {
    task {
        dependsOn(tasks.named("buildPlugin"), packageUiTestHooksPlugin)
        val integrationTestSourceSet = sourceSets.getByName("integrationTest")
        // testIdeUi 使用自定义 source set，必须显式编译当前测试与框架，不能运行旧 class 文件。
        dependsOn(tasks.named(integrationTestSourceSet.classesTaskName))
        testClassesDirs = integrationTestSourceSet.output.classesDirs
        classpath = integrationTestSourceSet.runtimeClasspath
        if (!uiTestScreenshotsEnabled) {
            classpath = files(prepareUiTestScreenshotPolicy.flatMap { it.outputDirectory }) + classpath
            systemProperty("cangjie.ui.test.screenshot.policy.dir", prepareUiTestScreenshotPolicy.get().outputDirectory.get().asFile.absolutePath)
            environment("SCREEN_RECORDING_ENABLED", "false")
        }
        systemProperty("cangjie.ui.test.screenshots.enabled", uiTestScreenshotsEnabled.toString())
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
        systemProperty("cangjie.ui.test.ide.version", ideRunVersion)
        systemProperty("cangjie.ui.test.stdlib.dir", layout.projectDirectory.dir(
            "../cfir/cfir-serialization/testResources/cjo-sdk/windows_x86_64_cjnative",
        ).asFile.absolutePath)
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
val uiTestMaxFailures = providers.gradleProperty("cangjie.ui.test.maxFailures").map { value ->
    value.toInt().also { require(it >= 0) { "cangjie.ui.test.maxFailures must be non-negative" } }
}.getOrElse(0)
val cleanIdeUiSandboxes = tasks.register<CleanIdeUiSandboxesTask>("cleanIdeUiSandboxes") {
    sandboxRoot.set(layout.projectDirectory.dir("out/ide-tests/tests"))
}

tasks.named<TestIdeUiTask>("testIdeUi") {
    dependsOn(cleanIdeUiSandboxes)
    maxParallelForks = 1
    forkEvery = 1
    systemProperty("java.awt.headless", "false")
    systemProperty("junit.jupiter.execution.parallel.enabled", "false")
    retry {
        maxRetries.set(0)
        maxFailures.set(uiTestMaxFailures)
    }
    doFirst(BindIdeUiPathAction())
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
