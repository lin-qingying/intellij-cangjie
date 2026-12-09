package org.cangnova.build.intellij

import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.TaskAction
import org.gradle.work.DisableCachingByDefault
import java.nio.file.Files
import java.nio.file.LinkOption

/** 在 UI 测试启动前清理无存活 owner 的隔离沙箱；任务状态不捕获 Gradle 脚本对象。 */
@DisableCachingByDefault(because = "Sandbox ownership is live process state")
abstract class CleanIdeUiSandboxesTask : DefaultTask() {
    @get:Internal
    abstract val sandboxRoot: DirectoryProperty

    @TaskAction
    fun cleanOrphans() {
        val configuredRoot = sandboxRoot.get().asFile.toPath()
        if (!Files.isDirectory(configuredRoot)) return
        val allowedRoot = configuredRoot.toRealPath()
        Files.walk(allowedRoot).use { paths ->
            val sandboxes = paths.filter {
                Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS) && it.fileName.toString().startsWith("cj-ui-")
            }.toList()
            for (sandbox in sandboxes) {
                val resolved = sandbox.toRealPath()
                check(resolved.startsWith(allowedRoot) && resolved != allowedRoot)
                val ownerFile = resolved.resolve("owner.pid")
                val ownerAlive = Files.exists(ownerFile) && ProcessHandle.of(Files.readString(ownerFile).trim().toLong())
                    .map { it.isAlive }.orElse(false)
                if (ownerAlive) continue
                Files.walk(resolved).use { entries ->
                    entries.sorted(Comparator.reverseOrder()).forEach(Files::deleteIfExists)
                }
            }
        }
    }
}
