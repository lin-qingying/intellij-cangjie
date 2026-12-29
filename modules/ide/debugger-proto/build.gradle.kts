import org.jetbrains.intellij.platform.gradle.TestFrameworkType

plugins {
    id("cangjie.intellij-module-protobuf")
}

dependencies {
    implementation(project(":modules:foundation"))
    implementation(project(":modules:domain:toolchain"))
    implementation(project(":modules:domain:project-model"))
    implementation(project(":modules:domain:telemetry"))
    implementation(project(":modules:ide:debugger-api"))
    implementation(project(":modules:ide:base"))
    compileOnly(libs.cangjiePsiForIde)
    compileOnly(libs.cangjieCommonForIde)
    // PTY4J 由目标 IDE 提供；263 已拆成独立平台插件，由 profile 显式声明。
    implementation(libs.bundles.protobuf)
    // 此模块的真实进程信号测试需要平台 Application/fixture，与普通协议依赖分开声明。
    intellijPlatform { testFramework(TestFrameworkType.Platform) }
    testImplementation(kotlin("test"))
    testImplementation(libs.junit4)
}

protobuf {
    protoc {
        artifact = "com.google.protobuf:protoc:3.24.4"
    }

    plugins {
        create("grpc") {
            artifact = "io.grpc:protoc-gen-grpc-java:1.58.0"
        }
    }

    generateProtoTasks {
        all().forEach {
            it.plugins {
                create("grpc")
            }
        }
    }
}
