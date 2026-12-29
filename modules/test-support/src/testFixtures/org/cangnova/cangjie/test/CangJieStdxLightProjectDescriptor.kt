package org.cangnova.cangjie.test

import com.intellij.openapi.module.Module
import com.intellij.openapi.roots.ContentEntry
import com.intellij.openapi.roots.ModifiableRootModel
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.vfs.LocalFileSystem
import org.cangnova.cangjie.CangJiePluginDisposable
import java.nio.file.Path
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile

/**
 * 带官方 stdx 的源码测试项目。SDK 与附加库分别挂载，保持实际包目录与 CJO 身份。
 * 附加库来自运行配置明确提供的 stdx 包目录，不复制到 SDK fixture，也不生成替代声明。
 */
class CangJieStdxLightProjectDescriptor(
    private val stdxRoot: Path,
    private val sdkHome: Path,
) : CangJieLightProjectDescriptor() {
    override fun configureModule(module: Module, model: ModifiableRootModel, contentEntry: ContentEntry) {
        val packageRoot = stdxRoot
        require(packageRoot.isDirectory() && packageRoot.resolve("stdx.effect.cjo").isRegularFile()) {
            "Missing official stdx.effect CJO under $stdxRoot"
        }
        super.configureModule(module, model, contentEntry)
        // 整套 stdx 的 extend 和超类型查询可以访问任意 stdx 包，必须配套完整发行 SDK。
        CangJiePluginTestCaseBase.registerProjectToolchain(
            module.project,
            CangJiePluginDisposable.getInstance(module.project),
            sdkHome,
        )
        // CANGJIE_STDX_PATH 与安装 SDK 测试一致，直接指向含 stdx.*.cjo 的包目录。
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
                "Set CANGJIE_STDX_PATH to the official stdx package directory for stdx tests"
            }
            val configuredSdk = requireNotNull(System.getenv("CANGJIE_HOME")?.takeIf { it.isNotBlank() }) {
                "Set CANGJIE_HOME to the official SDK matching the stdx distribution"
            }
            val sdkHome = Path.of(configuredSdk).toAbsolutePath().normalize()
            require(sdkHome.resolve("modules").isDirectory()) { "Missing official SDK modules under $sdkHome" }
            return CangJieStdxLightProjectDescriptor(Path.of(configured).toAbsolutePath().normalize(), sdkHome)
        }
    }
}
