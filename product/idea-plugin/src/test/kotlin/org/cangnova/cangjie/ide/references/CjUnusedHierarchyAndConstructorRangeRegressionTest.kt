@file:OptIn(
    org.cangnova.cangjie.analysis.api.CaExperimentalApi::class,
    org.cangnova.cangjie.analysis.api.CaPlatformInterface::class,
)

package org.cangnova.cangjie.ide.references

import com.intellij.codeInsight.daemon.impl.HighlightVisitor
import com.intellij.codeInsight.daemon.impl.analysis.HighlightInfoHolder
import com.intellij.codeInspection.InspectionManager
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.psi.PsiManager
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.IndexingTestUtil
import org.cangnova.cangjie.analysis.api.permissions.allowAnalysisOnEdt
import org.cangnova.cangjie.ide.inspections.CangJieUnusedSymbolInspection
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjStringTemplateExpression
import org.cangnova.cangjie.test.projectStructureTest.AbstractCangJieAnalysisStructureTest
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 回归锁：
 * 1. 接口成员（含 `static func`）在存在子类型或 `extend <: Interface` 实现时，
 *    与继承 Gutter 图标一致视为已被使用，不得被 `CangJieUnusedHighlightingProcessor` 误报未使用；
 * 2. 未使用的从构造器（`CjSecondaryConstructor`）只高亮 `init` 关键字，
 *    不得因 `CjNamedDeclaration` 分支拦截而将整个构造器方法体灰显。
 */
class CjUnusedHierarchyAndConstructorRangeRegressionTest : AbstractCangJieAnalysisStructureTest() {

    fun testOverriddenInterfaceMemberNotUnusedAndUnusedSecondaryConstructorHighlightsOnlyInitKeyword() {
        val appModule = createModuleInTmpDir("unused-hierarchy-and-ctor-app") {
            listOf(
                FileWithText(
                    "demo/codec.cj",
                    """
                    package demo

                    public interface BinaryCodec<T> {
                        static func fromBinary(raw: Int64): T
                        static func orphanHelper(): Int64
                    }

                    public open class QueryError {
                        protected init(database: String) {
                            let msg = database
                            let _ = msg
                        }
                    }
                    """.trimIndent(),
                ),
                FileWithText(
                    "demo/bool_codec.cj",
                    """
                    package demo

                    extend Bool <: BinaryCodec<Bool> {
                        public static func fromBinary(raw: Int64): Bool {
                            return raw != 0
                        }
                    }
                    """.trimIndent(),
                ),
            )
        }
        IndexingTestUtil.waitUntilIndexesAreReady(project)

        val sourceRoot = assertNotNull(ModuleRootManager.getInstance(appModule).sourceRoots.firstOrNull())
        val codecVf = assertNotNull(sourceRoot.findFileByRelativePath("demo/codec.cj"))
        val codecFile = assertNotNull(PsiManager.getInstance(project).findFile(codecVf) as? CjFile)
        val implVf = assertNotNull(sourceRoot.findFileByRelativePath("demo/bool_codec.cj"))
        val implFile = assertNotNull(PsiManager.getInstance(project).findFile(implVf) as? CjFile)

        val inspection = CangJieUnusedSymbolInspection()
        val inspectionManager = InspectionManager.getInstance(project)

        allowAnalysisOnEdt {
            val codecProblems = inspection.checkFile(codecFile, inspectionManager, isOnTheFly = true).orEmpty().toList()
            val implProblems = inspection.checkFile(implFile, inspectionManager, isOnTheFly = true).orEmpty().toList()

            val codecProblemDescriptions = codecProblems.map { "${it.psiElement?.text}: ${it.descriptionTemplate}" }
            assertFalse(
                codecProblems.any { it.psiElement?.text == "fromBinary" },
                "已被 extend Bool <: BinaryCodec<Bool> 实现的接口 static func fromBinary 不应报未使用，实际问题: $codecProblemDescriptions",
            )
            assertFalse(
                implProblems.any { it.psiElement?.text == "fromBinary" },
                "隐式实现接口成员的 extend static func fromBinary 不应报未使用，实际问题: ${implProblems.map { it.descriptionTemplate }}",
            )
            assertTrue(
                codecProblems.any { it.psiElement?.text == "orphanHelper" },
                "既无调用点也无实现的接口成员 orphanHelper 仍应报未使用，实际问题: $codecProblemDescriptions",
            )

            val ctorProblem = codecProblems.firstOrNull {
                it.descriptionTemplate.contains("QueryError") && it.descriptionTemplate.contains("Constructor")
            }
            assertNotNull(ctorProblem, "未使用的从构造器应报告未使用，实际问题: $codecProblemDescriptions")
            assertEquals(
                "未使用的从构造器高亮目标必须仅限 init 关键字，绝不能灰显整个构造器方法体",
                "init",
                ctorProblem.psiElement?.text,
            )
        }
    }

    /**
     * 回归锁：
     * 1. 接口类型参数 `T` 仅在 `?T` 语法糖中出现时必须视为已使用，不得被 `CangJieUnusedHighlightingProcessor` 误报未使用；
     * 2. 真正未使用的类型参数 `UnusedParam` 仍应报告未使用；
     * 3. `CangJieDiagnosticHighlightVisitor` 在 `updateWholeFile = true` 下走可见元素流式诊断，只访问局部错误元素也能产出 `ERROR` 诊断。
     */
    fun testOptionSugarTypeParameterNotUnusedAndVisibleFirstDiagnosticVisitor() {
        val appModule = createModuleInTmpDir("option-sugar-and-visible-diag-app") {
            listOf(
                FileWithText(
                    "std/core/option.cj",
                    """
                    package std.core

                    public enum Option<T> {
                        | Some(T)
                        | None
                    }
                    """.trimIndent(),
                ),
                FileWithText(
                    "demo/option_codec.cj",
                    """
                    package demo

                    public interface OptionCodec<T, UnusedParam> {
                        static func fromBinary(raw: ?Int64): ?T
                    }

                    extend Int64 <: OptionCodec<Int64, Int64> {
                        public static func fromBinary(raw: ?Int64): ?Int64 {
                            return raw
                        }
                    }

                    func broken(): Int64 {
                        let value: Int64 = "bad"
                        return value
                    }
                    """.trimIndent(),
                ),
            )
        }
        IndexingTestUtil.waitUntilIndexesAreReady(project)

        val sourceRoot = assertNotNull(ModuleRootManager.getInstance(appModule).sourceRoots.firstOrNull())
        val vf = assertNotNull(sourceRoot.findFileByRelativePath("demo/option_codec.cj"))
        val file = assertNotNull(PsiManager.getInstance(project).findFile(vf) as? CjFile)

        val inspection = CangJieUnusedSymbolInspection()
        val inspectionManager = InspectionManager.getInstance(project)

        allowAnalysisOnEdt {
            val problems = inspection.checkFile(file, inspectionManager, isOnTheFly = true).orEmpty().toList()
            val descriptions = problems.map { "${it.psiElement?.text}: ${it.descriptionTemplate}" }
            val optionCodecUserType = PsiTreeUtil.findChildrenOfType(file, org.cangnova.cangjie.psi.CjUserType::class.java)
                .first { it.referencedName == "OptionCodec" }
            val optionCodecRefExpr = optionCodecUserType.referenceExpression!!
            val optionCodecTypeRef = optionCodecUserType.parent as org.cangnova.cangjie.psi.CjTypeReference
            val debugInfo = org.cangnova.cangjie.analysis.api.analyze(file) {
                val byRef = optionCodecRefExpr.tryResolveSymbols()
                val byTypeRef = optionCodecTypeRef.tryResolveSymbols()
                "byRef=$byRef, byTypeRef=$byTypeRef, mainRef=${optionCodecRefExpr.references.map { "${it::class.simpleName}->${it.resolve()}" }}"
            }
            assertFalse(
                problems.any { it.psiElement?.text == "OptionCodec" },
                "已在同文件被 extend Int64 <: OptionCodec<Int64, Int64> 实现的接口 OptionCodec 不得误报未使用，实际问题: $descriptions | debug=$debugInfo",
            )
            assertFalse(
                problems.any { it.psiElement?.text == "T" },
                "仅在 `?T` 中使用的类型参数 T 不得被误报未使用，实际问题: $descriptions",
            )
            assertTrue(
                problems.any { it.psiElement?.text == "UnusedParam" },
                "真正未使用的类型参数 UnusedParam 仍应报告未使用，实际问题: $descriptions",
            )

            val visitor = HighlightVisitor.EP_HIGHLIGHT_VISITOR.getExtensionList(project)
                .firstOrNull { it::class.simpleName == "CangJieDiagnosticHighlightVisitor" }
                ?.clone()
            assertNotNull(visitor, "应已注册 CangJieDiagnosticHighlightVisitor 扩展")
            val holder = HighlightInfoHolder(file)
            val badLiteral = PsiTreeUtil.findChildrenOfType(file, CjStringTemplateExpression::class.java).single()
            assertTrue(visitor.suitableForFile(file))
            visitor.analyze(file, true, holder) {
                visitor.visit(badLiteral)
            }
            val errors = (0 until holder.size()).map { holder[it] }.filter { it.severity == HighlightSeverity.ERROR }
            assertTrue(
                errors.isNotEmpty(),
                "可见元素流式诊断访问器在单元素 visit 时必须直接产出 TYPE_MISMATCH 错误高亮",
            )
        }
    }
}
