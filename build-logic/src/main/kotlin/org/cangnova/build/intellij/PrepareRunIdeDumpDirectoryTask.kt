package org.cangnova.build.intellij

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import java.nio.file.Files

/** 为 runIde 的 JVM 堆转储配置准备输出目录。 */
abstract class PrepareRunIdeDumpDirectoryTask : DefaultTask() {
    @get:OutputDirectory
    abstract val dumpDirectory: DirectoryProperty

    @TaskAction
    fun createDumpDirectory() {
        Files.createDirectories(dumpDirectory.get().asFile.toPath())
    }
}
