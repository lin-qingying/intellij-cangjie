/*
 * Copyright 2026 LinQingYing. and contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * The software is provided "as-is", the authors do not accept any liability
 * for damages arising from the use of this software.
 */

package org.cangnova.cangjie.ide.highlighter

import com.intellij.codeInsight.daemon.impl.HighlightInfoType
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import org.cangnova.cangjie.analysis.api.cfir.diagnostics.CaCfirDiagnostic
import org.cangnova.cangjie.analysis.api.diagnostics.CaDiagnosticWithPsi
import org.cangnova.cangjie.analysis.api.diagnostics.CaSeverity
import org.cangnova.cangjie.analysis.api.lifetime.CaLifetimeToken
import org.cangnova.cangjie.highlighter.visitor.CangJieHighlightInfoTypes
import org.cangnova.cangjie.name.Name
import org.junit.Test
import kotlin.reflect.KClass
import kotlin.test.assertEquals

/**
 * 诊断 → [HighlightInfoType] 映射的回归测试。
 *
 * 背景：高亮类型决定编辑器呈现的配色键（`WRONG_REFERENCES_ATTRIBUTES` 与
 * `ERRORS_ATTRIBUTES` 是两个独立配置项）。历史实现按工厂名做子串猜测，
 * `UNDECLARED_TYPE_NAME` 因名字里没有 `UNRESOLVED` 被降级成普通 `ERROR`，
 * 与 `UNRESOLVED_REFERENCE` 呈现成两种下划线。这里锁定显式映射的行为。
 */
class CangJieHighlightInfoTypesTest {

    /** 官方语义同族的所有未声明/未解析/不存在成员/不可见引用必须统一使用 WRONG_REF（红色文字而非红色下划线）。 */
    @Test
    fun testUndeclaredNamesShareWrongRefHighlightType() {
        val wrongRefDiagnostics = listOf(
            FakeUnresolvedReference(),
            FakeUndeclaredTypeName(),
            FakeUnresolvedImport(),
            FakeUndefinedVariable(),
            FakeNotMemberOf(),
            FakeMemberNotImported(),
            FakeGenericNoMemberMatchInUpperBounds(),
            FakeGenericNoMethodMatchInUpperBounds(),
            FakeInvisibleReference(),
            FakeInvisibleMember(),
            FakeNamedParameterNotFound(),
            FakeUnknownNamedArgument(),
            FakeDeprecatedUnknownArgument(),
            FakeIfavailableUnknownArgName(),
            FakeMacroUnresolved(),
            FakeMacroUndeclaredIdentifier(),
            FakeMacroUndefinedPackage(),
        )
        wrongRefDiagnostics.forEach { diagnostic ->
            assertEquals(
                HighlightInfoType.WRONG_REF,
                CangJieHighlightInfoTypes.of(diagnostic),
                "${diagnostic.diagnosticClass.simpleName} 必须映射到 WRONG_REF",
            )
        }
    }

    /** 未使用元素保留专用高亮类型；弃用类诊断按严重级别分流。 */
    @Test
    fun testUnusedAndDeprecationHighlightTypes() {
        assertEquals(HighlightInfoType.UNUSED_SYMBOL, CangJieHighlightInfoTypes.of(FakeUnusedVariable()))
        assertEquals(HighlightInfoType.DEPRECATED, CangJieHighlightInfoTypes.of(FakeDeprecationOverrideWarning()))
        // DEPRECATED 平台上是 WEAK_WARNING 通道，ERROR 级弃用诊断不能被降级成弱提示。
        assertEquals(HighlightInfoType.ERROR, CangJieHighlightInfoTypes.of(FakeDeprecationWeakening()))
        assertEquals(HighlightInfoType.ERROR, CangJieHighlightInfoTypes.of(FakeDeprecationOverrideError()))
    }

    /** 未归入语义分组的诊断回退到按严重级别呈现。 */
    @Test
    fun testUnmappedDiagnosticsFallBackToSeverity() {
        assertEquals(HighlightInfoType.ERROR, CangJieHighlightInfoTypes.of(FakeNotAType(CaSeverity.ERROR)))
        assertEquals(HighlightInfoType.WARNING, CangJieHighlightInfoTypes.of(FakeNotAType(CaSeverity.WARNING)))
        assertEquals(HighlightInfoType.INFORMATION, CangJieHighlightInfoTypes.of(FakeNotAType(CaSeverity.INFO)))
    }

    /**
     * 映射只依赖诊断的运行时类型，测试桩不需要真实 PSI 与 lifetime。
     */
    private open class FakeDiagnosticBase(
        override val severity: CaSeverity = CaSeverity.ERROR,
    ) : CaDiagnosticWithPsi<PsiElement> {
        override val token: CaLifetimeToken = TestLifetimeToken
        override val psi: PsiElement get() = throw AssertionError("高亮类型映射不访问 PSI")
        override val textRanges: Collection<TextRange> = emptyList()
        override val factoryName: String = "CFIR_TEST_DIAGNOSTIC"
        override val defaultMessage: String = "test diagnostic"
        override val diagnosticClass: KClass<out CaDiagnosticWithPsi<PsiElement>> = CaDiagnosticWithPsi::class
    }

    private class FakeUnresolvedReference : FakeDiagnosticBase(), CaCfirDiagnostic.UnresolvedReference {
        override val diagnosticClass = CaCfirDiagnostic.UnresolvedReference::class
        override val reference: String = "missing"
        override val operator: String? = null
    }

    private class FakeUndeclaredTypeName : FakeDiagnosticBase(), CaCfirDiagnostic.UndeclaredTypeName {
        override val diagnosticClass = CaCfirDiagnostic.UndeclaredTypeName::class
        override val typeName: String = "Missing"
    }

    private class FakeUnresolvedImport : FakeDiagnosticBase(), CaCfirDiagnostic.UnresolvedImport {
        override val diagnosticClass = CaCfirDiagnostic.UnresolvedImport::class
        override val reference: String = "std.missing"
    }

    private class FakeInvisibleReference : FakeDiagnosticBase(), CaCfirDiagnostic.InvisibleReference {
        override val diagnosticClass = CaCfirDiagnostic.InvisibleReference::class
        override val reference: String = "hidden"
        override val visibility: String = "private"
    }

    private class FakeUndefinedVariable : FakeDiagnosticBase(), CaCfirDiagnostic.UndefinedVariable {
        override val diagnosticClass = CaCfirDiagnostic.UndefinedVariable::class
        override val variableName: Name = Name.identifier("x")
    }

    private class FakeNotMemberOf : FakeDiagnosticBase(), CaCfirDiagnostic.NotMemberOf {
        override val diagnosticClass = CaCfirDiagnostic.NotMemberOf::class
        override val memberName: Name = Name.identifier("ArrayList")
        override val kind: String = "package"
        override val typeName: Name = Name.identifier("std.core")
    }

    private class FakeMemberNotImported : FakeDiagnosticBase(), CaCfirDiagnostic.MemberNotImported {
        override val diagnosticClass = CaCfirDiagnostic.MemberNotImported::class
        override val memberName: Name = Name.identifier("foo")
    }

    private class FakeGenericNoMemberMatchInUpperBounds :
        FakeDiagnosticBase(), CaCfirDiagnostic.GenericNoMemberMatchInUpperBounds {
        override val diagnosticClass = CaCfirDiagnostic.GenericNoMemberMatchInUpperBounds::class
        override val memberName: Name = Name.identifier("foo")
        override val typeParameterName: Name = Name.identifier("T")
    }

    private class FakeGenericNoMethodMatchInUpperBounds :
        FakeDiagnosticBase(), CaCfirDiagnostic.GenericNoMethodMatchInUpperBounds {
        override val diagnosticClass = CaCfirDiagnostic.GenericNoMethodMatchInUpperBounds::class
        override val methodName: Name = Name.identifier("bar")
        override val typeParameterName: Name = Name.identifier("T")
    }

    private class FakeInvisibleMember : FakeDiagnosticBase(), CaCfirDiagnostic.InvisibleMember {
        override val diagnosticClass = CaCfirDiagnostic.InvisibleMember::class
        override val member: String = "secret"
        override val visibility: String = "private"
    }

    private class FakeNamedParameterNotFound : FakeDiagnosticBase(), CaCfirDiagnostic.NamedParameterNotFound {
        override val diagnosticClass = CaCfirDiagnostic.NamedParameterNotFound::class
        override val parameterName: Name = Name.identifier("unknown")
    }

    private class FakeUnknownNamedArgument : FakeDiagnosticBase(), CaCfirDiagnostic.UnknownNamedArgument {
        override val diagnosticClass = CaCfirDiagnostic.UnknownNamedArgument::class
        override val argumentName: Name = Name.identifier("unknown")
    }

    private class FakeDeprecatedUnknownArgument : FakeDiagnosticBase(), CaCfirDiagnostic.DeprecatedUnknownArgument {
        override val diagnosticClass = CaCfirDiagnostic.DeprecatedUnknownArgument::class
        override val argumentName: String = "unknown"
    }

    private class FakeIfavailableUnknownArgName : FakeDiagnosticBase(), CaCfirDiagnostic.IfavailableUnknownArgName {
        override val diagnosticClass = CaCfirDiagnostic.IfavailableUnknownArgName::class
        override val paramName: String = "unknown"
    }

    private class FakeMacroUnresolved : FakeDiagnosticBase(), CaCfirDiagnostic.MacroUnresolved {
        override val diagnosticClass = CaCfirDiagnostic.MacroUnresolved::class
        override val macroName: Name = Name.identifier("Missing")
    }

    private class FakeMacroUndeclaredIdentifier : FakeDiagnosticBase(), CaCfirDiagnostic.MacroUndeclaredIdentifier {
        override val diagnosticClass = CaCfirDiagnostic.MacroUndeclaredIdentifier::class
        override val name: Name = Name.identifier("Missing")
        override val reason: String = "not declared"
    }

    private class FakeMacroUndefinedPackage : FakeDiagnosticBase(), CaCfirDiagnostic.MacroUndefinedPackage {
        override val diagnosticClass = CaCfirDiagnostic.MacroUndefinedPackage::class
        override val packageName: String = "missing.macros"
        override val reason: String = "not found"
    }

    private class FakeUnusedVariable : FakeDiagnosticBase(), CaCfirDiagnostic.UnusedVariable {
        override val diagnosticClass = CaCfirDiagnostic.UnusedVariable::class
    }

    private class FakeDeprecationWeakening : FakeDiagnosticBase(), CaCfirDiagnostic.DeprecationWeakening {
        override val diagnosticClass = CaCfirDiagnostic.DeprecationWeakening::class
    }

    private class FakeDeprecationOverrideError : FakeDiagnosticBase(), CaCfirDiagnostic.DeprecationOverrideError {
        override val diagnosticClass = CaCfirDiagnostic.DeprecationOverrideError::class
        override val kind: String = "member"
        override val name: Name = Name.identifier("foo")
    }

    private class FakeDeprecationOverrideWarning : FakeDiagnosticBase(CaSeverity.WARNING), CaCfirDiagnostic.DeprecationOverrideWarning {
        override val diagnosticClass = CaCfirDiagnostic.DeprecationOverrideWarning::class
        override val kind: String = "member"
        override val name: Name = Name.identifier("foo")
    }

    private class FakeNotAType(severity: CaSeverity) : FakeDiagnosticBase(severity), CaCfirDiagnostic.NotAType {
        override val diagnosticClass = CaCfirDiagnostic.NotAType::class
        override val typeName: String = "notAType"
    }

    private object TestLifetimeToken : CaLifetimeToken() {
        override fun isValid(): Boolean = true
        override fun getInvalidationReason(): String = "test token"
        override fun isAccessible(): Boolean = true
        override fun getInaccessibilityReason(): String = "test token"
    }
}
