package org.cangnova.cangjie.runtime

import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.extensions.PluginId
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import kotlin.test.assertEquals

/** 以实际加载的产品描述符核验 PluginAware 装配，禁止从测试线程加载器猜测版本或安装目录。 */
class CangJiePluginRuntimeTest : BasePlatformTestCase() {
    fun testRuntimeMetadataBelongsToLoadedHostPlugin() {
        val installed = kotlin.test.assertNotNull(PluginManagerCore.getPlugin(PluginId.getId("org.cangnova.cangjie")))
        val runtime = CangJiePluginRuntime.getInstance()
        assertEquals(installed.version, runtime.version)
        assertEquals(installed.pluginPath, runtime.pluginPath)
    }
}
