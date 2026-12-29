package org.cangnova.cangjie.test

import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.testFramework.LightProjectDescriptor
import java.nio.file.Path
import kotlin.test.assertTrue

/**
 * 使用当前 CANGJIE_HOME 验证真实标准库顶层调用与用户声明的高亮结果。
 */
class ScratchRealSdkProbeTest : CangJieLightPlatformCodeInsightFixtureTestCase() {

    override fun getProjectDescriptor(): LightProjectDescriptor = CangJieLightProjectDescriptor.INSTANCE

    override fun setUp() {
        super.setUp()
        val sdkHome = Path.of(requireNotNull(System.getenv("CANGJIE_HOME")) { "请配置 CANGJIE_HOME" })
        assertTrue(sdkHome.toFile().isDirectory, "本机没有真实 SDK：$sdkHome")

        // 直接把真实 SDK 注册为项目 toolchain；不注册项目库 = 修复后的生产形态（只有 builtins 一条通道）。
        CangJiePluginTestCaseBase.registerProjectToolchain(
            project = project,
            parentDisposable = testRootDisposable,
            sdkHome = sdkHome,
            displayName = "Real Cangjie SDK",
        )
        println("PROBE[stdlibPath] = " + CangJieSdkConfigProbe.stdlibPathOf(project))
    }

    private fun probe(name: String, text: String) {
        configureCangJieByText(text)
        val errors = myFixture.doHighlighting(HighlightSeverity.ERROR)
        assertTrue(errors.isEmpty(), "$name：${errors.joinToString(" | ")}")
    }

    fun testProbeReturnType() {
        probe(
            "String return type",
            """
            func aaa(): String {
                return ""
            }
            """.trimIndent(),
        )
    }

    fun testProbePrintlnZeroArg() {
        probe(
            "println()",
            """
            func aaa(): String {
                println()
                return ""
            }
            """.trimIndent(),
        )
    }

    fun testProbePrintlnOneArg() {
        probe(
            "println(str)",
            """
            func aaa(): String {
                println("hi")
                return ""
            }
            """.trimIndent(),
        )
    }

    fun testProbeUserCall() {
        probe(
            "user-call",
            """
            func helper(x: Int64): Int64 { x }
            func aaa(): Int64 {
                return helper(1)
            }
            """.trimIndent(),
        )
    }
}

internal object CangJieSdkConfigProbe {
    fun stdlibPathOf(project: com.intellij.openapi.project.Project): String =
        org.cangnova.cangjie.toolchain.api.CjProjectSdkConfig.getInstance(project).getProjectSdk()?.stdlibPath.toString()
}
