package org.cangnova.build.intellij

import org.gradle.api.DefaultTask
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.InsnNode
import java.util.zip.ZipFile

/**
 * 生成仅供关闭截图的 testIdeUi worker 使用的类覆盖层。
 * Starter 261.27258.48 的 Driver 错误、关闭异常和进程超时会直接进入这两个采集入口，
 * 因此在采集前应用策略，保留上游调用方的异常、超时和进程清理逻辑。
 */
@CacheableTask
abstract class PrepareUiTestScreenshotPolicyTask : DefaultTask() {
    @get:Classpath
    abstract val starterClasspath: ConfigurableFileCollection

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun prepare() {
        disableCapture(
            "com/intellij/driver/client/impl/DriverImpl",
            "(Ljava/lang/String;)Ljava/lang/String;",
            Opcodes.ARETURN,
        )
        disableCapture(
            "com/intellij/ide/starter/utils/UtilsKt",
            "(Ljava/nio/file/Path;Ljava/lang/String;Z)V",
            Opcodes.RETURN,
        )
    }

    private fun disableCapture(className: String, descriptor: String, returnOpcode: Int) {
        val entry = "$className.class"
        val contents = checkNotNull(starterClasspath.files.firstNotNullOfOrNull { file ->
            if (file.extension != "jar" || !file.isFile) return@firstNotNullOfOrNull null
            ZipFile(file).use { jar ->
                val original = jar.getEntry(entry) ?: return@use null
                jar.getInputStream(original).use { it.readBytes() }
            }
        }) { "Cannot locate $entry on the UI test classpath" }

        val node = ClassNode()
        ClassReader(contents).accept(node, 0)
        val method = checkNotNull(node.methods.singleOrNull { it.name == "takeScreenshot" && it.desc == descriptor }) {
            "Screenshot policy requires a verified capture method in $className: $descriptor"
        }
        method.instructions.clear()
        method.tryCatchBlocks.clear()
        method.localVariables?.clear()
        method.visibleLocalVariableAnnotations?.clear()
        method.invisibleLocalVariableAnnotations?.clear()
        if (returnOpcode == Opcodes.ARETURN) method.instructions.add(InsnNode(Opcodes.ACONST_NULL))
        method.instructions.add(InsnNode(returnOpcode))
        method.maxStack = if (returnOpcode == Opcodes.ARETURN) 1 else 0

        val output = outputDirectory.file(entry).get().asFile
        output.parentFile.mkdirs()
        val writer = ClassWriter(0)
        node.accept(writer)
        output.writeBytes(writer.toByteArray())
    }
}
