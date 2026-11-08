plugins {
    id("cangjie.intellij-module")
}

dependencies {
    implementation(project(":modules:foundation"))
    implementation(project(":modules:domain:toolchain"))
    implementation(project(":modules:ide:ux"))
    implementation(libs.cangjieCommonForIde)
    implementation(libs.cangjiePsiForIde)
    // stdlib 搜索根变化时需要发布全局模块状态事件，让分析层丢弃并重建 builtins/library session。
    compileOnly(libs.cangjieAnalysisApiForIde)

    testImplementation(kotlin("test"))
    testImplementation(libs.junit4)
}
