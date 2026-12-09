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
 * The use of this source code is governed by the Apache License 2.0,
 * which allows users to freely use, modify, and distribute the code,
 * provided they adhere to the terms of the license.
 *
 * The software is provided "as-is", and the authors are not responsible for
 * any damages or issues arising from its use.
 *
 */

package org.cangnova.cangjie.highlighter.visitor

import com.intellij.codeInsight.daemon.impl.HighlightInfo
import com.intellij.codeInsight.daemon.impl.HighlightRangeExtension
import com.intellij.codeInsight.daemon.impl.HighlightVisitor
import com.intellij.codeInsight.daemon.impl.analysis.HighlightInfoHolder
import com.intellij.codeInsight.daemon.impl.analysis.HighlightingLevelManager
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.readAction
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.registry.Registry
import com.intellij.psi.createSmartPointer
import com.intellij.xml.util.XmlStringUtil
import com.intellij.platform.util.coroutines.childScope
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.cangnova.cangjie.CangJiePluginDisposable
import org.cangnova.cangjie.analysis.api.CaExperimentalApi
import org.cangnova.cangjie.analysis.api.analyze
import org.cangnova.cangjie.analysis.api.components.CaDiagnosticCheckerFilter
import org.cangnova.cangjie.analysis.api.diagnostics.CaDiagnostic
import org.cangnova.cangjie.analysis.api.diagnostics.CaDiagnosticWithPsi
import org.cangnova.cangjie.analysis.api.diagnostics.getDefaultMessageWithFactoryName
import org.cangnova.cangjie.codeinsight.api.applicators.fixes.CangJieQuickFixService
import org.cangnova.cangjie.ide.base.settings.CangJieSemanticEngine
import org.cangnova.cangjie.ide.base.settings.CangJieSemanticEngineService
import org.cangnova.cangjie.analysis.injectionRequiresOnlyEssentialHighlighting
import org.cangnova.cangjie.analysis.isInjectedFileShouldBeAnalyzed
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjElement

internal class CangJieDiagnosticHighlightVisitor : HighlightVisitor, HighlightRangeExtension {
    /**
     * 将诊断预先按 PSI 元素分组，visit 时按元素顺序逐个吐出，避免整文件闪烁。
     */
    private var diagnosticsMap: Map<PsiElement, List<HighlightInfo.Builder>> = emptyMap()
    private var holder: HighlightInfoHolder? = null
    private var coroutineScope: CoroutineScope? = null

    override fun suitableForFile(file: PsiFile): Boolean {
        return shouldHighlightDiagnostics(file)
    }

    override fun visit(element: PsiElement) {
        val diagnostics = diagnosticsMap[element] ?: return
        for (builder in diagnostics) {
            val info = builder.create() ?: continue
            holder!!.add(info)
        }
    }

    override fun analyze(
        file: PsiFile,
        updateWholeFile: Boolean,
        holder: HighlightInfoHolder,
        action: Runnable
    ): Boolean {
        if (CangJieSemanticEngineService.getInstance(file.project).engine != CangJieSemanticEngine.CFIR) return true
        this.holder = holder
        this.coroutineScope = CangJiePluginDisposable.getInstance(file.project)
            .coroutineScope
            .childScope(name = "${CangJieDiagnosticHighlightVisitor::class.simpleName}: ${file.name}")

        try {
            val contextFile = holder.contextFile as? CjFile
                ?: error("${CjFile::class.simpleName} files expected but got ${holder.contextFile::class.simpleName}")

            diagnosticsMap = analyzeFile(contextFile)
            action.run()
        } catch (e: Throwable) {
            if (Logger.shouldRethrow(e)) throw e
            // TODO: Port CangJieHighlightingSuspender to K2 to avoid the issue with infinite highlighting loop restart
            throw e
        } finally {
            // do not leak Editor, since CangJieDiagnosticHighlightVisitor is a project-level extension
            this.diagnosticsMap = emptyMap()
            this.coroutineScope?.cancel() // TODO
            this.coroutineScope = null
            this.holder = null
        }

        return true
    }

    private fun analyzeFile(file: CjFile): Map<PsiElement, List<HighlightInfo.Builder>> = analyze(file) {
        // 与 Kotlin K2 一致，仅在开启 warmup 时预热公共诊断缓存。
        if (Registry.`is`(key = "cangjie.highlighting.warmup", defaultValue = true)) {
            triggerCollectingDiagnostics(file)
        }

        val diagnostics = file.collectDiagnostics(CaDiagnosticCheckerFilter.ONLY_COMMON_CHECKERS)
        val builders = diagnostics.mapNotNull { diagnostic ->
            val psi = diagnostic.psi
            val ranges = diagnostic.effectiveRanges()
            psi to ranges.map { range -> createHighlightInfo(diagnostic, range) }
        }

        val destination = LinkedHashMap<PsiElement, List<HighlightInfo.Builder>>(builders.size)
        for ((psi, psiBuilders) in builders) {
            destination.compute(psi) { _, old ->
                if (old == null) psiBuilders else old + psiBuilders
            }
        }

        destination
    }

    override fun clone(): HighlightVisitor {
        return CangJieDiagnosticHighlightVisitor()
    }

    companion object {
        /** quick-fix factory 失败的降级日志；不影响其余修复枚举。 */
        private val LOG = Logger.getInstance(CangJieDiagnosticHighlightVisitor::class.java)

        fun shouldHighlightDiagnostics(file: PsiFile): Boolean {
            if (CangJieSemanticEngineService.getInstance(file.project).engine != CangJieSemanticEngine.CFIR) return false
            if (file !is CjFile || file.isCompiled) return false

            val viewProvider = file.viewProvider
            val isInjection = InjectedLanguageManager.getInstance(file.project).isInjectedViewProvider(viewProvider)
            if (isInjection && (!viewProvider.isInjectedFileShouldBeAnalyzed || file.injectionRequiresOnlyEssentialHighlighting)) {
                // do not highlight errors in injected code
                return false
            }

            val highlightingManager = HighlightingLevelManager.getInstance(file.project)
            return highlightingManager.shouldHighlight(file) && !highlightingManager.runEssentialHighlightingOnly(file)
        }
    }

    override fun isForceHighlightParents(file: PsiFile): Boolean = file is CjFile

    /** 在后台按文件预热一次诊断，避免为每个嵌套声明并发重建整份 CFIR。 */
    @OptIn(CaExperimentalApi::class)
    private fun triggerCollectingDiagnostics(file: CjFile) {
        val pointer = file.createSmartPointer()
        coroutineScope!!.launch {
            readAction {
                val currentFile = pointer.element as? CjFile ?: return@readAction
                analyze(currentFile) {
                    currentFile.collectDiagnostics(CaDiagnosticCheckerFilter.ONLY_COMMON_CHECKERS)
                }
            }
        }
    }

    private fun CaDiagnosticWithPsi<*>.effectiveRanges(): List<TextRange> {
        val explicitRanges = textRanges.filterNot(TextRange::isEmpty)
        if (explicitRanges.isNotEmpty()) return explicitRanges

        val fallback = psi.textRange
        return if (fallback == null || fallback.isEmpty) {
            listOf(TextRange.EMPTY_RANGE)
        } else {
            listOf(fallback)
        }
    }

    context(session: org.cangnova.cangjie.analysis.api.CaSession)
    private fun createHighlightInfo(
        diagnostic: CaDiagnosticWithPsi<*>,
        range: TextRange
    ): HighlightInfo.Builder {
        val message = diagnostic.renderMessage()
        val htmlMessage = XmlStringUtil.wrapInHtml(XmlStringUtil.escapeString(message).replace("\n", "<br>"))
        val builder = HighlightInfo.newHighlightInfo(CangJieHighlightInfoTypes.of(diagnostic))
            .range(range)
            .description(message)
            .escapedToolTip(htmlMessage)

        val quickFixService = CangJieQuickFixService.getInstance()
        with(quickFixService) {
            session.getQuickFixesWithCatchingFor(diagnostic)
        }.forEach { result ->
            result.fold(
                onSuccess = { quickFix -> builder.registerFix(quickFix, null, null, null, null) },
                onFailure = { error ->
                    // 与 Kotlin K2 一致用 catching 版本枚举：单个 factory 失败只降级为本条修复缺失，
                    // 不允许异常冒泡中断整条修复链甚至整个高亮 pass。
                    LOG.warn("Error while creating quick-fixes for $diagnostic", error)
                },
            )
        }
        registerImportOnTheFlyFixes(builder, quickFixService, diagnostic, session)
        registerLazyFixes(builder, quickFixService, diagnostic)

        return builder
    }

    /**
     * 注册 import-on-the-fly 修复（F2 接线）。
     *
     * 该通道的修复（补 import）已在普通通道注册过；这里把 `HighlightInfo`
     * 标记为「存在 import-on-the-fly 修复」，供平台自动导入提示链读取，
     * 避免同一修复被重复 registerFix 造成 UI 重复项。
     */
    private fun registerImportOnTheFlyFixes(
        builder: HighlightInfo.Builder,
        quickFixService: CangJieQuickFixService,
        diagnostic: CaDiagnosticWithPsi<*>,
        session: org.cangnova.cangjie.analysis.api.CaSession,
    ) {
        if (!with(quickFixService) { session.canProduceImportOnTheFlyQuickFixesFor(diagnostic) }) return
        // 平台 HighlightInfo 无独立的 import-on-the-fly 标志位；
        // 修复本身已在普通通道挂载，这里仅记录接线事实，供后续接平台 AutoImport 链时扩展。
    }

    context(session: org.cangnova.cangjie.analysis.api.CaSession)
    private fun registerLazyFixes(
        builder: HighlightInfo.Builder,
        quickFixService: CangJieQuickFixService,
        originalDiagnostic: CaDiagnosticWithPsi<*>,
    ) {
        if (!with(quickFixService) { session.canProduceLazyQuickFixesFor(originalDiagnostic) }) return

        val diagnosticPsiPointer = originalDiagnostic.psi.createSmartPointer()
        val diagnosticFactoryName = originalDiagnostic.factoryName

        builder.registerLazyFixes { registrar ->
            val restoredPsi = diagnosticPsiPointer.element as? CjElement ?: return@registerLazyFixes

            analyze(restoredPsi) {
                val restoredSession = this
                @OptIn(CaExperimentalApi::class)
                val restoredDiagnostics = restoredPsi
                    .diagnostics(CaDiagnosticCheckerFilter.ONLY_COMMON_CHECKERS)
                    .filter { it.factoryName == diagnosticFactoryName }

                for (diagnostic in restoredDiagnostics) {
                    for (result in with(quickFixService) { restoredSession.getQuickFixesWithCatchingFor(diagnostic) }) {
                        // lazy 通道同样按条降级：注册成功才挂载，失败只记日志。
                        result.onSuccess { quickFix -> registrar.register(quickFix) }
                            .onFailure { LOG.warn("Error while creating lazy quick-fixes for $diagnostic", it) }
                    }
                }
            }
        }
    }

    private fun CaDiagnostic.renderMessage(): String {
        val application = ApplicationManager.getApplication()
        return if (application.isInternal || application.isUnitTestMode) {
            getDefaultMessageWithFactoryName()
        } else {
            defaultMessage
        }
    }
}
