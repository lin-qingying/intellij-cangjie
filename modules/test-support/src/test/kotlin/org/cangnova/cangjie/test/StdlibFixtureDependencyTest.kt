package org.cangnova.cangjie.test

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** 验证 SDK 夹具入口的自引用、传递导入以及缺失文件诊断。 */
class StdlibFixtureDependencyTest {
    private val root = CangJiePluginTestCaseBase.locateStdlibFixtureRoot().toAbsolutePath().normalize()

    @Test
    fun objectPoolIncludesTransitiveImportsOnly() {
        val files = CangJiePluginTestCaseBase.stdlibDependencyClosure(
            root, listOf("std/std.objectpool.cjo", "std/std.core.cjo"),
        )
        val packages = setOf("objectpool", "core", "collection.concurrent", "collection", "sync", "time", "convert")
        assertEquals(packages.map { root.resolve("std/std.$it.cjo") }.toSet(), files)
    }

    @Test
    fun missingEntryFailsBeforeCreatingToolchain() {
        assertFailsWith<IllegalArgumentException> {
            CangJiePluginTestCaseBase.stdlibDependencyClosure(root, listOf("std/not-present.cjo"))
        }
    }
}
