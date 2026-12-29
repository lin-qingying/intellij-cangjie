package org.cangnova.cangjie.runtime

import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.extensions.PluginAware
import com.intellij.openapi.extensions.PluginDescriptor
import java.nio.file.Path

/**
 * 插件运行元数据的公开平台边界。
 *
 * IntelliJ 在装配扩展时注入所属描述符；消费者不扫描内部插件注册表，也不推测线程上下文加载器。
 */
interface CangJiePluginRuntime {
    val version: String
    val pluginPath: Path

    companion object {
        private val EP = ExtensionPointName.create<CangJiePluginRuntime>("org.cangnova.cangjie.pluginRuntime")

        fun getInstance(): CangJiePluginRuntime = EP.extensionList.single()
    }
}

/** 描述符由 PluginAware 的平台装配协议提供，插件版本与安装目录始终来自同一个所属插件。 */
class CangJiePluginRuntimeImpl : CangJiePluginRuntime, PluginAware {
    private lateinit var descriptor: PluginDescriptor

    override fun setPluginDescriptor(pluginDescriptor: PluginDescriptor) {
        check(pluginDescriptor.pluginId.idString == "org.cangnova.cangjie") {
            "仓颉运行元数据扩展必须属于仓颉宿主插件：${pluginDescriptor.pluginId}"
        }
        descriptor = pluginDescriptor
    }

    override val version: String
        get() = requireNotNull(descriptor.version) { "仓颉插件描述符缺少发布版本" }

    override val pluginPath: Path
        get() = descriptor.pluginPath
}
