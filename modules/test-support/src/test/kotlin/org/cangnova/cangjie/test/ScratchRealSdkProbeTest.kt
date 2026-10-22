/*
 * Scratch: real-SDK probe, deleted after the run.
 */

package org.cangnova.cangjie.test

import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.testFramework.LightProjectDescriptor
import kotlin.test.assertTrue

/**
 * 用真实 SDK（46 个 .cjo）而非 slim fixture 复现 stdlib 顶层函数调用。
 */
class ScratchRealSdkProbeTest : CangJieLightPlatformCodeInsightFixtureTestCase() {

    override fun getProjectDescriptor(): LightProjectDescriptor = CangJieLightProjectDescriptor.INSTANCE

    private lateinit var libraryName: String

    override fun setUp() {
        super.setUp()
        val sdkHome = REAL_SDK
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
        println("PROBE[$name] -> ${if (errors.isEmpty()) "CLEAN" else errors.joinToString(" | ") { it.description ?: "?" }}")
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

    private companion object {
        private val REAL_SDK: java.nio.file.Path =
            java.nio.file.Paths.get("C:/Users/lin17/.cangjie/sdks/cangjie-1.0.5")
    }
}

internal object CangJieSdkConfigProbe {
    fun stdlibPathOf(project: com.intellij.openapi.project.Project): String =
        org.cangnova.cangjie.toolchain.api.CjProjectSdkConfig.getInstance(project).getProjectSdk()?.stdlibPath.toString()
}