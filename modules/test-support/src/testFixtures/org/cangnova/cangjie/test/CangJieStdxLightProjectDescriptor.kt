package org.cangnova.cangjie.test

import com.intellij.openapi.module.Module
import com.intellij.openapi.roots.ContentEntry
import com.intellij.openapi.roots.ModifiableRootModel
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.vfs.LocalFileSystem
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile

/**
 * 带官方 stdx 的源码测试项目。SDK 与附加库分别挂载，保持实际包目录与 CJO 身份。
 * 附加库来自运行配置明确提供的 static 根目录，不复制到 SDK fixture，也不生成替代声明。
 */
class CangJieStdxLightProjectDescriptor(private val stdxRoot: Path) : CangJieStdlibLightProjectDescriptor(
    "std.cjo", "std/std.core.cjo", "std/std.ast.cjo", "std/std.collection.cjo", "std/std.objectpool.cjo",
) {
    override fun configureModule(module: Module, model: ModifiableRootModel, contentEntry: ContentEntry) {
        val packageRoot = stdxRoot.resolve("stdx")
        require(packageRoot.isDirectory() && packageRoot.resolve("stdx.effect.cjo").isRegularFile()) {
            "Missing official stdx.effect CJO under $stdxRoot"
        }
        super.configureModule(module, model, contentEntry)
        // 挂载官方 package 目录；CANGJIE_STDX_PATH 仍指向实际发行包的 static 根。
        val root = checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(packageRoot))
        val library = model.moduleLibraryTable.createLibrary("CangJie stdx")
        library.modifiableModel.apply {
            addRoot(root, OrderRootType.CLASSES)
            commit()
        }
    }

    companion object {
        /** 只有请求 stdx profile 时才读取必需配置；普通 stdlib 测试沿原 descriptor 执行。 */
        fun fromConfiguredStdx(): CangJieStdxLightProjectDescriptor {
            val configured = requireNotNull(System.getenv("CANGJIE_STDX_PATH")?.takeIf { it.isNotBlank() }) {
                "Set CANGJIE_STDX_PATH to the official stdx static directory for stdx tests"
            }
            return CangJieStdxLightProjectDescriptor(Path.of(configured).toAbsolutePath().normalize())
        }
    }
}
