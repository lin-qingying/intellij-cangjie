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

package org.cangnova.cangjie.highlighter.analyzers

import com.intellij.codeInsight.daemon.impl.HighlightInfoType
import com.intellij.codeInsight.daemon.impl.analysis.HighlightInfoHolder
import com.intellij.psi.PsiElement
import org.cangnova.cangjie.analysis.api.CaSession
import org.cangnova.cangjie.highlighter.AbstractHighlightingVisitor

/**
 * 单一语义高亮类别的非递归 analyzer 基类。
 *
 * Analyzer 只能在创建它的 CaSession 生命周期内解析符号；PSI 遍历由外层 visitor 驱动。
 */
internal abstract class CangJieSemanticAnalyzer(
    holder: HighlightInfoHolder,
    protected val session: CaSession,
) : AbstractHighlightingVisitor(holder) {
    protected fun highlightElement(element: PsiElement, type: HighlightInfoType) {
        highlightName(element, type)
    }
}
