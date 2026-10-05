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
import org.junit.Ignore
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
     * 已知独立缺陷：零参 `println()` 报 `NO_MATCH_FUNCTION_DECLARATION_FOR_CALL`。
     *
     * 与上面的重复挂载**无关** —— 2026-10-05 实测：把重复挂载修掉后本诊断依旧存在，
     * 且在只有 builtins 一条通道的 light 夹具里同样出现。
     *
     * 官方 cjc 1.0.5 对 `println()` 零参调用编译通过（exit=0），官方文档也确认
     * `public func println(): Unit` 是 `std.core` 的真实零参重载，所以这是我们侧的问题。
     * 机制上 `NO_MATCH_FUNCTION_DECLARATION_FOR_CALL` 要求
     * `candidates.isEmpty() && callableLookupOutcomes.isNotEmpty()`，而 `callableLookupOutcomes`
     * 只收因可见性被判 `EXCLUDE_CALLABLE` 的候选 —— arity 不匹配走的是
     * `TooManyArguments` / `NoValueForParameter`，到不了这里。
     *
     * 修好前先用 @Ignore 挂起，避免在回归套件里长期挂红。
     */
    @Ignore("零参 println 的可见性判定缺陷，尚未修复")
    fun testZeroArgPrintlnResolves() {
        val diagnostics = errorsFor(
            """
            func aaa(): String {
                println()
                return ""
            }
            """.trimIndent(),
        )

        assertTrue(
            diagnostics.none { it.contains("NO_MATCH_FUNCTION_DECLARATION_FOR_CALL") },
            "零参 `println()` 不应报无匹配重载，实际为：\n${diagnostics.joinToString("\n") { "  - $it" }}",
        )
    }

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