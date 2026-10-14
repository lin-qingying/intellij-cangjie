plugins {
    id("cangjie.intellij-module")
}

dependencies {
    implementation(project(":modules:foundation"))
    implementation(project(":modules:domain:toolchain"))
    implementation(project(":modules:domain:project-model"))
    implementation(project(":modules:ide:base"))
    compileOnly(libs.cangjieCommonForIde)
    compileOnly(libs.cangjiePsiForIde)

    testImplementation(kotlin("test"))
    testImplementation(libs.junit4)
}
