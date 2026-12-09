/*
 * Copyright 2026 LinQingYing. and contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 */

package org.cangnova.cangjie.test

import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.LightProjectDescriptor
import org.cangnova.cangjie.toolchain.api.CjProjectSdkConfig
import kotlin.test.assertTrue

/**
 * 标准库解析诊断的端到端回归测试。
 *
 * 守的是用户实际看到的症状，而不是模块图形状。IDE 宿主把 `sdk.stdlibPath` 同时交给两条通道：
 * builtins 搜索根与项目级 stdlib 库。低阶 session 工厂又把 builtins 的 symbol provider
 * 无条件并入每个 source session，于是同一个包被反序列化两次 —— `String` 这类 class-like
 * 候选数 ≥2 触发 `AMBIGUOUS_USE`（`CfirTypeResolver.classifierRedeclarationAmbiguity`）。
 *
 * 代码取自真实报障样例：`func aaa(abb: Int64): String { println(); 1 }`。
 */
class CangJieStdlibDiagnosticsEndToEndTest : CangJieLightPlatformCodeInsightFixtureTestCase() {

    override fun getProjectDescriptor(): LightProjectDescriptor = CangJieStdlibLightProjectDescriptor.INSTANCE

    private lateinit var libraryName: String

    override fun setUp() {
        super.setUp()
        // light project 在同一个测试类内复用，同名项目库第二次创建会报
        // "Project library named ... already exists"，因此按测试方法命名并在 tearDown 清理。
        libraryName = "stdlib-${getTestName(true)}"
        registerStdlibProjectLibrary()
    }

    override fun tearDown() {
        try {
            ModuleManager.getInstance(project).modules.firstOrNull()?.let { module ->
                CangJieConfigLibraryUtil.removeLibrary(module, libraryName)
            }
        } finally {
            super.tearDown()
        }
    }

    /**
     * light project descriptor 只注册 toolchain，不建项目库；生产里由
     * `CjWorkspaceModelSync.syncProjectStdlibLibrary` 把同一个目录登记成项目级共享库。
     *
     * 少了这一步，两条通道里只有 builtins 一条，双挂载根本复现不出来，用例会空转绿灯。
     */
    private fun registerStdlibProjectLibrary() {
        val sdk = requireNotNull(CjProjectSdkConfig.getInstance(project).getProjectSdk()) {
            "light project descriptor 应当已经注册了仓颉 toolchain。"
        }
        val module = requireNotNull(ModuleManager.getInstance(project).modules.firstOrNull()) {
            "light project 应当至少有一个 module。"
        }
        val stdlibRoot = requireNotNull(
            LocalFileSystem.getInstance().refreshAndFindFileByNioFile(sdk.stdlibPath)
        ) { "无法把 SDK 标准库目录映射进 VFS：${sdk.stdlibPath}" }
        CangJieConfigLibraryUtil.addLibrary(module, libraryName, stdlibRoot)
    }

    /**
     * 返回类型标注 `String` 不应触发 `AMBIGUOUS_USE`。
     *
     * 函数体返回字符串字面量，让本用例只针对"重复挂载"这一条根因，
     * 不与返回类型不匹配混在一起。
     */
    fun testStdlibReturnTypeIsNotAmbiguous() {
        val diagnostics = errorsFor(
            """
            func aaa(abb: Int64): String {
                return ""
            }
            """.trimIndent(),
        )

        assertNoAmbiguousUse(diagnostics)
    }

    /**
     * 结构体字段类型取自标准库时同样不应触发 `AMBIGUOUS_USE`。
     */
    fun testStdlibFieldTypeIsNotAmbiguous() {
        val diagnostics = errorsFor(
            """
            class Holder {
                let name: String
                init() {
                    this.name = ""
                }
            }
            """.trimIndent(),
        )

        assertNoAmbiguousUse(diagnostics)
    }

    /**
     * 返回 `Unit` 的标准库顶层函数必须可解析，不报 `NO_MATCH_FUNCTION_DECLARATION_FOR_CALL`。
     *
     * 回归背景（2026-10-05 定位并修复）：基础类型在语法层是独立的 `CjBasicType` 节点，
     * 既不是 `CjUserType` 也没有 classId。stub 反序列化路径
     * （`StubBasedCfirTypeDeserializer.simpleType`）此前只处理 function type 与 user type，
     * `typeSymbol()` 对 `CjBasicType` 返回 null，于是 `Unit` 被兜底成 `ConeErrorType`。
     * cjo 路径由 `CfirTypeDeserializer` 的 `TypeKind.Unit -> ConePrimitiveType.UNIT` 覆盖，
     * 所以缺陷只在 IDE 的 stub 路径上暴露。
     *
     * 放大机制：`println` 有 16 个重载且返回类型全是 `Unit`，全部返回类型失效后
     * `validCandidates` 为空，候选被打上 `InvalidCallableReturnTypeInOverloadSet`
     * （`CfirCallResolver`），最终映射成调用级 no-match 诊断。
     *
     * 官方 cjc 1.0.5 / 1.1.3 对同样代码编译通过（exit=0）。
     */
    fun testUnitReturningStdlibFunctionResolves() {
        for ((label, body) in unitReturningCalls) {
            val diagnostics = errorsFor(body)

            assertTrue(
                diagnostics.none { it.contains("NO_MATCH_FUNCTION_DECLARATION_FOR_CALL") },
                "`$label` 不应报无匹配重载，实际为：\n${diagnostics.joinToString("\n") { "  - $it" }}",
            )
        }
    }

    /**
     * 基础类型标注在各条类型来源下都应解析成功。
     *
     * 守住 `basicTypeOf` 的名称集合：语法层 `CjTokens.BASICTYPES` 里的每个 token 都要有
     * 对应 primitive，否则同样会退化成 `?!id:0` 错误类型。
     */
    fun testBasicTypeAnnotationsResolve() {
        val diagnostics = errorsFor(
            """
            func annotated(
                i8: Int8, i16: Int16, i32: Int32, i64: Int64, iN: IntNative,
                u8: UInt8, u16: UInt16, u32: UInt32, u64: UInt64, uN: UIntNative,
                f16: Float16, f32: Float32, f64: Float64,
                r: Rune, b: Bool, u: Unit, n: Nothing
            ) {}
            """.trimIndent(),
        )

        assertTrue(
            diagnostics.none { it.contains("UNRESOLVED_REFERENCE") || it.contains("NO_MATCH_FUNCTION_DECLARATION_FOR_CALL") },
            "基础类型标注不应报未解析，实际为：\n${diagnostics.joinToString("\n") { "  - $it" }}",
        )
    }

    /**
     * 表达式位置 primitive 限定符的端到端回归。
     *
     * 用户报障样例（mariadb-driver）：`extend ByteBuffer` 成员里写
     * `UInt8.fromLittleEndian(...)`，IDE 中 `UInt8` 与 `fromLittleEndian` 全部爆红，
     * 且扩到所有基本类型。CLI 管线（`CfirAnalysisLLTTestGenerated$Extend`）同形代码
     * 一直是绿的，缺陷只出现在 LL 会话装配路径上——builtins / 二进制库 session 缺
     * 分析基础组件集（`TypeComponents`、typeResolver、superTypeGraph 等），
     * checkers 经声明所属 session 触达时炸
     * `No 'TypeComponents' in array owner: LLCfirBuiltinsSession`（runIde 实证）。
     *
     * 本用例守住用户可见症状：primitive 作 static extend qualifier（`UInt8.f()`）
     * 与实例 extend 成员（`x.g()`）都必须解析，不报 UNRESOLVED_REFERENCE /
     * NOT_MEMBER_OF。
     */
    fun testPrimitiveStaticExtendQualifierResolves() {
        val diagnostics = errorsFor(
            """
            extend UInt8 {
                static func fromLE(a: Int64): UInt8 {
                    return 0u8
                }
                public func toLE(): Array<Byte> {
                    return [this]
                }
            }
            main() {
                let a = UInt8.fromLE(1)
                let b = a.toLE()
                return 0
            }
            """.trimIndent(),
        )

        assertTrue(
            diagnostics.none { it.contains("UNRESOLVED_REFERENCE") || it.contains("NOT_MEMBER_OF") },
            "primitive static/instance extend 限定符不应报未解析，实际为：\n${diagnostics.joinToString("\n") { "  - $it" }}",
        )
    }

    /**
     * IDE 高亮链路应接受接口子类型赋值，以及以 Array<Byte> 形参承接的 Byte vararg 元素。
     *
     * 普通 Byte 形参调用作为对照，确保这条路径覆盖的是 Array 形参的变参映射。
     */
    fun testSubtypeAssignmentAndArrayVarargByteArgumentHaveNoErrorHighlights() {
        val diagnostics = errorsFor(
            """
            interface StreamingSocket {}

            class TlsSocket <: StreamingSocket {}

            class MariaConnection {
                var socket: StreamingSocket

                init(socket: StreamingSocket) {
                    this.socket = socket
                }
            }

            class ByteBuffer {
                public func write(value: Array<Byte>): Unit {}
            }

            func writeNullTerminated(buffer: ByteBuffer, value: Array<Byte>): Unit {
                buffer.write(value)
                buffer.write(0x00)
            }

            func writeSingleByte(value: Byte): Unit {}

            func probe(connection: MariaConnection, tls: TlsSocket, buffer: ByteBuffer, value: Array<Byte>): Unit {
                connection.socket = tls
                writeNullTerminated(buffer, value)
                writeSingleByte(0x00)
            }
            """.trimIndent(),
        )

        assertTrue(
            diagnostics.isEmpty(),
            "合法的子类型赋值与 Array 变参 Byte 字面量不应显示错误高亮：\n" +
                diagnostics.joinToString("\n") { "  - $it" },
        )
    }

    /** 返回 `Unit` 的标准库顶层调用，覆盖零参与带参两种形态。 */
    private val unitReturningCalls = listOf(
        "println()" to "func t(): Unit {\n    println()\n}",
        "println(str)" to "func t(): Unit {\n    println(\"hi\")\n}",
        "返回 String 但体内调用 println" to
            "func aaa(abb: Int64): String {\n    println()\n    return \"\"\n}",
    )

    private fun errorsFor(text: String): List<String> {
        configureCangJieByText(text)
        return myFixture.doHighlighting(HighlightSeverity.ERROR)
            .map { error -> "[${error.description}] @ ${error.startOffset}..${error.endOffset}" }
    }

    private fun assertNoAmbiguousUse(diagnostics: List<String>) {
        assertTrue(
            diagnostics.none { it.contains("AMBIGUOUS_USE") },
            "标准库类型标注不应触发 AMBIGUOUS_USE，实际为：\n${diagnostics.joinToString("\n") { "  - $it" }}",
        )
    }
}
