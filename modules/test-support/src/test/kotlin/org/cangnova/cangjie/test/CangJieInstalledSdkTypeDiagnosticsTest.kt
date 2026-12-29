/*
 * Copyright 2026 LinQingYing. and contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */

package org.cangnova.cangjie.test

import com.google.gson.JsonParser
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.LightProjectDescriptor
import org.cangnova.cangjie.toolchain.api.CjProjectSdkConfig
import org.cangnova.cangjie.analysis.api.analyze
import org.cangnova.cangjie.analysis.api.permissions.allowAnalysisOnEdt
import org.cangnova.cangjie.analysis.api.resolution.CaFunctionCall
import org.cangnova.cangjie.analysis.api.resolution.calls
import org.cangnova.cangjie.analysis.api.symbols.name
import org.cangnova.cangjie.psi.CjCallExpression
import org.cangnova.cangjie.psi.CjFile
import org.junit.Assume.assumeTrue
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertTrue

/**
 * 用当前 CANGJIE_HOME 中实际安装的 .cjo 检查 IDE 高亮链路。
 *
 * 设置不同 CANGJIE_HOME 分别运行同一个用例，可覆盖 SDK 版本差异；没有配置真实 SDK 时跳过。
 */
class CangJieInstalledSdkTypeDiagnosticsTest : CangJieLightPlatformCodeInsightFixtureTestCase() {

    private val libraryNames = mutableListOf<String>()

    override fun getProjectDescriptor(): LightProjectDescriptor = CangJieLightProjectDescriptor.INSTANCE

    override fun setUp() {
        super.setUp()
        val sdkHome = System.getenv("CANGJIE_HOME")?.let(Path::of)
        assumeTrue(
            "Set CANGJIE_HOME to an installed Cangjie SDK to run this integration test",
            sdkHome != null &&
                Files.isRegularFile(sdkHome.resolve("bin").resolve("cjc.exe")),
        )
        CangJiePluginTestCaseBase.registerProjectToolchain(
            project = project,
            parentDisposable = testRootDisposable,
            sdkHome = requireNotNull(sdkHome),
            displayName = "Installed Cangjie SDK",
        )
    }

    override fun tearDown() {
        try {
            val module = ModuleManager.getInstance(project).modules.single()
            libraryNames.forEach { name -> CangJieConfigLibraryUtil.removeLibrary(module, name) }
            libraryNames.clear()
        } finally {
            super.tearDown()
        }
    }

    /** 按生产项目的库装配入口挂载真实 CJO，保证测试覆盖库 session 与 SDK builtins 的共同可见性。 */
    private fun registerLibrary(name: String, root: Path) {
        val module = ModuleManager.getInstance(project).modules.single()
        val virtualRoot = requireNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(root)) {
            "Cannot find installed CJO library root: $root"
        }
        val libraryName = "$name-${getTestName(true)}"
        CangJieConfigLibraryUtil.addLibrary(module, libraryName, virtualRoot)
        libraryNames += libraryName
    }

    fun testSubtypeAssignmentAndArrayVarargByteArgumentHaveNoErrorHighlights() {
        configureCangJieByText(
            """
            import std.io.ByteBuffer
            import std.net.StreamingSocket

            abstract class TlsSocket <: StreamingSocket {}

            class MariaConnection {
                var socket: StreamingSocket

                init(socket: StreamingSocket) {
                    this.socket = socket
                }
            }

            func writeNullTerminated(buffer: ByteBuffer, value: Array<Byte>): Unit {
                buffer.write(value)
                buffer.write()
                buffer.write(0x00)
                buffer.write(0x00, 0xFF)
            }

            func writeSingleByte(value: Byte): Unit {}

            func probe(
                connection: MariaConnection,
                tls: TlsSocket,
                buffer: ByteBuffer,
                value: Array<Byte>
            ): Unit {
                connection.socket = tls
                writeNullTerminated(buffer, value)
                writeSingleByte(0x00)
            }
            """.trimIndent(),
        )

        assertNoErrorHighlights("Installed SDK Array<Byte> calls and subtype assignment")
    }

    /**
     * 直接导入 stdx 的 TlsSocket，覆盖 stdx.net.tls → std.net → std.io → std.core 的 CJO 引用链。
     * CANGJIE_STDX_PATH 必须指向与当前 SDK 配套的 stdx 二进制目录。
     */
    fun testInstalledStdxTlsHandshakeAndUnqualifiedArrayVarargWriteHaveNoErrorHighlights() {
        val stdxRoot = System.getenv("CANGJIE_STDX_PATH")?.let(Path::of)
        assumeTrue(
            "Set CANGJIE_STDX_PATH to the stdx binary library matching CANGJIE_HOME",
            stdxRoot != null && Files.isRegularFile(stdxRoot.resolve("stdx.net.tls.cjo")),
        )
        val sdk = requireNotNull(CjProjectSdkConfig.getInstance(project).getProjectSdk())
        registerLibrary("stdlib", sdk.stdlibPath)
        registerLibrary("stdx", requireNotNull(stdxRoot))
        // stdx 1.1.3 将该枚举移入 tls.common；测试按配套库的发行元数据选择已验证的源码导入。
        val stdxMetadata = JsonParser.parseString(Files.readString(stdxRoot.parent.parent.resolve("package.json")))
            .asJsonObject
        val certificateVerifyModeImport = when (val compilerVersion = stdxMetadata["cjc_version"].asString) {
            "1.0.5" -> "import stdx.net.tls.CertificateVerifyMode"
            "1.1.3" -> "import stdx.net.tls.common.CertificateVerifyMode"
            else -> error("No TLS fixture imports are defined for Cangjie SDK $compilerVersion")
        }

        configureCangJieByText(
            """
            import std.collection.Map
            import std.io.ByteBuffer
            import std.net.StreamingSocket
            import stdx.net.tls.*
            $certificateVerifyModeImport

            class MariaConnection {
                var socket: StreamingSocket

                init(socket: StreamingSocket) {
                    this.socket = socket
                }
            }

            private func sslHandshake(connection: MariaConnection, sslMode: String, params: Map<String, String>) {
                var config = TlsClientConfig()
                if (sslMode == "preferred" || sslMode == "required" || sslMode == "verify_ca") {
                    config.verifyMode = CertificateVerifyMode.TrustAll
                }
                let tls: TlsSocket = TlsSocket.client(connection.socket, clientConfig: config)
                tls.handshake()
                connection.socket = tls
            }

            extend ByteBuffer {
                public func writeNullTerminated(value: Array<Byte>): Unit {
                    write(value)
                    write(0x00)
                }
            }
            """.trimIndent(),
        )

        assertNoErrorHighlights("Installed stdx TLS handshake and ByteBuffer Array<Byte> calls")
    }

    private fun assertNoErrorHighlights(scenario: String) {
        val errors = myFixture.doHighlighting(HighlightSeverity.ERROR)
        val source = myFixture.file.text
        val renderedErrors = errors.joinToString("\n") { error ->
            val start = error.actualStartOffset.coerceIn(0, source.length)
            val end = error.actualEndOffset.coerceIn(start, source.length)
            "[" + error.description + "]@" + start + ".." + end + ": " + source.substring(start, end)
        }
        val callSignatures = if (errors.isEmpty()) "" else allowAnalysisOnEdt {
            analyze(myFixture.file as CjFile) {
                PsiTreeUtil.findChildrenOfType(myFixture.file, CjCallExpression::class.java)
                    .filter { it.text.contains("client(") || it.text.contains("handshake(") }
                    .joinToString("\n") { call ->
                        val info = call.resolveToCall()
                        "${call.text}: ${info?.javaClass?.name}; " + info?.calls
                            ?.filterIsInstance<CaFunctionCall<*>>()
                            ?.joinToString { candidate ->
                                val signature = candidate.partiallyAppliedSymbol.signature
                                "${signature.symbol.name}: " + signature.valueParameters.joinToString { parameter ->
                                    "${parameter.symbol.name}:${parameter.returnType.presentation}" +
                                        ", named=${parameter.symbol.isNamed}, default=${parameter.symbol.hasDefaultValue}"
                                }
                            }
                    }
            }
        }
        assertTrue(
            errors.isEmpty(),
            "$scenario should have no error highlights: $renderedErrors\n$callSignatures",
        )
    }
}
