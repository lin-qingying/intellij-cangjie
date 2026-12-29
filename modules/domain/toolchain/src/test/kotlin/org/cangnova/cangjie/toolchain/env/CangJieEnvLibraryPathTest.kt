package org.cangnova.cangjie.toolchain.env

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 未设置继承库路径是合法系统状态，SDK 自身的运行库目录必须完整保留。 */
class CangJieEnvLibraryPathTest {
    @Test
    fun `unix environments preserve sdk runtime when inherited library path is absent`() {
        for ((os, variable) in listOf("linux" to "LD_LIBRARY_PATH", "darwin" to "DYLD_LIBRARY_PATH")) {
            val home = Files.createTempDirectory("cangjie-env-$os")
            val runtime = home.resolve("runtime/lib/${os}_${getArchName()}_cjnative")
            Files.createDirectories(runtime)
            try {
                val environment = if (os == "linux") CangJieEnv.UnixCangJieEnv(home) else CangJieEnv.MacCangJieEnv(home)
                val values = environment.getEnvVars()
                assertEquals(home.toString(), values["CANGJIE_HOME"])
                val paths = requireNotNull(values[variable]).replace('\\', '/')
                assertTrue(paths.startsWith("${runtime.toString().replace('\\', '/')}:"))
                assertTrue(paths.contains(":${home.resolve("tools/lib").toString().replace('\\', '/')}"))
                assertFalse(":null" in paths)
                System.getenv(variable)?.let { inherited -> assertTrue(requireNotNull(values[variable]).endsWith(inherited)) }
            } finally {
                Files.walk(home).use { files -> files.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
            }
        }
    }
}
