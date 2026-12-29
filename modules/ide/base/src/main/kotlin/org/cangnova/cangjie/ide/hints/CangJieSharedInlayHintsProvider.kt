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

package org.cangnova.cangjie.ide.hints

import com.intellij.codeInsight.hints.declarative.HintFormat
import com.intellij.codeInsight.hints.declarative.InlayHintsCollector
import com.intellij.codeInsight.hints.declarative.InlayHintsProvider
import com.intellij.codeInsight.hints.declarative.InlayTreeSink
import com.intellij.codeInsight.hints.declarative.InlineInlayPosition
import com.intellij.codeInsight.hints.declarative.SharedBypassCollector
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import org.cangnova.cangjie.analysis.api.analyze
import org.cangnova.cangjie.codeinsight.hints.CangJieInlayHint
import org.cangnova.cangjie.codeinsight.hints.CangJieInlayHintCollector
import org.cangnova.cangjie.codeinsight.hints.CangJieInlayHintOptions
import org.cangnova.cangjie.codeinsight.hints.CangJieInlayHintTarget
import org.cangnova.cangjie.psi.CjFile
import java.util.concurrent.CancellationException

/**
 * IDE 侧 inlay hint 外壳的公共实现。
 *
 * 提示内容全部由 `code-insight:hints` 的共享收集器产出（与 LSP 同一份实现），
 * 这一层只负责：进入 `analyze`、把提示转成声明式 `InlayTreeSink` 的展示节点。
 *
 * 刻意**不实现** `DumbAware`：提示依赖 Analysis API 的索引与 CFIR 解析，
 * dumb 模式下跑只会得到空结果并把成本压到索引重建上。
 */
abstract class CangJieSharedInlayHintsProvider : InlayHintsProvider {
    /**
     * 本 provider 关心的提示种类开关。
     */
    protected abstract val options: CangJieInlayHintOptions

    /**
     * 只接管非编译（源码）仓颉文件：反编译 `.cjo` 文件只读展示，不需要为其启动 6 组全文件分析。
     */
    override fun createCollector(file: PsiFile, editor: Editor): InlayHintsCollector? {
        if (file !is CjFile || file.isCompiled) return null

        return object : SharedBypassCollector {
            /**
             * 共享收集器是整文件粒度，而平台对文件内每个元素都会回调一次；
             * 用一次性标记把收集收敛成每文件一趟，避免 O(n²) 重复分析。
             */
            private var collected = false

            override fun collectFromElement(element: PsiElement, sink: InlayTreeSink) {
                if (collected) return
                collected = true
                ProgressManager.checkCanceled()
                collectHints(file, sink)
            }
        }
    }

    /**
     * 进入分析会话收集整文件提示并写入 sink。
     *
     * 任何失败只记日志：inlay hint 是辅助信息，不能因为一条提示算不出来就影响编辑器渲染。
     */
    private fun collectHints(file: CjFile, sink: InlayTreeSink) {
        val effectiveOptions = resolveEffectiveOptions(sink) ?: return
        val hints = try {
            analyze(file) { CangJieInlayHintCollector.collect(file, null, this, effectiveOptions) }
        } catch (cancelled: ProcessCanceledException) {
            throw cancelled
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Throwable) {
            LOG.warn("仓颉 inlay hint 收集失败：${file.name}", failure)
            return
        }

        for (hint in hints) {
            ProgressManager.checkCanceled()
            val optionId = optionIdOf(hint.target)
            if (optionId == null) {
                addHintPresentation(sink, hint)
            } else {
                // 逐项开关：声明式 API 的唯一正确用法是 whenOptionEnabled，
                // 选项关闭时不产出——自己读设置会绕过设置页的即时刷新。
                sink.whenOptionEnabled(optionId) {
                    addHintPresentation(sink, hint)
                }
            }
        }
    }

    /**
     * 先经声明式 `whenOptionEnabled` 探测当前实际开启的子项开关，避免所有子项关闭时仍启动 `analyze(file)`。
     */
    private fun resolveEffectiveOptions(sink: InlayTreeSink): CangJieInlayHintOptions? {
        fun isEnabled(optionId: String): Boolean {
            var enabled = false
            sink.whenOptionEnabled(optionId) { enabled = true }
            return enabled
        }

        val effective = CangJieInlayHintOptions(
            showPropertyTypes = options.showPropertyTypes && isEnabled("hints.type.property"),
            showLocalVariableTypes = options.showLocalVariableTypes &&
                (isEnabled("hints.type.local.variable") || isEnabled("hints.type.variable")),
            showFunctionReturnTypes = options.showFunctionReturnTypes && isEnabled("hints.type.function.return"),
            showParameterNames = options.showParameterNames,
            showRangeValues = options.showRangeValues && isEnabled("cangjie.values.ranges"),
            showLambdaReturns = options.showLambdaReturns && isEnabled("hints.lambda.return"),
            showCallChainTypes = options.showCallChainTypes,
            showAnnotationArgumentNames = options.showAnnotationArgumentNames && isEnabled("hints.annotation.parameter.name"),
        )
        val hasAnyEnabled = effective.showPropertyTypes ||
            effective.showLocalVariableTypes ||
            effective.showFunctionReturnTypes ||
            effective.showParameterNames ||
            effective.showRangeValues ||
            effective.showLambdaReturns ||
            effective.showCallChainTypes ||
            effective.showAnnotationArgumentNames
        return effective.takeIf { hasAnyEnabled }
    }

    /**
     * 语义种类 → IntelliJ optionId。
     *
     * 共享层只给语义种类，IDE 概念全部留在这里：`optionId` 必须与 `CangJieBundle` 的
     * `inlay.cangjie.<providerId>.<optionId>`、以及 EP 里 `<option optionId="...">` 三处一致。
     * 返回 `null` 表示该种类没有逐项开关，只受 provider 级开关控制。
     */
    private fun optionIdOf(target: CangJieInlayHintTarget): String? = when (target) {
        CangJieInlayHintTarget.LOCAL_VARIABLE_TYPE -> "hints.type.local.variable"
        CangJieInlayHintTarget.VARIABLE_TYPE -> "hints.type.variable"
        CangJieInlayHintTarget.PROPERTY_TYPE -> "hints.type.property"
        CangJieInlayHintTarget.FUNCTION_RETURN_TYPE -> "hints.type.function.return"
        CangJieInlayHintTarget.PARAMETER_NAME -> null
        CangJieInlayHintTarget.RANGE_VALUE -> "cangjie.values.ranges"
        CangJieInlayHintTarget.LAMBDA_RETURN_TYPE -> "hints.lambda.return"
        CangJieInlayHintTarget.CALL_CHAIN_TYPE -> null
        CangJieInlayHintTarget.ANNOTATION_ARGUMENT_NAME -> "hints.annotation.parameter.name"
    }

    /**
     * 把一条提示写进声明式 sink。
     */
    private fun addHintPresentation(
        sink: InlayTreeSink,
        hint: CangJieInlayHint,
    ) {
        sink.addPresentation(
            // relatesToPrecedingText = true：提示紧贴前一个 token，与会话侧 offset 语义一致。
            InlineInlayPosition(hint.offset, true, 0),
            emptyList(),
            hint.tooltip,
            HintFormat.default,
        ) {
            text(hint.plainText)
        }
    }

    private companion object {
        private val LOG: Logger = Logger.getInstance(CangJieSharedInlayHintsProvider::class.java)
    }
}
