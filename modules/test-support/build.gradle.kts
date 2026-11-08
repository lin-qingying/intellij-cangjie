plugins {
    id("cangjie.test-support")
}

sourceSets {
    testFixtures {
        java.srcDirs("src/testFixtures")
        resources.srcDirs("src/testFixturesResources")
    }
}

dependencies {
    testFixturesImplementation(project(":modules:foundation"))
    testFixturesImplementation(project(":modules:ide:base"))
    testFixturesImplementation(project(":modules:domain:project-model"))
    testFixturesImplementation(project(":modules:domain:toolchain"))
    testFixturesApi("org.cangnova.cangjie:cangjie-frontend-test-infrastructure:${providers.gradleProperty("cangjieVersion").get()}")
    testFixturesImplementation(libs.cangjieCommonForIde)
    testFixturesImplementation(libs.cangjiePsiForIde)
    testFixturesImplementation(libs.cangjieCfirForIde)
    testFixturesImplementation(libs.cangjieAnalysisApiForIde)
    testFixturesImplementation(libs.cangjieAnalysisApiCfirForIde)
    testFixturesImplementation(libs.cangjieAnalysisApiStandaloneForIde)
    testFixturesImplementation(kotlin("test"))
    testFixturesImplementation("junit:junit:4.13.2")
    testFixturesImplementation("org.junit.jupiter:junit-jupiter-api:5.12.0")

    testImplementation(testFixtures(project(":modules:test-support")))
    testImplementation(project(":modules:foundation"))
    testImplementation(project(":modules:ide:base"))
    testImplementation(project(":modules:domain:project-model"))
    testImplementation(project(":modules:domain:package-manager"))
    testImplementation(project(":modules:domain:toolchain"))
    testImplementation(libs.cangjieAnalysisApiForIde)
    // `.cjo` 反编译链（BuiltinsVirtualFileProvider / CjDecompiledFile）随 analysis-api-cfir 分发，
    // testFixtures 已有该依赖，但 test 源集要独立声明，否则反编译相关测试编译不过。
    testImplementation(libs.cangjieAnalysisApiCfirForIde)
    testImplementation(kotlin("test"))
    testImplementation("junit:junit:4.13.2")
}

// 测试宿主描述符只打进一个独立 jar，且只进本模块测试的 classpath：
// 插件沙箱的 lib 目录里带 `META-INF/plugin.xml` 的 jar 会被平台当作插件加载，
// 而 main 源集的资源会随 testFixtures 依赖进入消费者（product / ide.base / ide.project）的测试，
// 在那里重复注册生产服务会报 `CjSdkRegistry is already registered`。
val hostPluginDescriptorJar = tasks.register<Jar>("hostPluginDescriptorJar") {
    archiveBaseName.set("cangjie-test-host-descriptor")
    destinationDirectory.set(layout.buildDirectory.dir("libs"))
    from(layout.projectDirectory.dir("src/test/hostPlugin"))
}

// 模块级 IDE 集成测试可显式选用同一测试宿主；描述符不会随 testFixtures 自动传播。
configurations.create("testHostPluginDescriptor") {
    isCanBeConsumed = true
    isCanBeResolved = false
    outgoing.artifact(hostPluginDescriptorJar)
}

dependencies {
    testRuntimeOnly(files(hostPluginDescriptorJar))
    // 被聚合的 `ide/base` 描述符引用了 code-insight 实现类，`ide/base` 对这些模块是 compileOnly，
    // 不显式声明就 `NoClassDefFoundError: CangJieCodeStyleSettings`。
    testRuntimeOnly(libs.cangjieCodeInsightForIde)
    testRuntimeOnly(libs.cangjieCodeInsightCompletionForIde)
    testRuntimeOnly(libs.cangjieCodeInsightFormattingForIde)
    testRuntimeOnly(libs.cangjieCodeInsightFoldingForIde)
    testRuntimeOnly(libs.cangjieCodeInsightHintsForIde)
    testRuntimeOnly(libs.cangjieCodeInsightHighlightingForIde)
    testRuntimeOnly(libs.cangjieCodeInsightRefactoringForIde)
}
