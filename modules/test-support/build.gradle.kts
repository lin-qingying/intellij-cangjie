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
    testImplementation(project(":modules:domain:toolchain"))
    testImplementation(libs.cangjieAnalysisApiForIde)
    // `.cjo` 反编译链（BuiltinsVirtualFileProvider / CjDecompiledFile）随 analysis-api-cfir 分发，
    // testFixtures 已有该依赖，但 test 源集要独立声明，否则反编译相关测试编译不过。
    testImplementation(libs.cangjieAnalysisApiCfirForIde)
    testImplementation(kotlin("test"))
    testImplementation("junit:junit:4.13.2")
}
