plugins {
    id("cangjie.intellij-module")
}

dependencies {
    implementation(project(":modules:foundation"))
    implementation(libs.cangjieCommonForIde)

    testImplementation(kotlin("test"))
    testImplementation(libs.junit4)
}
