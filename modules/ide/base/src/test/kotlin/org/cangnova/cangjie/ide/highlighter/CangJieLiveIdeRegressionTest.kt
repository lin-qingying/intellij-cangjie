package org.cangnova.cangjie.ide.highlighter

import com.intellij.codeInsight.daemon.impl.HighlightInfoType
import com.intellij.lang.documentation.ide.IdeDocumentationTargetProvider
import com.intellij.platform.backend.documentation.impl.computeDocumentationBlocking
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.LightProjectDescriptor
import org.cangnova.cangjie.analysis.api.analyze
import org.cangnova.cangjie.analysis.api.permissions.allowAnalysisOnEdt
import org.cangnova.cangjie.analysis.api.symbols.CaPackageSymbol
import org.cangnova.cangjie.highlighter.CangJieHighlightInfoTypeSemanticNames
import org.cangnova.cangjie.ide.codeInsight.template.template.NonPackageAndNonImportFilter
import org.cangnova.cangjie.name.FqName
import org.cangnova.cangjie.psi.CjDotQualifiedExpression
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjNameReferenceExpression
import org.cangnova.cangjie.test.CangJieLightPlatformCodeInsightFixtureTestCase
import org.cangnova.cangjie.test.CangJieStdlibLightProjectDescriptor
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 覆盖实机验收中发现的高亮、诊断、包限定符导航、后缀模板过滤与快速文档端到端回归测试。
 */
class CangJieLiveIdeRegressionTest : CangJieLightPlatformCodeInsightFixtureTestCase() {
    override fun getProjectDescriptor(): LightProjectDescriptor = CangJieStdlibLightProjectDescriptor.INSTANCE

    fun testNotMemberOfWrongRefErrorCallHighlightAndBareStdRecovery() {
        val file = myFixture.configureByText(
            "main.cj",
            """
            package demo.live

            import std.core

            func demo(): Unit {
                core.println("ok")
                let values = core.ArrayList<Int64>()
                values.add(1)
                println(values.size)
                std.core.println("bare")
                std.core.nonExistent()
            }
            """.trimIndent(),
        ) as CjFile

        val infos = myFixture.doHighlighting()

        // 1. `core.ArrayList<Int64>()` 报告官方口径文案且使用 WRONG_REF（红色文字而非红色下划线）
        val notMemberInfo = infos.firstOrNull {
            it.description?.contains("'ArrayList' is not a member of package 'std.core'") == true
        }
        assertNotNull(notMemberInfo, "应报告 `'ArrayList' is not a member of package 'std.core'`，实际：${infos.mapNotNull { it.description }}")
        assertEquals(HighlightInfoType.WRONG_REF, notMemberInfo.type)

        // 2. `println(values.size)` 在实参 `values.size` 为错误类型时仍保持 PACKAGE_FUNCTION_CALL 语义高亮
        val printlnValuesLineOffset = file.text.indexOf("println(values.size)")
        val printlnHighlights = infos.filter {
            it.startOffset == printlnValuesLineOffset &&
                it.endOffset == printlnValuesLineOffset + "println".length
        }
        assertTrue(
            printlnHighlights.any { it.type == CangJieHighlightInfoTypeSemanticNames.PACKAGE_FUNCTION_CALL },
            "println(values.size) 必须保留 PACKAGE_FUNCTION_CALL 高亮，实际：${printlnHighlights.map { it.type }}",
        )

        // 3. 裸 `std.core.println("bare")`：首段 `std` 报 WRONG_REF，同时 `println` 正常恢复高亮
        val bareStdOffset = file.text.indexOf("""std.core.println("bare")""")
        val bareStdError = infos.firstOrNull {
            it.startOffset == bareStdOffset &&
                it.endOffset == bareStdOffset + "std".length &&
                it.type == HighlightInfoType.WRONG_REF
        }
        assertNotNull(bareStdError, "裸 std.core.println 中的 std 必须报 WRONG_REF")
        val barePrintlnOffset = bareStdOffset + "std.core.".length
        assertTrue(
            infos.any {
                it.startOffset == barePrintlnOffset &&
                    it.endOffset == barePrintlnOffset + "println".length &&
                    it.type == CangJieHighlightInfoTypeSemanticNames.PACKAGE_FUNCTION_CALL
            },
            "裸 std.core.println 中的 println 应保留 PACKAGE_FUNCTION_CALL 恢复高亮",
        )
        assertFalse(
            infos.any { it.description?.contains("nonExistent") == true },
            "裸 std.core.nonExistent() 不得产生级联错误",
        )

        // 4. `core.println("ok")` 中 `core` 可解析到 `CaPackageSymbol(std.core)` 且被后缀模板过滤器排除
        val coreDot = PsiTreeUtil.findChildrenOfType(file, CjDotQualifiedExpression::class.java)
            .single { it.text == """core.println("ok")""" }
        val coreRef = coreDot.receiverExpression as CjNameReferenceExpression
        allowAnalysisOnEdt {
            analyze(coreRef) {
                val pkg = coreRef.resolveToSymbols().filterIsInstance<CaPackageSymbol>().singleOrNull()
                assertNotNull(pkg, "core.println 中的 core 应解析为 CaPackageSymbol")
                assertEquals(FqName("std.core"), pkg.fqName)
            }
        }
        assertFalse(
            NonPackageAndNonImportFilter(coreRef),
            "包限定符 core 不得通过后缀模板过滤器（避免 core. 提示 .let/.var）",
        )

        val valuesDot = PsiTreeUtil.findChildrenOfType(file, CjDotQualifiedExpression::class.java)
            .single { it.text == "values.add(1)" }
        val valuesRef = valuesDot.receiverExpression as CjNameReferenceExpression
        assertTrue(
            NonPackageAndNonImportFilter(valuesRef),
            "普通值变量引用 values 必须继续通过后缀模板过滤器",
        )
    }

    fun testBuiltInAnnotationOpenKeywordAndPackageQuickDocumentation() {
        // 1. `@Frozen` 内置注解快速文档
        val frozenHtml = renderDocAtCaret(
            """
            package demo.doc

            @Fro<caret>zen
            public func fast(): Int64 { 1 }
            """.trimIndent(),
        )
        assertNotNull(frozenHtml, "@Frozen 必须提供内置注解快速文档")
        assertContains(frozenHtml.replace(Regex("<[^>]+>"), ""), "@Frozen")

        // 2. `internal open class Holder<T>` 中软关键字 `open` 带关键字着色（不能裸输出未着色文本）
        val holderHtml = renderDocAtCaret(
            """
            package demo.doc

            internal open class Hol<caret>der<T> {}
            """.trimIndent(),
        )
        assertNotNull(holderHtml, "Holder 必须提供快速文档")
        assertTrue(
            holderHtml.contains(">open</span>"),
            "Quick Doc 中软关键字 `open` 必须被高亮 span 包裹，实际：$holderHtml",
        )

        // 3. `import std.core` 包快速文档展示包内声明摘要
        val packageHtml = renderDocAtCaret(
            """
            package demo.doc

            import std.co<caret>re

            func run(): Unit {}
            """.trimIndent(),
        )
        assertNotNull(packageHtml, "import std.core 必须提供包快速文档")
        assertContains(packageHtml, "std.core")
        assertTrue(
            packageHtml.contains("Declarations") || packageHtml.contains("声明"),
            "包快速文档必须包含 Declarations/声明 摘要区，实际：$packageHtml",
        )
    }

    fun testImportSubpackageAndPackageQualifierCompletionInHost() {
        // 1a. `import std.<caret>`：包含直接子包 `ast`/`core`，不包含错误函数符号 `arraySet`/`arraySize`
        myFixture.configureByText(
            "import_all_subpackages.cj",
            """
            package demo.comp

            import std.<caret>
            """.trimIndent(),
        )
        val allStdLookups = myFixture.completeBasic()?.map { it.lookupString }.orEmpty()
        assertTrue("ast" in allStdLookups, "import std. 补全必须包含子包 ast，实际：$allStdLookups")
        assertTrue("core" in allStdLookups, "import std. 补全必须包含子包 core，实际：$allStdLookups")
        assertFalse("arraySet" in allStdLookups, "import std. 补全不得出现 arraySet，实际：$allStdLookups")
        assertFalse("arraySize" in allStdLookups, "import std. 补全不得出现 arraySize，实际：$allStdLookups")

        // 1b. `import std.as<caret>`：仅唯一命中 `ast` 时由平台自动补全为 `import std.ast`（或列表中含 `ast` 且无错误项）
        myFixture.configureByText(
            "import_completion.cj",
            """
            package demo.comp

            import std.as<caret>
            """.trimIndent(),
        )
        val importLookups = myFixture.completeBasic()?.map { it.lookupString }
        if (importLookups == null) {
            assertContains(myFixture.file.text, "import std.ast")
        } else {
            assertTrue("ast" in importLookups, "import std.as 补全必须包含子包 ast，实际：$importLookups")
            assertFalse("arraySet" in importLookups, "import std.as 补全不得出现 arraySet，实际：$importLookups")
            assertFalse("arraySize" in importLookups, "import std.as 补全不得出现 arraySize，实际：$importLookups")
        }

        // 2. `core.<caret>`：包含 `println`，不包含内部运算符名 `*operator_*`，且不提示 `.let` / `.var` 后缀模板
        myFixture.configureByText(
            "core_completion.cj",
            """
            package demo.comp

            import std.core

            func test(): Unit {
                core.<caret>
            }
            """.trimIndent(),
        )
        val memberLookups = myFixture.completeBasic()?.map { it.lookupString }.orEmpty()
        assertTrue("println" in memberLookups, "core. 补全必须包含 println，实际：$memberLookups")
        assertFalse(
            memberLookups.any { it.startsWith("*operator_") },
            "core. 补全不得泄露内部运算符名称，实际：${memberLookups.filter { it.startsWith("*operator_") }}",
        )
        assertFalse("let" in memberLookups, "core. 补全不得提示 .let 后缀模板，实际：$memberLookups")
        assertFalse("var" in memberLookups, "core. 补全不得提示 .var 后缀模板，实际：$memberLookups")
    }

    private fun renderDocAtCaret(code: String): String? {
        val file = myFixture.configureByText("doc_probe.cj", code)
        val targets = allowAnalysisOnEdt {
            IdeDocumentationTargetProvider.getInstance(project)
                .documentationTargets(myFixture.editor, file, myFixture.caretOffset)
        }
        val target = targets.firstOrNull() ?: return null
        return allowAnalysisOnEdt {
            computeDocumentationBlocking(target.createPointer())?.html
        }
    }
}
