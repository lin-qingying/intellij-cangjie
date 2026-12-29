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

package org.cangnova.cangjie.highlighter.visitor

import com.intellij.codeInsight.daemon.impl.HighlightInfoType
import org.cangnova.cangjie.analysis.api.cfir.diagnostics.CaCfirDiagnostic
import org.cangnova.cangjie.analysis.api.diagnostics.CaDiagnostic
import org.cangnova.cangjie.analysis.api.diagnostics.CaSeverity

/**
 * 语义诊断到 IDE [HighlightInfoType] 的显式映射。
 *
 * [HighlightInfoType] 决定诊断在编辑器中的呈现通道：配色项（Color Scheme）、
 * 高亮设置条目、Inspection Widget 分组全部由它决定。平台把
 * [HighlightInfoType.WRONG_REF] 与 [HighlightInfoType.ERROR] 绑定到两个**互相独立**的
 * `TextAttributesKey`（`WRONG_REFERENCES_ATTRIBUTES` 与 `ERRORS_ATTRIBUTES`），
 * 所以同一种「名字找不到」如果落到不同的高亮类型，用户会看到两种不同的下划线，
 * 并且只能分别调整它们的级别与配色。
 *
 * 历史实现按工厂名做 `contains("UNRESOLVED")` 一类的子串猜测。名字里没有 `UNRESOLVED`
 * 的诊断（例如 `UNDECLARED_TYPE_NAME`，官方对应 `sema_undeclared_type_name`）会漏判，
 * 被降级成普通 `ERROR` 呈现。这里改为按 analysis API 公开的诊断接口判定：
 *
 * - 命中接口列表即使用该语义分组对应的高亮类型；
 * - 未命中则回退到按 [CaSeverity] 映射，新增诊断不会因命名变化被静默误分类；
 * - 接口名写错无法通过编译，避免再次出现"看起来映射了、实际没生效"。
 *
 * 维护约定：新增诊断若需要专用高亮类型，只修改本文件；只影响观感的分组请先确认
 * 官方 cjc 是否也把它归到同一类。
 */
internal object CangJieHighlightInfoTypes {

    /**
     * 返回给定诊断应使用的 [HighlightInfoType]。
     */
    fun of(diagnostic: CaDiagnostic): HighlightInfoType = when (diagnostic) {
        // ── 未声明/未解析/不存在成员/不可见引用：统一走 WRONG_REF（红色文字而非红色波浪下划线）──
        // 涵盖：
        // - 名称/类型/导入/变量/成员未声明或未解析（UNRESOLVED_REFERENCE、UNDECLARED_TYPE_NAME、
        //   UNRESOLVED_IMPORT、UNDEFINED_VARIABLE、NOT_MEMBER_OF、MEMBER_NOT_IMPORTED、
        //   泛型上界成员/方法未找到）；
        // - 不可见引用与不可见成员（INVISIBLE_REFERENCE、INVISIBLE_MEMBER）；
        // - 未知命名参数（NAMED_PARAMETER_NOT_FOUND、UNKNOWN_NAMED_ARGUMENT 及内建注解未知参数名）；
        // - 宏包/宏标识符未声明或未解析（MACRO_UNRESOLVED、MACRO_UNDECLARED_IDENTIFIER、MACRO_UNDEFINED_PACKAGE）。
        is CaCfirDiagnostic.UnresolvedReference,
        is CaCfirDiagnostic.UndeclaredTypeName,
        is CaCfirDiagnostic.UnresolvedImport,
        is CaCfirDiagnostic.UndefinedVariable,
        is CaCfirDiagnostic.NotMemberOf,
        is CaCfirDiagnostic.MemberNotImported,
        is CaCfirDiagnostic.GenericNoMemberMatchInUpperBounds,
        is CaCfirDiagnostic.GenericNoMethodMatchInUpperBounds,
        is CaCfirDiagnostic.InvisibleReference,
        is CaCfirDiagnostic.InvisibleMember,
        is CaCfirDiagnostic.NamedParameterNotFound,
        is CaCfirDiagnostic.UnknownNamedArgument,
        is CaCfirDiagnostic.DeprecatedUnknownArgument,
        is CaCfirDiagnostic.IfavailableUnknownArgName,
        is CaCfirDiagnostic.MacroUnresolved,
        is CaCfirDiagnostic.MacroUndeclaredIdentifier,
        is CaCfirDiagnostic.MacroUndefinedPackage,
        -> HighlightInfoType.WRONG_REF

        // ── 弃用相关（与"使用已弃用 API"类 Deprecated* 诊断区分，后者仍按严重级别呈现）──
        is CaCfirDiagnostic.DeprecationWeakening,
        is CaCfirDiagnostic.DeprecationOverrideError,
        is CaCfirDiagnostic.DeprecationOverrideWarning,
        is CaCfirDiagnostic.DeprecationRedefError,
        is CaCfirDiagnostic.DeprecationRedefWarning,
        -> diagnostic.deprecationHighlightType()

        // ── 未使用元素 ──
        is CaCfirDiagnostic.UnusedImport,
        is CaCfirDiagnostic.UnusedExpression,
        is CaCfirDiagnostic.UnusedVariable,
        is CaCfirDiagnostic.UnusedFunction,
        is CaCfirDiagnostic.UselessExceptionType,
        is CaCfirDiagnostic.UselessCommandType,
        -> HighlightInfoType.UNUSED_SYMBOL

        else -> diagnostic.severity.toHighlightInfoType()
    }

    /**
     * 弃用类诊断里只有警告才走 [HighlightInfoType.DEPRECATED] 通道。
     *
     * 平台把 `DEPRECATED` 挂在 `WEAK_WARNING` 上，直接把 `DEPRECATION_WEAKENING`、
     * `DEPRECATION_OVERRIDE_ERROR`、`DEPRECATION_REDEF_ERROR` 这类 `ERROR` 诊断塞进去
     * 会让编译错误在编辑器里显示成弱提示。这里按严重级别分流，后续新增的
     * `Deprecation*Error` 也会自动落到正确的通道。
     */
    private fun CaDiagnostic.deprecationHighlightType(): HighlightInfoType =
        if (severity == CaSeverity.WARNING) HighlightInfoType.DEPRECATED else severity.toHighlightInfoType()

    /** 未归入语义分组的诊断按严重级别呈现。 */
    private fun CaSeverity.toHighlightInfoType(): HighlightInfoType = when (this) {
        CaSeverity.ERROR -> HighlightInfoType.ERROR
        CaSeverity.WARNING -> HighlightInfoType.WARNING
        CaSeverity.INFO -> HighlightInfoType.INFORMATION
    }
}
