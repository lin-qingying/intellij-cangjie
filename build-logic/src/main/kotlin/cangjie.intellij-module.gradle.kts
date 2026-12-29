import org.jetbrains.intellij.platform.gradle.IntelliJPlatformType
import org.jetbrains.intellij.platform.gradle.extensions.IntelliJPlatformDependenciesExtension
import org.cangnova.build.intellij.FrontendReleaseSet

plugins {
    id("cangjie.kotlin-module")
    id("org.jetbrains.intellij.platform.module")
}

val ideToRunType = (project.findProperty("ideToRunType") ?: project.findProperty("baseIDE"))
    ?.toString()
    ?: error("Missing Gradle project property 'ideToRunType' or 'baseIDE'")
val ideRunVersion = project.findProperty("ideRunVersion")?.toString()
    ?: error("Missing Gradle project property 'ideRunVersion'")
val ideLocalPath = providers.gradleProperty("ideLocalPath")
if (ideLocalPath.isPresent) FrontendReleaseSet.validateLocalIde(file(ideLocalPath.get()), ideRunVersion)

dependencies.extensions
    .getByType(IntelliJPlatformDependenciesExtension::class.java)
    .apply {
        // 子模块显式声明同一平台目标，避免 Gradle 9 在模型同步/依赖报告中跨项目解析根平台配置。
        if (ideLocalPath.isPresent) {
            local(ideLocalPath.get())
        } else {
            create(IntelliJPlatformType.fromCode(ideToRunType), ideRunVersion)
        }
        bundledPlugins(
            "org.toml.lang",
            "com.intellij.copyright",
            *requireNotNull(project.findProperty("platformBundledPlugins")).toString().split(',').filter(String::isNotBlank).toTypedArray(),
        )
        bundledModules(
            "com.intellij.modules.json",
            "intellij.platform.lsp",
            // 调试器、运行配置和宏调试接线共同使用 XDebugger API 及源码位置类型。
            "intellij.platform.debugger",
            "intellij.platform.debugger.impl.shared",
            "intellij.platform.debugger.impl.ui",
        )
    }
