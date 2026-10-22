import org.jetbrains.intellij.platform.gradle.TestFrameworkType
import org.jetbrains.intellij.platform.gradle.extensions.IntelliJPlatformDependenciesExtension
import org.gradle.api.tasks.SourceSetContainer

plugins {
    id("cangjie.intellij-module")
    `java-test-fixtures`
}

dependencies.extensions
    .getByType(IntelliJPlatformDependenciesExtension::class.java)
    .testFramework(TestFrameworkType.Platform)

extensions.getByType(SourceSetContainer::class.java).apply {
    named("main") {
        java.setSrcDirs(emptyList<String>())
        resources.setSrcDirs(listOf("src/main/resources"))
    }
    named("test") {
        java.setSrcDirs(emptyList<String>())
        resources.setSrcDirs(emptyList<String>())
    }
}
