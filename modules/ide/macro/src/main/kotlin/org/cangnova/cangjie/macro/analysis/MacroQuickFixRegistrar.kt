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
 */

package org.cangnova.cangjie.macro.analysis

import com.intellij.codeInsight.intention.IntentionAction
import org.cangnova.cangjie.analysis.api.CaSession
import org.cangnova.cangjie.analysis.api.cfir.diagnostics.CaCfirDiagnostic
import org.cangnova.cangjie.codeinsight.api.applicators.fixes.CangJieQuickFixFactory
import org.cangnova.cangjie.codeinsight.api.applicators.fixes.CangJieQuickFixRegistrar
import org.cangnova.cangjie.codeinsight.api.applicators.fixes.CangJieQuickFixesList
import org.cangnova.cangjie.codeinsight.api.applicators.fixes.CangJieQuickFixesListBuilder
import org.cangnova.cangjie.macro.references.MacroCallQuickFixes
import org.cangnova.cangjie.psi.CjMacroExpression

/**
 * 宏诊断的 K2 quick-fix registrar（P2 双轨收敛）。
 *
 * 宏修复能力（可见宏索引、宏包编译）依赖 Host 侧 stub index 与编译服务，
 * 属 `intellij-ide` 的职责范围（见 docs/host-upstream-responsibility-matrix.md）；
 * 本 registrar 只把既有 [MacroCallQuickFixes] 适配成 K2 factory 协议，
 * 让宏修复与其它诊断一样走 `CangJieQuickFixService` 统一通道，
 * 替代原先 `MacroCallQuickFixAnnotator` 的 Annotator 静默直挂。
 */
class MacroQuickFixRegistrar : CangJieQuickFixRegistrar() {
    /**
     * `MACRO_UNRESOLVED` → 未导入宏的补 import / 改名修复。
     */
    override val list: CangJieQuickFixesList = CangJieQuickFixesListBuilder.registerQuickFixes {
        registerFactory(
            CaCfirDiagnostic.MacroUnresolved::class,
            MacroQuickFixFactories.macroUnresolved,
        )
    }
}

/**
 * 宏诊断的 K2 quick-fix factory 集合。
 */
object MacroQuickFixFactories {
    /**
     * 为 `MacroUnresolved` 诊断产出调用点修复。
     *
     * 诊断 PSI 锚在宏调用表达式上；修复候选由 [MacroCallQuickFixes] 基于
     * Host 侧可见宏索引计算（补 import / 改名 + 导入），分析 session 在此
     * 不提供额外信息，仅作为 factory 协议的承载上下文。
     */
    val macroUnresolved: CangJieQuickFixFactory.IntentionBased<CaCfirDiagnostic.MacroUnresolved> =
        CangJieQuickFixFactory.IntentionBased { diagnostic ->
            val expression = diagnostic.psi as? CjMacroExpression ?: return@IntentionBased emptyList()
            if (!expression.isValid) return@IntentionBased emptyList()
            val fixes: List<IntentionAction> = MacroCallQuickFixes.forUnresolvedCall(expression)
            fixes
        }
}
