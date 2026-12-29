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

@file:OptIn(
    org.cangnova.cangjie.analysis.api.CaImplementationDetail::class,
    org.cangnova.cangjie.analysis.api.CaExperimentalApi::class,
    org.cangnova.cangjie.analysis.api.CaPlatformInterface::class,
    org.cangnova.cangjie.analysis.low.level.api.cfir.LLCfirInternals::class,
    org.cangnova.cangjie.config.CompilerConfiguration.Internals::class,
)

package org.cangnova.cangjie.ide.references

import java.util.concurrent.atomic.AtomicInteger
import com.intellij.ide.structureView.StructureViewTreeElement
import com.intellij.ide.structureView.TreeBasedStructureViewBuilder
import com.intellij.lang.LanguageStructureViewBuilder
import com.intellij.lang.documentation.ide.IdeDocumentationTargetProvider
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.module.Module
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.platform.backend.documentation.impl.computeDocumentationBlocking
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiReference
import com.intellij.psi.ResolveResult
import com.intellij.psi.impl.source.resolve.ResolveCache
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.SearchRequestCollector
import com.intellij.psi.search.SearchSession
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.PsiModificationTracker
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.EditorTestUtil
import com.intellij.util.Processor
import org.cangnova.cangjie.analysis.api.analyze
import org.cangnova.cangjie.analysis.api.platform.modification.publishGlobalModuleStateModificationEvent
import org.cangnova.cangjie.analysis.macro.expansion.MacroSemanticExpansionService
import org.cangnova.cangjie.analysis.api.components.CaDiagnosticCheckerFilter
import org.cangnova.cangjie.analysis.api.diagnostics.CaDiagnosticWithPsi
import org.cangnova.cangjie.analysis.api.projectStructure.CaSourceModule
import org.cangnova.cangjie.analysis.api.resolution.CaSuccessCallInfo
import org.cangnova.cangjie.analysis.low.level.api.cfir.api.getResolutionFacade
import org.cangnova.cangjie.analysis.low.level.api.cfir.api.getOrBuildCfir
import org.cangnova.cangjie.analysis.low.level.api.cfir.api.getOrBuildCfirFile
import org.cangnova.cangjie.analysis.api.platform.projectStructure.CangJieProjectStructureProvider
import org.cangnova.cangjie.analysis.low.level.api.cfir.sessions.LLCfirResolvableModuleSession
import org.cangnova.cangjie.analysis.low.level.api.cfir.sessions.LLCfirSessionCache
import org.cangnova.cangjie.analysis.low.level.api.cfir.sessions.LLCfirSessionInvalidationService
import org.cangnova.cangjie.analysis.low.level.api.cfir.sessions.LLCfirSessionConfigurator
import org.cangnova.cangjie.analysis.low.level.api.cfir.sessions.preMacroRawBuildCount
import org.cangnova.cangjie.analysis.low.level.api.cfir.sessions.buildPreMacroRawBuildResultForModule
import org.cangnova.cangjie.analysis.low.level.api.cfir.macro.LLCfirMacroSemanticSnapshot
import org.cangnova.cangjie.analysis.low.level.api.cfir.util.getContainingFile
import org.cangnova.cangjie.analysis.api.symbols.markers.CaNamedSymbol
import org.cangnova.cangjie.analysis.macro.expansion.MacroSemanticExpansionEnvironment
import org.cangnova.cangjie.macro.expansion.MacroExpansionArtifactPreparation
import org.cangnova.cangjie.macro.expansion.MacroExpansionBarrier
import org.cangnova.cangjie.macro.expansion.MacroExpansionOutcome
import org.cangnova.cangjie.macro.expansion.MacroExpansionRevision
import org.cangnova.cangjie.macro.expansion.MacroSemanticExpansionEngine
import org.cangnova.cangjie.macro.expansion.ModuleRoots
import org.cangnova.cangjie.macro.expansion.SdkHandle
import org.cangnova.cangjie.cfir.resolve.providers.macro.MacroConstructionDiagnostic
import org.cangnova.cangjie.cfir.resolve.providers.macro.MacroConstructionResult
import org.cangnova.cangjie.cfir.resolve.providers.macro.MacroConstructionService
import org.cangnova.cangjie.cfir.resolve.providers.macro.MacroDemandClassification
import org.cangnova.cangjie.cfir.resolve.providers.macro.MacroResolutionContext
import org.cangnova.cangjie.cfir.resolve.providers.macro.MacroSymbolIndex
import org.cangnova.cangjie.cfir.resolve.providers.macro.MacroSurfaceExpr
import org.cangnova.cangjie.cfir.resolve.providers.macro.PreMacroRawBuildResult
import org.cangnova.cangjie.cfir.resolve.providers.macro.bindMacroImports
import org.cangnova.cangjie.cfir.resolve.providers.macro.buildMacroSymbolIndex
import org.cangnova.cangjie.cfir.common.moduleData
import org.cangnova.cangjie.cfir.psi
import org.cangnova.cangjie.cfir.session.macroExpansionRegistry
import org.cangnova.cangjie.cfir.declarations.CfirClassLikeDeclaration
import org.cangnova.cangjie.cfir.declarations.CfirDeclaration
import org.cangnova.cangjie.cfir.declarations.CfirFunction
import org.cangnova.cangjie.cfir.declarations.CfirResolvePhase
import org.cangnova.cangjie.cfir.declarations.resolvePhase
import org.cangnova.cangjie.cfir.expressions.CfirLiteralExpression
import org.cangnova.cangjie.config.CompilerConfiguration
import org.cangnova.cangjie.config.CangJieSourceRootType
import org.cangnova.cangjie.config.addCangJieSourceRoot
import org.cangnova.cangjie.config.languageVersionSettings
import org.cangnova.cangjie.config.moduleName
import org.cangnova.cangjie.config.targetPlatform
import org.cangnova.cangjie.config.useLightTree
import org.cangnova.cangjie.frontend.pipeline.FrontendMacroConstructionService
import org.cangnova.cangjie.frontend.pipeline.MacroCompilationCacheContext
import org.cangnova.cangjie.frontend.pipeline.MacroConstructionReadAccess
import org.cangnova.cangjie.frontend.pipeline.MacroExecutorFactory
import org.cangnova.cangjie.frontend.pipeline.installDefaultMacroFragmentParserFactory
import org.cangnova.cangjie.frontend.pipeline.macroCompilationCacheContext
import org.cangnova.cangjie.frontend.pipeline.macroConstructionReadAccess
import org.cangnova.cangjie.frontend.pipeline.macroConstructionMode
import org.cangnova.cangjie.frontend.pipeline.macroExecutorFactory
import org.cangnova.cangjie.idea.search.CangJieReferencesSearchExecutor
import org.cangnova.cangjie.idea.references.mainReference
import org.cangnova.cangjie.idea.references.CjReference
import org.cangnova.cangjie.idea.references.CjSimpleNameReference
import org.cangnova.cangjie.macro.MacroCallInfo
import org.cangnova.cangjie.macro.MacroExecutor
import org.cangnova.cangjie.macro.MacroExpansionResult as ExecutorMacroExpansionResult
import org.cangnova.cangjie.macro.MacroLibraryLoadResult
import org.cangnova.cangjie.macro.MacroTokenKind
import org.cangnova.cangjie.macro.TokenInfo
import org.cangnova.cangjie.cfir.builder.macro.MacroPayloadTokenizer
import org.cangnova.cangjie.macro.server.LspMacroServerEngine
import org.cangnova.cangjie.macro.service.MacroExpansionOptions
import org.cangnova.cangjie.macro.service.MacroExpansionError
import org.cangnova.cangjie.macro.service.MacroExpansionResult
import org.cangnova.cangjie.macro.service.MacroExpansionService
import org.cangnova.cangjie.macro.service.MacroExpansionSource
import org.cangnova.cangjie.macro.service.MacroExpansionSettings
import org.cangnova.cangjie.macro.ui.MacroExpansionPanel
import org.cangnova.cangjie.name.CallableId
import org.cangnova.cangjie.name.ClassId
import org.cangnova.cangjie.name.FqName
import org.cangnova.cangjie.name.Name
import org.cangnova.cangjie.project.service.CjProjectsService
import org.cangnova.cangjie.projectStructure.CaSourceModuleKind
import org.cangnova.cangjie.projectStructure.CangJieIdeProjectStructureProvider
import org.cangnova.cangjie.result.CjResult
import org.cangnova.cangjie.test.projectStructureTest.AbstractCangJieAnalysisStructureTest
import org.cangnova.cangjie.toolchain.api.CjProjectSdkConfig
import org.cangnova.cangjie.toolchain.api.CjSdk
import org.cangnova.cangjie.toolchain.api.CjSdkRegistry
import org.cangnova.cangjie.utils.runReadActionInSmartMode
import org.cangnova.cangjie.psi.CjCallExpression
import org.cangnova.cangjie.psi.CjClassLikeDeclaration
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.parsing.compilationParsingResultOrNull
import org.cangnova.cangjie.psi.CjMacroExpression
import org.cangnova.cangjie.psi.CjNamedFunction
import org.cangnova.cangjie.psi.CjQualifiedExpression
import org.cangnova.cangjie.psi.CjSimpleNameExpression
import org.cangnova.cangjie.source.psiOrNull
import org.cangnova.cangjie.cfir.resolve.providers.macro.MacroDefinitionEntry
import org.junit.Assume.assumeTrue
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Callable
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.swing.JButton
import javax.swing.JLabel
import java.awt.Component
import java.awt.Container
import kotlinx.coroutines.runBlocking
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Exercises the real IDE source-module session and public Analysis API after a token-backed macro splice.
 * The executor is deterministic; PSI parsing, stable splicing, publication, and IDE consumers remain production code.
 */
class CjMacroSemanticSnapshotIntegrationTest : AbstractCangJieAnalysisStructureTest() {
    private lateinit var sdk: CjSdk
    private var previousAutoCompileMacroSource: Boolean? = null

    private val realSdkTests = setOf(
        "testRealMacroArtifactCompilationFeedsPublishedSemanticSnapshot",
        "testRealNestedMacroArtifactFeedsExpansionPreviewAndContributionDrilldown",
        "testMacroSourceFixtureDiagnosticsAndGeneratedApiNavigation",
    )

    override val runTestInDispatchThread: Boolean
        get() = getName() !in realSdkTests

    override fun setUp() {
        super.setUp()
        if (getName() !in realSdkTests) {
            sdk = runOnEdt { registerSlimSdk() }
        } else {
            runOnEdt {
                // 真实 SDK 用例提供宏源码，按需编译工件须由测试项目显式授权。
                val settings = MacroExpansionSettings.getInstance(project)
                previousAutoCompileMacroSource = settings.autoCompileMacroSource
                settings.autoCompileMacroSource = true
            }
        }
    }

    override fun tearDown() {
        try {
            previousAutoCompileMacroSource?.let { previous ->
                runOnEdt { MacroExpansionSettings.getInstance(project).autoCompileMacroSource = previous }
            }
        } finally {
            super.tearDown()
        }
    }

    /** 不修改 PSI、不构造 target，记录真实 compiler resolver 在 EMPTY 缓存失效后的再次调用。 */
    fun testSnapshotAndGlobalInvalidationRetireEmptyReferenceCache() {
        val module = createModuleInTmpDir("empty-reference-cache-app") {
            listOf(FileWithText("Empty.cj", "package sample.emptycache\nfunc caller(): Int64 { return missing }\n"))
        }
        IndexingTestUtil.waitUntilIndexesAreReady(project)
        val caModule = module.toCaSourceModule()
        val file = sourceFile(module, "Empty.cj")
        val sessionCache = LLCfirSessionCache.getInstance(project)
        val oldSession = runProjectStructureReadAction {
            sessionCache.getSession(caModule) as LLCfirResolvableModuleSession
        }
        awaitMacroConstructionIdle(caModule)
        val expression = runProjectStructureReadAction {
            PsiTreeUtil.findChildrenOfType(file, CjSimpleNameExpression::class.java).single { it.referencedName == "missing" }
        }
        val delegate = runProjectStructureReadAction { expression.mainReference }
        val invocations = AtomicInteger()
        val probe = object : CjSimpleNameReference(expression) {
            override fun getImportAlias() = null
            override fun resolveTargetElements(): Collection<PsiElement> = error("The formal resolver must be used")
            override val resolver = ResolveCache.PolyVariantResolver<CjReference> { _, incompleteCode ->
                invocations.incrementAndGet()
                delegate.resolver.resolve(delegate, incompleteCode)
            }
        }
        assertTrue(analyzeOffEdt { probe.multiResolve(false).isEmpty() })
        assertTrue(analyzeOffEdt { probe.multiResolve(false).isEmpty() })
        assertEquals(1, invocations.get(), "平台须真实命中同一 reference object 的 EMPTY cache。")
        assertSame(delegate, runProjectStructureReadAction { expression.mainReference })
        val psiVersion = PsiModificationTracker.getInstance(project).modificationCount
        val snapshotVersion = oldSession.macroSemanticSnapshotModificationTracker.modificationCount
        assertNull(oldSession.macroSemanticSnapshot)

        ApplicationManager.getApplication().runWriteAction { oldSession.invalidateMacroSemanticSnapshot() }
        assertTrue(oldSession.isValid, "只丢弃 snapshot 不应伪称已创建新 LL session。")
        assertTrue(oldSession.macroSemanticSnapshotModificationTracker.modificationCount > snapshotVersion)
        assertEquals(psiVersion, PsiModificationTracker.getInstance(project).modificationCount)
        assertTrue(analyzeOffEdt { probe.multiResolve(false).isEmpty() })
        assertTrue(analyzeOffEdt { probe.multiResolve(false).isEmpty() })
        assertEquals(2, invocations.get(), "无 snapshot 时显式失效也必须清理旧 EMPTY。")

        ApplicationManager.getApplication().runWriteAction { project.publishGlobalModuleStateModificationEvent() }
        assertFalse(oldSession.isValid, "正式 module-state event 必须使 actual LL session 失效。")
        val freshSession = runProjectStructureReadAction {
            sessionCache.getSession(caModule) as LLCfirResolvableModuleSession
        }
        assertNotSame(oldSession, freshSession, "不能以 upper cache 或新 Ca token 代替新 LL 对象。")
        awaitMacroConstructionIdle(caModule)
        assertEquals(psiVersion, PsiModificationTracker.getInstance(project).modificationCount)
        assertTrue(analyzeOffEdt { probe.multiResolve(false).isEmpty() })
        assertTrue(analyzeOffEdt { probe.multiResolve(false).isEmpty() })
        assertEquals(3, invocations.get(), "LL 全局失效后须重新调用真实 resolver，随后继续缓存合法 EMPTY。")
        assertSame(delegate, runProjectStructureReadAction { expression.mainReference })
    }

    fun testPublishedMacroSnapshotFeedsAnalysisStructureViewAndFindUsages() {
        val sourceModule = createModuleInTmpDir(
            "macro-semantic-app",
        ) {
            listOf(
                FileWithText(
                    "Host.cj",
                    """
                    package sample
                    import macros.Generated
                    import macros.Removed

                    public func ideTarget(): Int64 { 42 }
                    @Generated public func marker(): Int64 { 0 }
                    @Removed public func removedCarrier(): Unit {}
                    public class PlainClass {
                        public func value(): Int64 { 1 }
                    }
                    public func use(): Int64 { return generated() + generatedAux() }
                    """.trimIndent(),
                ),
            )
        }
        val caSourceModule = sourceModule.toCaSourceModule()
        val sourceFile = sourceFile(sourceModule)
        unregisterProductionMacroSessionEnvironment()
        val llSession = runProjectStructureReadAction {
            LLCfirSessionCache.getInstance(project).getSession(caSourceModule) as LLCfirResolvableModuleSession
        }
        analyzeOffEdt {
            analyze(sourceFile) {
                sourceFile.collectDiagnostics(CaDiagnosticCheckerFilter.ONLY_COMMON_CHECKERS).toList()
            }
        }
        val pre = runProjectStructureReadAction {
            assertNotNull(llSession.buildPreMacroRawBuildResultForModule())
        }
        assertEquals(
            2,
            pre.allSurfaces.size,
            "测试源码应产生 declaration macro surfaces；rawFiles=${pre.size}, " +
                "surfaceCounts=${pre.files.map { it.surfaces.size }}, " +
                "macroExpressions=${PsiTreeUtil.findChildrenOfType(sourceFile, CjMacroExpression::class.java).map { it.text }}, " +
                "roots=${caSourceModule.psiRoots.map { it.virtualFile?.path }}",
        )

        val definitions = listOf(
            MacroDefinitionEntry(
                packageFqName = FqName("macros"),
                name = Name.identifier("Generated"),
                source = MacroDefinitionEntry.Source.MACRO_ARTIFACT,
            ),
            MacroDefinitionEntry(
                packageFqName = FqName("macros"),
                name = Name.identifier("Removed"),
                source = MacroDefinitionEntry.Source.MACRO_ARTIFACT,
            ),
        )
        val classification = MacroDemandClassification.create(pre)
        classification.freezeFinal(macroArtifactDefinitions = definitions)
        val symbolIndex = buildMacroSymbolIndex(pre, macroArtifactDefinitions = definitions)
        val resolutionContext = bindMacroImports(pre, symbolIndex)
        val executor = DeterministicMacroExecutor(
            generatedText = "",
            generatedTextByMacroName = mapOf(
                "Generated" to """public func generated(): Int64 { return ideTarget() }
                    public func generatedAux(): Int64 { return 7 }""".trimIndent(),
                "Removed" to "",
            ),
        )
        val configuration = CompilerConfiguration().apply {
            languageVersionSettings = caSourceModule.languageVersionSettings
            targetPlatform = caSourceModule.targetPlatform
            moduleName = caSourceModule.name
            useLightTree = false
            macroConstructionMode = MacroConstructionService.Mode.STRICT
            macroCompilationCacheContext = MacroCompilationCacheContext(
                targetPlatform = caSourceModule.targetPlatform,
                runtimeLoaderEnvironmentFingerprint = sdk.id,
            )
            caSourceModule.psiRoots.mapNotNull { it.virtualFile }.forEach { addCangJieSourceRoot(it.path) }
            macroExecutorFactory = MacroExecutorFactory { executor }
            installDefaultMacroFragmentParserFactory(project)
            macroConstructionReadAccess = IntelliJTestMacroConstructionReadAccess
        }
        val generatedSurface = pre.allSurfaces.single { it.qualifiedName?.shortName()?.asString() == "Generated" }
        val removedSurface = pre.allSurfaces.single { it.qualifiedName?.shortName()?.asString() == "Removed" }
        val originalMarkerCarrier = generatedSurface.replaceHandle.carrier as CfirDeclaration
        val originalRemovedCarrier = removedSurface.replaceHandle.carrier as CfirDeclaration
        val originalMarkerSource = originalMarkerCarrier.source
        val originalRemovedSource = originalRemovedCarrier.source
        val markerTargetPsi = runProjectStructureReadAction { originalMarkerCarrier.psi as CjNamedFunction }
        val removedTargetPsi = runProjectStructureReadAction { originalRemovedCarrier.psi as CjNamedFunction }
        val construction = FrontendMacroConstructionService(configuration).expand(
            pre = pre,
            context = resolutionContext,
            classification = classification,
            mode = MacroConstructionService.Mode.STRICT,
        )
        assertTrue(
            construction is MacroConstructionResult.Success,
            "真实 PSI fragment parser 和 stable splicer 应成功构造：${construction.registry.diagnostics}",
        )
        val success = construction as MacroConstructionResult.Success
        assertTrue(executor.calls.isNotEmpty(), "construction 必须实际调用注入的宏执行后端。")
        val marker = PsiTreeUtil.findChildrenOfType(sourceFile, CjNamedFunction::class.java)
            .single { it.name == "marker" }
        val generatedReference = PsiTreeUtil.findChildrenOfType(sourceFile, CjSimpleNameExpression::class.java)
            .single { it.referencedName == "generated" }
        val generatedCall = PsiTreeUtil.findChildrenOfType(sourceFile, CjCallExpression::class.java)
            .single { it.text == "generated()" }
        val cachedGeneratedReference = runProjectStructureReadAction { generatedReference.mainReference }
        val generatedReferenceBeforeSnapshot = analyzeOffEdt {
            analyze(generatedReference) { cachedGeneratedReference.resolve() }
        }
        assertTrue(
            analyzeOffEdt { cachedGeneratedReference.multiResolve(false).isEmpty() },
            "发布前必须真实产生并缓存 EMPTY，而不是仅检查 Analysis API 返回 null。",
        )
        assertSame(
            cachedGeneratedReference,
            runProjectStructureReadAction { generatedReference.mainReference },
            "普通 Name 的非空 provider 数组应复用 CachedValue 中的 reference object。",
        )
        assertNull(
            generatedReferenceBeforeSnapshot,
            "Before macro snapshot publication, the generated call must resolve as absent and exercise the negative reference cache.",
        )
        val generatedCallBeforeSnapshot = analyzeOffEdt {
            analyze(generatedCall) { generatedCall.resolveToCall() }
        }
        assertFalse(
            generatedCallBeforeSnapshot is CaSuccessCallInfo,
            "Before macro snapshot publication, the generated call must not resolve successfully and must exercise the negative call cache.",
        )
        val removedCarrier = PsiTreeUtil.findChildrenOfType(sourceFile, CjNamedFunction::class.java)
            .single { it.name == "removedCarrier" }
        val declarationReplacements = success.registry.appliedDeclarationReplacements
        val markerReplacement = declarationReplacements.single {
            it.surfaceId == generatedSurface.surfaceId
        }
        val removedCarrierReplacement = declarationReplacements.single {
            it.surfaceId == removedSurface.surfaceId
        }
        assertSame(originalMarkerCarrier, markerReplacement.carrier, "stable splice 必须保留 pre 的实际 CFIR carrier。")
        assertSame(originalMarkerSource, markerReplacement.carrier.source)
        assertSame(markerTargetPsi, markerReplacement.carrier.psi, "内部 source 必须保留同一个编译 target PSI。")
        val markerProduct = assertNotNull(markerTargetPsi.containingCjFile.compilationParsingResultOrNull())
        assertSame(sourceFile, markerProduct.originFile)
        assertSame(markerTargetPsi, markerProduct.correspondingElementOrNull(marker))
        assertSame(marker, markerProduct.originalElementOrNull(markerTargetPsi), "公开定位必须恢复原始 marker 身份。")
        assertEquals(2, markerReplacement.replacements.size, "stable splice 必须记录两条最终声明。")
        assertSame(originalRemovedCarrier, removedCarrierReplacement.carrier)
        assertSame(originalRemovedSource, removedCarrierReplacement.carrier.source)
        assertSame(removedTargetPsi, removedCarrierReplacement.carrier.psi)
        val removedProduct = assertNotNull(removedTargetPsi.containingCjFile.compilationParsingResultOrNull())
        assertSame(sourceFile, removedProduct.originFile)
        assertSame(removedTargetPsi, removedProduct.correspondingElementOrNull(removedCarrier))
        assertSame(removedCarrier, removedProduct.originalElementOrNull(removedTargetPsi))
        assertTrue(removedCarrierReplacement.replacements.isEmpty(), "Removed fragment 必须记录零个输出声明。")
        val cachedRawFileBeforePublication = runProjectStructureReadAction {
            sourceFile.getOrBuildCfirFile(caSourceModule.getResolutionFacade(project))
        }
        val preparedSnapshot = assertNotNull(llSession.prepareMacroSemanticSnapshot(pre, success))
        var published = false
        ApplicationManager.getApplication().runWriteAction {
            published = llSession.publishMacroSemanticSnapshot(pre, success, preparedSnapshot)
        }
        assertTrue(published, "同一 LL source session 应在写访问中接受本批完整快照。")
        assertSame(
            cachedGeneratedReference,
            runProjectStructureReadAction { generatedReference.mainReference },
            "snapshot 发布不能靠重建 PSI/reference object 绕开旧 EMPTY。",
        )
        assertNotNull(
            analyzeOffEdt { cachedGeneratedReference.resolve() },
            "同一 reference 的旧 EMPTY 必须随正式 snapshot 发布失效。",
        )
        assertTrue(analyzeOffEdt { cachedGeneratedReference.multiResolve(false).isNotEmpty() })
        val publishedSnapshot = assertNotNull(llSession.macroSemanticSnapshot)
        val rawFileAfterPublication = runProjectStructureReadAction {
            sourceFile.getOrBuildCfirFile(caSourceModule.getResolutionFacade(project))
        }
        assertNotSame(
            cachedRawFileBeforePublication,
            rawFileAfterPublication,
            "发布快照后，物理 PSI 查询必须从源码重建 raw CFIR，不能复用旧解析缓存中的文件树。",
        )
        var republished = true
        ApplicationManager.getApplication().runWriteAction {
            republished = llSession.publishMacroSemanticSnapshot(pre, success, preparedSnapshot)
        }
        assertFalse(republished, "同一构造结果不能在同一个 LL source session 中重复发布。")
        assertSame(
            publishedSnapshot,
            llSession.macroSemanticSnapshot,
            "拒绝重复发布后必须继续使用原子发布的那份快照。",
        )

        val plainClass = PsiTreeUtil.findChildrenOfType(sourceFile, CjClassLikeDeclaration::class.java)
            .single { it.name == "PlainClass" }
        assertEquals(2, publishedSnapshot.declarationsForSource(marker).size, "一对多 replacement 必须保留两个独立 CFIR 输出。")
        assertTrue(publishedSnapshot.isDeclarationReplacementCarrier(removedCarrier), "零输出 carrier 仍必须保留其 identity。")
        assertTrue(publishedSnapshot.declarationsForSource(removedCarrier).isEmpty(), "零输出 carrier 不得产生 semantic declaration。")
        assertEquals(1, publishedSnapshot.declarationsForSource(plainClass).size, "implicit constructor fake source 不得污染 class 的源码 owner 基数。")

        val (ambiguousCarrierCfir, removedCarrierCfir, plainClassCfir) = runProjectStructureReadAction {
            val resolutionFacade = caSourceModule.getResolutionFacade(project)
            Triple(
                marker.getOrBuildCfir(resolutionFacade),
                removedCarrier.getOrBuildCfir(resolutionFacade),
                plainClass.getOrBuildCfir(resolutionFacade),
            )
        }
        assertTrue(ambiguousCarrierCfir == null, "一对多 carrier 不能任意映射到某一个输出 CFIR。")
        assertTrue(removedCarrierCfir == null, "零输出 carrier 不能从旧 raw CFIR 取回已被替换声明。")
        assertTrue(plainClassCfir is CfirClassLikeDeclaration, "普通 class PSI 必须继续映射到 class CFIR。")

        val overloadDiagnostics = analyzeOffEdt {
            analyze(sourceFile) {
                sourceFile.collectDiagnostics(CaDiagnosticCheckerFilter.ONLY_COMMON_CHECKERS)
                    .filter { it.factoryName == "CONFLICTING_OVERLOADS" }
                    .map { it.defaultMessage }
                    .toList()
            }
        }
        assertTrue(
            overloadDiagnostics.isEmpty(),
            "宏快照发布后必须统一使用 expanded CFIR 进行文件级冲突检查；" +
                "物理 PSI 的预先缓存 CFIR 不能与快照声明形成伪重载。actual=$overloadDiagnostics",
        )

        val macroSurface = pre.allSurfaces.single {
            it.qualifiedName?.shortName()?.asString() == "Generated"
        }
        val macroTargetPsi = assertNotNull(macroSurface.sourceRange?.source?.psiOrNull)
        val macroProduct = assertNotNull((macroTargetPsi.containingFile as CjFile).compilationParsingResultOrNull())
        val macroCallNavigationElement = assertNotNull(macroProduct.originalElementOrNull(macroTargetPsi))
        assertSame(sourceFile, macroCallNavigationElement.containingFile)
        assertSame(macroTargetPsi, macroProduct.correspondingElementOrNull(macroCallNavigationElement))

        val (completionCandidates, resolvedGeneratedName, generatedCallType) = analyzeOffEdt {
            val candidates = analyze(sourceFile) {
                getDeclarationsByNamePrefix("generated")
                    .mapNotNull { (it as? CaNamedSymbol)?.name }
                    .toList()
            }
            val resolvedName = analyze(generatedReference) {
                (generatedReference.resolveToSymbol() as? CaNamedSymbol)
                    ?.name
                    ?.asString()
            }
            val callType = analyze(generatedCall) { generatedCall.expressionType?.presentation }
            Triple(candidates, resolvedName, callType)
        }
        assertTrue(
            Name.identifier("generated") in completionCandidates,
            "普通 Analysis API 名称前缀补全应包含宏生成函数。",
        )
        assertTrue(
            Name.identifier("generatedAux") in completionCandidates,
            "同一个物理 carrier 的第二个宏生成声明也必须进入普通名称补全。",
        )
        assertEquals("普通 Analysis API 名称解析应解析到宏生成成员。", "generated", resolvedGeneratedName)
        assertEquals(
            "普通表达式类型查询应得到宏生成成员的返回类型。",
            "Int64",
            generatedCallType,
        )

        assertGeneratedStructureNode(sourceFile, macroCallNavigationElement)
        assertGeneratedReferenceSearch(sourceFile, macroCallNavigationElement, targetName = "ideTarget")
    }

    fun testDegradedConstructionPublishesSuccessfulMacroResultsWithItsDiagnostic() {
        val sourceModule = createModuleInTmpDir("macro-degraded-semantic-app") {
            listOf(
                FileWithText(
                    "Host.cj",
                    """
                    package sample
                    import macros.*

                    public func ideTarget(): Int64 { return 42 }
                    @Generated public func marker(): Int64 { return 0 }
                    public func useGenerated(): Int64 { return generated() }
                    public func useMissing(): Int64 { return @Missing() }
                    """.trimIndent(),
                ),
            )
        }
        val caSourceModule = sourceModule.toCaSourceModule()
        val sourceFile = sourceFile(sourceModule)
        unregisterProductionMacroSessionEnvironment()
        val llSession = runProjectStructureReadAction {
            LLCfirSessionCache.getInstance(project).getSession(caSourceModule) as LLCfirResolvableModuleSession
        }
        val pre = runProjectStructureReadAction {
            assertNotNull(llSession.buildPreMacroRawBuildResultForModule())
        }
        assertEquals(2, pre.allSurfaces.size, "测试源码应同时包含成功声明宏和失败表达式宏。")

        val definitions = listOf(
            MacroDefinitionEntry(
                packageFqName = FqName("macros"),
                name = Name.identifier("Generated"),
                source = MacroDefinitionEntry.Source.MACRO_ARTIFACT,
            ),
        )
        val classification = MacroDemandClassification.create(pre)
        classification.freezeFinal(macroArtifactDefinitions = definitions)
        val symbolIndex = buildMacroSymbolIndex(pre, macroArtifactDefinitions = definitions)
        val resolutionContext = bindMacroImports(pre, symbolIndex)
        val executor = DeterministicMacroExecutor(
            generatedText = "public func generated(): Int64 { return ideTarget() }",
            generatedTextByMacroName = mapOf(
                "Generated" to "public func generated(): Int64 { return ideTarget() }",
            ),
        )
        val configuration = CompilerConfiguration().apply {
            languageVersionSettings = caSourceModule.languageVersionSettings
            targetPlatform = caSourceModule.targetPlatform
            moduleName = caSourceModule.name
            useLightTree = false
            macroConstructionMode = MacroConstructionService.Mode.DEGRADED
            macroCompilationCacheContext = MacroCompilationCacheContext(
                targetPlatform = caSourceModule.targetPlatform,
                runtimeLoaderEnvironmentFingerprint = sdk.id,
            )
            caSourceModule.psiRoots.mapNotNull { it.virtualFile }.forEach { addCangJieSourceRoot(it.path) }
            macroExecutorFactory = MacroExecutorFactory { executor }
            installDefaultMacroFragmentParserFactory(project)
            macroConstructionReadAccess = IntelliJTestMacroConstructionReadAccess
        }
        val construction = FrontendMacroConstructionService(configuration).expand(
            pre = pre,
            context = resolutionContext,
            classification = classification,
            mode = MacroConstructionService.Mode.DEGRADED,
        )
        assertTrue(
            construction is MacroConstructionResult.Degraded,
            "未知宏只应降级其自身 surface，同时保留成功宏的完整文件批次：${construction.registry.diagnostics}",
        )
        val recordableResult = assertNotNull(construction as? MacroConstructionResult.Recordable)
        assertTrue(executor.calls.any { it.idName == "Generated" }, "有效宏必须继续执行。")
        assertTrue(
            recordableResult.registry.diagnostics.any {
                it.kind == org.cangnova.cangjie.cfir.resolve.providers.macro.MacroConstructionDiagnostic.Kind.MACRO_UNRESOLVED
            },
            "失败 surface 必须保留结构化的未解析宏诊断。",
        )

        val preparedSnapshot = assertNotNull(llSession.prepareMacroSemanticSnapshot(pre, recordableResult))
        var published = false
        ApplicationManager.getApplication().runWriteAction {
            published = llSession.publishMacroSemanticSnapshot(pre, recordableResult, preparedSnapshot)
        }
        assertTrue(published, "IDE session 应原子发布含 typed error placeholder 的完整 degraded 批次。")

        val generatedReference = PsiTreeUtil.findChildrenOfType(sourceFile, CjSimpleNameExpression::class.java)
            .single { it.referencedName == "generated" }
        val generatedCall = PsiTreeUtil.findChildrenOfType(sourceFile, CjCallExpression::class.java)
            .single { it.text == "generated()" }
        val missingMacroCall = PsiTreeUtil.findChildrenOfType(sourceFile, CjMacroExpression::class.java)
            .single { it.text == "@Missing()" }
        val (diagnosticNames, completionNames, resolvedCall) = analyzeOffEdt {
            val diagnostics = analyze(sourceFile) {
                sourceFile.collectDiagnostics(CaDiagnosticCheckerFilter.ONLY_COMMON_CHECKERS)
                    .map { Triple(it.factoryName, it.defaultMessage, it.psi.textRange) }
                    .toList()
            }
            val completions = analyze(sourceFile) {
                getDeclarationsByNamePrefix("generated")
                    .mapNotNull { (it as? CaNamedSymbol)?.name }
                    .map { it.asString() }
                    .toList()
            }
            val resolved = analyze(generatedReference) {
                (generatedReference.resolveToSymbol() as? CaNamedSymbol)?.name?.asString()
            }
            val type = analyze(generatedCall) { generatedCall.expressionType?.presentation }
            Triple(
                diagnostics,
                completions,
                Pair(resolved, type),
            )
        }
        val (resolvedName, callType) = resolvedCall
        assertEquals(
            1,
            diagnosticNames.count { it.first == "MACRO_UNRESOLVED" },
            "错误宏必须保留一个 CFIR 宏解析诊断。diagnostics=$diagnosticNames",
        )
        val unresolvedMacroDiagnostic = diagnosticNames.single { it.first == "MACRO_UNRESOLVED" }
        assertTrue(
            missingMacroCall.textRange.contains(unresolvedMacroDiagnostic.third),
            "未解析宏诊断必须定位到 @Missing() 调用，而不能映射到成功宏或其它源码。" +
                "diagnostic=$unresolvedMacroDiagnostic, call=${missingMacroCall.textRange}",
        )
        assertFalse(
            diagnosticNames.any { it.first == "UNRESOLVED_IMPORT" },
            "直接导入已解析宏的宏包后，通配宏导入不应成为普通导入错误。diagnostics=$diagnosticNames",
        )
        assertFalse(
            diagnosticNames.any { (name, message, _) ->
                name == "UNRESOLVED_REFERENCE" && message.contains("generated")
            },
            "失败宏不能抹掉同批成功宏产生的 generated 声明。diagnostics=$diagnosticNames",
        )
        assertFalse(
            diagnosticNames.any { it.first == "CONFLICTING_OVERLOADS" },
            "同一声明不得因 degraded 快照发布而重复注入。diagnostics=$diagnosticNames",
        )
        assertEquals(1, completionNames.count { it == "generated" }, "成功宏声明在普通补全中只能出现一次。")
        kotlin.test.assertEquals(
            expected = "generated",
            actual = resolvedName,
            message = "普通名称解析应指向成功宏生成的声明。",
        )
        kotlin.test.assertEquals(
            expected = "Int64",
            actual = callType,
            message = "成功宏生成的声明应参与调用表达式类型分析。",
        )
    }

    /**
     * 新编排链路（environment → 服务 → 构造 → 屏障发布）的确定性验证。
     *
     * 引擎只替换 artifact 定位（直接提供宏定义），执行器使用 [DeterministicMacroExecutor]，
     * 因此不依赖真实 SDK / LSPMacroServer；验证 analysis:macro-expansion 的编排、发布与宿主回调契约。
     */
    fun testAnalysisOrchestrationPublishesAndRebuildsSnapshotWithDeterministicEngine() {
        val module = createModuleInTmpDir("macro-orchestration-app") {
            listOf(
                FileWithText(
                    "Host.cj",
                    """
                    package sample
                    import macros.*

                    public func ideTarget(): Int64 { return 42 }
                    @Generated public func marker(): Int64 { return 0 }
                    public func useGenerated(): Int64 { return generated() }
                    """.trimIndent(),
                ),
            )
        }
        val caSourceModule = module.toCaSourceModule()
        val sourceFile = sourceFile(module)
        unregisterProductionMacroSessionEnvironment()

        val definitions = listOf(
            MacroDefinitionEntry(
                packageFqName = FqName("macros"),
                name = Name.identifier("Generated"),
                source = MacroDefinitionEntry.Source.MACRO_ARTIFACT,
            ),
        )
        val executor = DeterministicMacroExecutor(
            generatedText = "public func generated(): Int64 { return ideTarget() }",
            generatedTextByMacroName = mapOf(
                "Generated" to "public func generated(): Int64 { return ideTarget() }",
            ),
        )
        val engine = object : MacroSemanticExpansionEngine {
            override fun prepareArtifacts(
                configuration: CompilerConfiguration,
                classifications: List<MacroDemandClassification>,
            ): MacroExpansionArtifactPreparation = MacroExpansionArtifactPreparation(definitions = definitions)

            override fun buildSymbolIndex(
                pre: PreMacroRawBuildResult,
                artifacts: MacroExpansionArtifactPreparation,
            ) = buildMacroSymbolIndex(pre, macroArtifactDefinitions = artifacts.definitions)

            override fun bindImports(pre: PreMacroRawBuildResult, index: MacroSymbolIndex) =
                bindMacroImports(pre, index)

            override fun expand(
                pre: PreMacroRawBuildResult,
                context: MacroResolutionContext,
                classification: MacroDemandClassification,
                configuration: CompilerConfiguration,
                diagnostics: List<MacroConstructionDiagnostic>,
                mode: MacroConstructionService.Mode,
            ): MacroConstructionResult = FrontendMacroConstructionService(configuration).expand(
                pre = pre,
                context = context,
                classification = classification,
                mode = mode,
                preConstructionDiagnostics = diagnostics,
            )
        }
        var constructionStarted = 0
        var published = 0
        val environment = object : MacroSemanticExpansionEnvironment {
            override fun sdk(module: CaSourceModule): SdkHandle? = null

            override fun roots(module: CaSourceModule) = ModuleRoots(
                sourceRoots = module.psiRoots.mapNotNull { it.virtualFile?.path },
                classpathRoots = emptyList(),
            )

            override fun revision(module: CaSourceModule) = MacroExpansionRevision(
                moduleKey = module.moduleDescription,
                psiModificationCount = PsiModificationTracker.getInstance(project).modificationCount,
                projectRootModificationCount = 0,
                compilerSettingsModificationCount = 0,
                sdkKey = null,
            )

            override fun readAccess(): MacroConstructionReadAccess = IntelliJTestMacroConstructionReadAccess

            override fun barrier(): MacroExpansionBarrier = object : MacroExpansionBarrier {
                override fun <T> publish(block: () -> T): T? {
                    var result: T? = null
                    ApplicationManager.getApplication().invokeAndWait {
                        result = WriteAction.compute<T?, RuntimeException> { block() }
                    }
                    return result
                }
            }

            override fun compilerConfiguration(
                module: CaSourceModule,
                roots: ModuleRoots,
                sdk: SdkHandle?,
            ): CompilerConfiguration = CompilerConfiguration().apply {
                languageVersionSettings = caSourceModule.languageVersionSettings
                targetPlatform = caSourceModule.targetPlatform
                moduleName = caSourceModule.name
                useLightTree = false
                macroConstructionMode = MacroConstructionService.Mode.DEGRADED
                macroCompilationCacheContext = MacroCompilationCacheContext(
                    targetPlatform = caSourceModule.targetPlatform,
                    runtimeLoaderEnvironmentFingerprint = "deterministic-orchestration-test",
                )
                roots.sourceRoots.forEach { addCangJieSourceRoot(it) }
                macroExecutorFactory = MacroExecutorFactory { executor }
                installDefaultMacroFragmentParserFactory(project)
                macroConstructionReadAccess = IntelliJTestMacroConstructionReadAccess
            }

            override fun installFragmentParser(module: CaSourceModule, configuration: CompilerConfiguration) {
                configuration.installDefaultMacroFragmentParserFactory(project)
            }

            override fun engine(): MacroSemanticExpansionEngine = engine

            override fun onConstructionStarted(session: LLCfirResolvableModuleSession) {
                constructionStarted++
            }

            override fun onPublished(session: LLCfirResolvableModuleSession, files: Set<VirtualFile>) {
                published++
                org.cangnova.cangjie.macro.analysis.MacroSemanticHighlightingRefreshService
                    .getInstance(project)
                    .finishConstruction(session)
            }

            override fun onAbandoned(
                session: LLCfirResolvableModuleSession,
                outcome: MacroExpansionOutcome,
            ) {
                org.cangnova.cangjie.macro.analysis.MacroSemanticHighlightingRefreshService
                    .getInstance(project)
                    .finishConstruction(session)
            }
        }
        MacroSemanticExpansionEnvironment.registerExtension(project, environment)

        val session = runProjectStructureReadAction {
            LLCfirSessionCache.getInstance(project).getSession(caSourceModule) as LLCfirResolvableModuleSession
        }
        val snapshot = awaitMacroSemanticSnapshot(session, timeoutSeconds = 60)
        assertTrue(
            Name.identifier("generated") in snapshot.macroGeneratedCallableNames(FqName("sample")),
            "确定性引擎展开后应发布带宏来源标记的 generated callable；" +
                "callables=${snapshot.callableNames(FqName("sample"))}, " +
                "diagnostics=${snapshot.registry.diagnostics}",
        )
        assertEquals(1, constructionStarted)
        assertEquals(1, published)
        assertEquals(1L, session.preMacroRawBuildCount())
        val resolvedGeneratedName = analyzeOffEdt {
            analyze(sourceFile) {
                PsiTreeUtil.findChildrenOfType(sourceFile, CjSimpleNameExpression::class.java)
                    .single { it.referencedName == "generated" }
                    .let { reference -> (reference.resolveToSymbol() as? CaNamedSymbol)?.name?.asString() }
            }
        }
        assertEquals("generated", resolvedGeneratedName)

        // 编辑后失效 session：新 revision 必须使旧快照失效并重建，且每 revision 只发布一次。
        val revisionBeforeEdit = PsiModificationTracker.getInstance(project).modificationCount
        WriteCommandAction.runWriteCommandAction(project) {
            val document = assertNotNull(FileDocumentManager.getInstance().getDocument(sourceFile.virtualFile))
            document.insertString(document.textLength, "\n// macro orchestration revision change\n")
            PsiDocumentManager.getInstance(project).commitDocument(document)
        }
        assertTrue(
            PsiModificationTracker.getInstance(project).modificationCount != revisionBeforeEdit,
            "编辑必须改变 PSI 修改计数，否则 revision 不会失效",
        )
        ApplicationManager.getApplication().runWriteAction {
            LLCfirSessionInvalidationService.getInstance(project).invalidateAll(
                includeLibraryModules = false,
                diagnosticInformation = "macro orchestration revision test",
            )
        }
        assertFalse(session.isValid, "编辑并失效后不能继续持有旧宏快照。")

        val rebuiltSession = runProjectStructureReadAction {
            LLCfirSessionCache.getInstance(project).getSession(caSourceModule) as LLCfirResolvableModuleSession
        }
        val rebuiltSnapshot = awaitMacroSemanticSnapshot(rebuiltSession, timeoutSeconds = 60)
        assertNotSame(snapshot, rebuiltSnapshot, "新 revision 必须发布新快照，而不是复用旧实例。")
        assertEquals(2, constructionStarted)
        assertEquals(2, published)
        assertTrue(
            Name.identifier("generated") in rebuiltSnapshot.macroGeneratedCallableNames(FqName("sample")),
            "重建的快照必须仍然包含宏生成声明。",
        )
    }

    /**
     * 取消契约：构造进行中失效 session，必须通过 `onAbandoned` 收尾且不得发布快照。
     *
     * 用阻塞引擎把构造停在 `expand` 内，再失效 session；session 的 requestDisposable 被释放时会
     * cancel 在途任务并中断构造线程，框架据此走 `onAbandoned`（CANCELLED / INPUT_CHANGED）。
     */
    fun testSessionInvalidationCancelsInFlightConstruction() {
        val module = createModuleInTmpDir("macro-cancel-app") {
            listOf(
                FileWithText(
                    "Host.cj",
                    """
                    package sample
                    import macros.*

                    public func ideTarget(): Int64 { return 42 }
                    @Generated public func marker(): Int64 { return 0 }
                    """.trimIndent(),
                ),
            )
        }
        val caSourceModule = module.toCaSourceModule()
        unregisterProductionMacroSessionEnvironment()

        val definitions = listOf(
            MacroDefinitionEntry(
                packageFqName = FqName("macros"),
                name = Name.identifier("Generated"),
                source = MacroDefinitionEntry.Source.MACRO_ARTIFACT,
            ),
        )
        val constructionEntered = CountDownLatch(1)
        val abandoned = CountDownLatch(1)
        var abandonedOutcome: MacroExpansionOutcome? = null
        var published = 0
        val engine = object : MacroSemanticExpansionEngine {
            override fun prepareArtifacts(
                configuration: CompilerConfiguration,
                classifications: List<MacroDemandClassification>,
            ): MacroExpansionArtifactPreparation = MacroExpansionArtifactPreparation(definitions = definitions)

            override fun buildSymbolIndex(
                pre: PreMacroRawBuildResult,
                artifacts: MacroExpansionArtifactPreparation,
            ) = buildMacroSymbolIndex(pre, macroArtifactDefinitions = artifacts.definitions)

            override fun bindImports(pre: PreMacroRawBuildResult, index: MacroSymbolIndex) =
                bindMacroImports(pre, index)

            override fun expand(
                pre: PreMacroRawBuildResult,
                context: MacroResolutionContext,
                classification: MacroDemandClassification,
                configuration: CompilerConfiguration,
                diagnostics: List<MacroConstructionDiagnostic>,
                mode: MacroConstructionService.Mode,
            ): MacroConstructionResult {
                constructionEntered.countDown()
                // 永不释放：只有 session 失效时的 interrupt 能让构造退出。
                CountDownLatch(1).await()
                error("构造应在 session 失效时被中断")
            }
        }
        val environment = object : MacroSemanticExpansionEnvironment {
            override fun sdk(module: CaSourceModule): SdkHandle? = null

            override fun roots(module: CaSourceModule) = ModuleRoots(
                sourceRoots = module.psiRoots.mapNotNull { it.virtualFile?.path },
                classpathRoots = emptyList(),
            )

            override fun revision(module: CaSourceModule) = MacroExpansionRevision(
                moduleKey = module.moduleDescription,
                psiModificationCount = PsiModificationTracker.getInstance(project).modificationCount,
                projectRootModificationCount = 0,
                compilerSettingsModificationCount = 0,
                sdkKey = null,
            )

            override fun readAccess(): MacroConstructionReadAccess = IntelliJTestMacroConstructionReadAccess

            override fun barrier(): MacroExpansionBarrier = object : MacroExpansionBarrier {
                override fun <T> publish(block: () -> T): T? {
                    var result: T? = null
                    ApplicationManager.getApplication().invokeAndWait {
                        result = WriteAction.compute<T?, RuntimeException> { block() }
                    }
                    return result
                }
            }

            override fun compilerConfiguration(
                module: CaSourceModule,
                roots: ModuleRoots,
                sdk: SdkHandle?,
            ): CompilerConfiguration = CompilerConfiguration().apply {
                languageVersionSettings = caSourceModule.languageVersionSettings
                targetPlatform = caSourceModule.targetPlatform
                moduleName = caSourceModule.name
                roots.sourceRoots.forEach { addCangJieSourceRoot(it) }
                macroConstructionReadAccess = IntelliJTestMacroConstructionReadAccess
            }

            override fun installFragmentParser(module: CaSourceModule, configuration: CompilerConfiguration) = Unit

            override fun engine(): MacroSemanticExpansionEngine = engine

            override fun onConstructionStarted(session: LLCfirResolvableModuleSession) = Unit

            override fun onPublished(session: LLCfirResolvableModuleSession, files: Set<VirtualFile>) {
                published++
            }

            override fun onAbandoned(session: LLCfirResolvableModuleSession, outcome: MacroExpansionOutcome) {
                abandonedOutcome = outcome
                abandoned.countDown()
            }
        }
        MacroSemanticExpansionEnvironment.registerExtension(project, environment)

        val session = runProjectStructureReadAction {
            LLCfirSessionCache.getInstance(project).getSession(caSourceModule) as LLCfirResolvableModuleSession
        }
        assertTrue(
            awaitConstructionSignal(constructionEntered, "构造进入 expand"),
            "构造必须进入 expand，才能验证在途取消",
        )

        ApplicationManager.getApplication().runWriteAction {
            LLCfirSessionInvalidationService.getInstance(project).invalidateAll(
                includeLibraryModules = false,
                diagnosticInformation = "macro orchestration cancellation test",
            )
        }
        assertFalse(session.isValid, "失效后 session 不能保持有效。")
        assertTrue(
            awaitConstructionSignal(abandoned, "失效构造报告 onAbandoned"),
            "在途构造被取消时必须调用 onAbandoned，否则宿主会永久等待",
        )
        assertTrue(
            abandonedOutcome == MacroExpansionOutcome.CANCELLED ||
                abandonedOutcome == MacroExpansionOutcome.INPUT_CHANGED,
            "取消路径只能报告 CANCELLED / INPUT_CHANGED，不得报告 PUBLISHED 或 FAILED：outcome=$abandonedOutcome",
        )
        assertEquals(0, published)
    }

    /**
     * 无宏模块的 parity 契约：不发布快照、不制造第二棵 CFIR；失效重建后仍然不发布。
     *
     * 发布宏语义快照的完整生命周期（真实宏 artifact → 发布 → 失效重建）由
     * `testRealMacroArtifactCompilationFeedsPublishedSemanticSnapshot` 覆盖。
     */
    fun testRegisteredSessionConfiguratorSkipsSnapshotForMacroFreeModule() {
        val module = createModuleInTmpDir("macro-semantic-lifecycle") {
            listOf(
                FileWithText(
                    "Host.cj",
                    """
                    package sample

                    public func stable(): Int64 { 42 }
                    """.trimIndent(),
                ),
            )
        }
        val sourceModule = module.toCaSourceModule()
        val cache = LLCfirSessionCache.getInstance(project)

        val firstSession = runProjectStructureReadAction {
            cache.getSession(sourceModule) as LLCfirResolvableModuleSession
        }
        awaitNoMacroSemanticSnapshot(firstSession)
        assertEquals(0L, firstSession.preMacroRawBuildCount(), "无宏模块必须在 raw 构建前短路")
        assertNull(
            firstSession.macroSemanticSnapshot,
            "无宏模块不得发布宏语义快照：identity 快照会为同一处声明制造第二棵 CFIR。",
        )

        ApplicationManager.getApplication().runWriteAction {
            LLCfirSessionInvalidationService.getInstance(project).invalidateAll(
                includeLibraryModules = false,
                diagnosticInformation = "macro semantic snapshot lifecycle integration test",
            )
        }
        assertFalse(firstSession.isValid, "源码 session 失效后不能继续持有旧宏快照。")

        val rebuiltSession = runProjectStructureReadAction {
            cache.getSession(sourceModule) as LLCfirResolvableModuleSession
        }
        assertNotSame(firstSession, rebuiltSession, "失效后的源码模块必须创建新的 LL session。")
        awaitNoMacroSemanticSnapshot(rebuiltSession)
        assertEquals(0L, rebuiltSession.preMacroRawBuildCount(), "重建的无宏 session 也不得发生 raw 构建")
        assertNull(
            rebuiltSession.macroSemanticSnapshot,
            "重建后的无宏模块也不得发布快照。",
        )
    }

    fun testRealMacroArtifactCompilationFeedsPublishedSemanticSnapshot() {
        val sdkHome = System.getenv("CANGJIE_HOME")?.let(Path::of)
        val compilerName = if (System.getProperty("os.name").startsWith("Windows")) "cjc.exe" else "cjc"
        val macroServerName = if (System.getProperty("os.name").startsWith("Windows")) "LSPMacroServer.exe" else "LSPMacroServer"
        assumeTrue(
            "Set CANGJIE_HOME to run the real macro semantic integration test",
            sdkHome != null &&
                Files.isRegularFile(sdkHome.resolve("bin").resolve(compilerName)) &&
                Files.isRegularFile(sdkHome.resolve("tools/bin").resolve(macroServerName)),
        )

        val registry = CjSdkRegistry.getInstance()
        val existingSdk = registry.getSdkByPath(requireNotNull(sdkHome))
        val externalSdk = existingSdk ?: registry.registerSdkPath(requireNotNull(sdkHome))
        if (externalSdk?.isValid != true) {
            if (existingSdk == null) externalSdk?.let { registry.unregisterSdk(it.id) }
            assumeTrue("The configured CangJie SDK is not valid", false)
        }
        val realSdk = requireNotNull(externalSdk)

        val sdkConfig = CjProjectSdkConfig.getInstance(project)
        try {
            ApplicationManager.getApplication().invokeAndWait {
                sdkConfig.setProjectSdkId(realSdk.id)
            }
            val module = runOnEdt {
                val appModule = createModuleInTmpDir("macro-real-semantic-app") {
                    listOf(
                        FileWithText(
                            "Host.cj",
                            """
                            package sample
                            import macros.Generate
                            import macros.GenerateConflict
                            import macros.GenerateAliasConflict
                            import macros.GenerateAlphaConflict

                            public func ideTarget(): Int64 { return 42 }
                            @Generate
                            public func carrier(): Unit {}
                            public func useGenerated(): Int64 { return generated() }

                            public func duplicateTarget(): Int64 { return 1 }
                            @GenerateConflict
                            public func duplicateCarrier(): Unit {}
                            @GenerateAliasConflict
                            public func aliasCarrier(): Unit {}
                            public func alphaTarget<T>(value: T): Int64 { return 1 }
                            @GenerateAlphaConflict
                            public func alphaCarrier(): Unit {}
                            """.trimIndent(),
                        ),
                    )
                }
                val macroSourceRoot = Path.of(
                    ModuleRootManager.getInstance(appModule).contentRoots.single().path,
                ).resolve("macro-src")
                Files.createDirectories(macroSourceRoot)
                Files.writeString(
                    macroSourceRoot.resolve("Macros.cj"),
                    """
                    macro package macros

                    import std.ast.*

                    public macro Generate(input: Tokens): Tokens {
                        return quote(public func generated(): Int64 { return ideTarget() })
                    }

                    public macro GenerateConflict(input: Tokens): Tokens {
                        return quote(public func duplicateTarget(): Int64 { return 2 })
                    }

                    public macro GenerateAliasConflict(input: Tokens): Tokens {
                        return quote(
                            type NumberAlias = Int64;
                            public func aliasTarget(value: NumberAlias): Int64 { return value };
                            public func aliasTarget(value: Int64): Int64 { return value }
                        )
                    }

                    public macro GenerateAlphaConflict(input: Tokens): Tokens {
                        return quote(public func alphaTarget<U>(value: U): Int64 { return 2 })
                    }
                    """.trimIndent(),
                )
                appModule.addSourceContentRoot(macroSourceRoot)
                appModule
            }
            IndexingTestUtil.waitUntilIndexesAreReady(project)
            val sourceModule = module.toCaSourceModule()
            val file = runProjectStructureReadAction { sourceFile(module) }
            val session = runProjectStructureReadAction {
                LLCfirSessionCache.getInstance(project).getSession(sourceModule) as LLCfirResolvableModuleSession
            }
            assertTrue(session.isValid, "宏语义快照 session 应在调度时保持有效。")
            assertSame(sourceModule, session.caModule)
            assertTrue(
                LLCfirSessionConfigurator.extensionPointName.getExtensionList(project)
                    .any { it.javaClass.name == "org.cangnova.cangjie.analysis.macro.expansion.MacroSemanticSessionConfigurator" },
                "Analysis 框架应在 project extension point 中注册宏语义 session 触发器。",
            )
            assertNotNull(
                org.cangnova.cangjie.analysis.macro.expansion.MacroSemanticExpansionEnvironment
                    .getInstance(project),
                "产品插件应注册宏语义展开环境（宿主只提供取值、屏障与回调）。",
            )
            val snapshot = awaitMacroSemanticSnapshot(session, timeoutSeconds = 60)
            assertTrue(
                Name.identifier("generated") in snapshot.macroGeneratedCallableNames(FqName("sample")),
                "真实宏 artifact 展开后应发布带宏来源标记的 generated callable；" +
                    "sampleCallables=${snapshot.callableNames(FqName("sample"))}, " +
                    "diagnostics=${snapshot.registry.diagnostics}",
            )
            val ideTargetOverloadDiagnostics = analyzeOffEdt {
                analyze(file) {
                    file.collectDiagnostics(CaDiagnosticCheckerFilter.ONLY_COMMON_CHECKERS)
                        .filter { it.factoryName == "CONFLICTING_OVERLOADS" }
                        .map { diagnostic ->
                            val declarationText = (diagnostic as? CaDiagnosticWithPsi<*>)?.psi?.text
                            "${diagnostic.defaultMessage} at '$declarationText'"
                        }
                        .toList()
                }
            }
            assertTrue(
                ideTargetOverloadDiagnostics.none { "ideTarget" in it },
                "一个 source ideTarget 被宏生成函数体引用时不能报告重载冲突；" +
                    "actual=$ideTargetOverloadDiagnostics, " +
                    "snapshotCallables=${snapshot.callableNames(FqName("sample"))}",
            )
            val generatedDeclarationConflicts = analyzeOffEdt {
                analyze(file) {
                    file.collectDiagnostics(CaDiagnosticCheckerFilter.ONLY_COMMON_CHECKERS)
                        .filter { it.factoryName == "CONFLICTING_OVERLOADS" }
                        .map { diagnostic ->
                            val diagnosticPsi = (diagnostic as? CaDiagnosticWithPsi<*>)?.psi
                            diagnostic.defaultMessage to diagnosticPsi
                        }
                        .toList()
                }
            }
            assertEquals(
                3,
                generatedDeclarationConflicts.size,
                "真实 SDK 宏产生的 duplicateTarget 与源码声明、以及 NumberAlias/Int64 等价参数类型属于两个同签名冲突簇，" +
                    "alpha-equivalent 泛型参数也形成第三个冲突簇；IDE 每簇应保留一个完整诊断；" +
                    "actual=${generatedDeclarationConflicts.map { (message, psi) -> "$message at '$psi'" }}",
            )
            assertEquals(
                setOf("duplicateTarget", "aliasTarget", "alphaTarget"),
                generatedDeclarationConflicts.mapNotNull { (message, _) ->
                    when {
                        "duplicateTarget" in message -> "duplicateTarget"
                        "aliasTarget" in message -> "aliasTarget"
                        "alphaTarget" in message -> "alphaTarget"
                        else -> null
                    }
                }.toSet(),
                "真实宏重复声明诊断必须保留各自的函数名；actual=${generatedDeclarationConflicts.map { it.first }}",
            )
            runProjectStructureReadAction {
                generatedDeclarationConflicts.forEach { (message, diagnosticPsi) ->
                    val psi = assertNotNull(
                        diagnosticPsi,
                        "宏生成声明冲突必须映射到可导航的宿主 PSI；diagnostic=$message",
                    )
                    val expectedMacroCall = when {
                        "duplicateTarget" in message -> "@GenerateConflict"
                        "alphaTarget" in message -> "@GenerateAlphaConflict"
                        else -> "@GenerateAliasConflict"
                    }
                    val expectedMacroExpression = PsiTreeUtil.findChildrenOfType(file, CjMacroExpression::class.java)
                        .single { it.text.startsWith(expectedMacroCall) }
                    assertSame(
                        file,
                        psi.containingFile,
                        "宏生成声明诊断必须属于当前宿主源码文件；diagnostic=$message, psi='$psi'",
                    )
                    assertEquals(
                        expectedMacroExpression.textRange,
                        psi.textRange,
                        "宏生成声明诊断必须精确映射到对应宏调用 PSI；expected=$expectedMacroCall, actual='$psi'",
                    )
                }
            }

            val (generatedReference, generatedCall) = runProjectStructureReadAction {
                val reference = PsiTreeUtil.findChildrenOfType(file, CjSimpleNameExpression::class.java)
                    .single { it.referencedName == "generated" }
                val call = PsiTreeUtil.findChildrenOfType(file, CjCallExpression::class.java)
                    .single { it.text == "generated()" }
                reference to call
            }
            val (completionCandidates, resolvedGeneratedName, generatedCallType) = analyzeOffEdt {
                val candidates = analyze(file) {
                    getDeclarationsByNamePrefix("generated")
                        .mapNotNull { (it as? CaNamedSymbol)?.name }
                        .toList()
                }
                val resolvedName = analyze(generatedReference) {
                    (generatedReference.resolveToSymbol() as? CaNamedSymbol)?.name?.asString()
                }
                val callType = analyze(generatedCall) { generatedCall.expressionType?.presentation }
                Triple(candidates, resolvedName, callType)
            }
            assertTrue(
                Name.identifier("generated") in completionCandidates,
                "普通 Analysis API 名称补全应读取真实宏展开结果。",
            )
            assertEquals("generated", resolvedGeneratedName)
            assertEquals("Int64", generatedCallType)

            val macroSourceFile = assertNotNull(runProjectStructureReadAction {
                val macroRoot = ModuleRootManager.getInstance(module).sourceRoots.single {
                    it.findFileByRelativePath("Macros.cj") != null
                }
                PsiManager.getInstance(project).findFile(assertNotNull(macroRoot.findFileByRelativePath("Macros.cj"))) as? CjFile
            })
            val macroVirtualFile = assertNotNull(macroSourceFile.virtualFile)
            val macroDocument = assertNotNull(PsiDocumentManager.getInstance(project).getDocument(macroSourceFile))
            assertSame(runProjectStructureReadAction { FileDocumentManager.getInstance().getDocument(macroVirtualFile) }, macroDocument,
                "宏源码修改必须使用平台绑定到实际 VFS 文件的文档。")
            val originalMacroText = runProjectStructureReadAction { macroSourceFile.text }
            val changedMacroText = originalMacroText.replace(
                "public func generated(): Int64",
                "public func generatedFromUpdatedArtifact(): Int64",
            )
            assertTrue(changedMacroText != originalMacroText, "测试必须实际改变宏 artifact 的生成声明名称。")
            runOnEdt {
                WriteCommandAction.runWriteCommandAction(project) {
                    macroDocument.setText(changedMacroText)
                    PsiDocumentManager.getInstance(project).commitDocument(macroDocument)
                }
                assertEquals(changedMacroText, macroDocument.text)
                assertTrue(FileDocumentManager.getInstance().isDocumentUnsaved(macroDocument),
                    "真实源码编辑必须进入平台待保存文档集合。")
                assertTrue(FileDocumentManager.getInstance().isFileModified(macroVirtualFile),
                    "待保存源码必须具有实际文件修改资格；document=${macroDocument.modificationStamp}, " +
                        "vfs=${macroVirtualFile.modificationStamp}, filesystem=${macroVirtualFile.fileSystem}, type=${macroVirtualFile.javaClass}")
                FileDocumentManager.getInstance().saveDocument(macroDocument)
                assertFalse(FileDocumentManager.getInstance().isDocumentUnsaved(macroDocument),
                    "平台保存必须完成后才能验证磁盘输入并触发宏工件重编译。")
                // IJ262/263 的本地 VFS 异步写盘；同步刷新先完成 fsync，再暴露磁盘输入。
                LocalFileSystem.getInstance().refreshNioFiles(
                    listOf(Path.of(macroVirtualFile.path)), false, false, null,
                )
            }
            kotlin.test.assertEquals(changedMacroText, Files.readString(Path.of(macroVirtualFile.path)),
                "平台保存后磁盘必须包含完整新源码；document=${macroDocument.modificationStamp}, " +
                    "vfs=${macroVirtualFile.modificationStamp}, filesystem=${macroVirtualFile.fileSystem}, " +
                    "vfsMatches=${macroVirtualFile.contentsToByteArray().toString(Charsets.UTF_8) == changedMacroText}")

            awaitSessionInvalidation(session, "已保存的宏源码变更必须使旧 LL session 与宏快照失效。")
            val artifactUpdatedSession = runProjectStructureReadAction {
                LLCfirSessionCache.getInstance(project).getSession(sourceModule) as LLCfirResolvableModuleSession
            }
            assertNotSame(session, artifactUpdatedSession, "宏 artifact 源码变化后必须创建新的源模块 LL session。")
            val artifactUpdatedSnapshot = awaitMacroSemanticSnapshot(artifactUpdatedSession, timeoutSeconds = 60)
            assertTrue(
                Name.identifier("generatedFromUpdatedArtifact") in
                    artifactUpdatedSnapshot.macroGeneratedCallableNames(FqName("sample")),
                "保存宏源码后应重新编译 `.cjo` 并发布新生成声明；" +
                    "generatedNames=${artifactUpdatedSnapshot.macroGeneratedCallableNames(FqName("sample"))}",
            )
            assertFalse(
                Name.identifier("generated") in artifactUpdatedSnapshot.macroGeneratedCallableNames(FqName("sample")),
                "新宏 artifact 的快照不能残留旧 generated 声明。",
            )

            val hostDocument = assertNotNull(PsiDocumentManager.getInstance(project).getDocument(file))
            val hostVirtualFile = assertNotNull(file.virtualFile)
            val originalHostText = runProjectStructureReadAction { file.text }
            val changedHostText = originalHostText.replace(
                "@Generate\npublic func carrier(): Unit {}",
                "public func carrier(): Unit {}",
            )
            assertTrue(changedHostText != originalHostText, "测试必须实际移除宿主 PSI 中的宏调用。")
            runOnEdt {
                WriteCommandAction.runWriteCommandAction(project) {
                    hostDocument.setText(changedHostText)
                    PsiDocumentManager.getInstance(project).commitDocument(hostDocument)
                }
            }
            assertTrue(
                FileDocumentManager.getInstance().isFileModified(hostVirtualFile),
                "本次语义重建应读取未保存的 IDE Document/PSI 缓冲区。",
            )

            awaitSessionInvalidation(
                artifactUpdatedSession,
                "宿主宏调用的未保存编辑必须使旧 LL session 与宏快照失效。",
            )

            val updatedSession = runProjectStructureReadAction {
                LLCfirSessionCache.getInstance(project).getSession(sourceModule) as LLCfirResolvableModuleSession
            }
            assertNotSame(artifactUpdatedSession, updatedSession, "未保存 PSI 缓冲区改变后必须构造新的源模块 LL session。")
            val updatedSnapshot = awaitMacroSemanticSnapshot(updatedSession, timeoutSeconds = 60)
            assertFalse(
                Name.identifier("generatedFromUpdatedArtifact") in
                    updatedSnapshot.macroGeneratedCallableNames(FqName("sample")),
                "新快照不能继续暴露已从未保存 PSI 缓冲区中移除的宏生成声明。",
            )
            assertFalse(
                Name.identifier("generatedFromUpdatedArtifact") in updatedSnapshot.callableNames(FqName("sample")),
                "新快照必须整体替换旧展开结果，不能重复注入旧宏生成声明。",
            )
        } finally {
            if (existingSdk == null) {
                externalSdk?.let { registry.unregisterSdk(it.id) }
            }
        }
    }

    /**
     * 使用内嵌源码或用户工程的 `src/main.cj`、`src/macros/ide_smoke_macros.cj` 构建临时 IDE 模块，
     * 验证 expanded CFIR 诊断、生成 API 解析与转到声明。源码目录模式只复制文本，不加载 cjpm 项目模型。
     */
    fun testMacroSourceFixtureDiagnosticsAndGeneratedApiNavigation() {
        val smokeProjectRoot = System.getenv("CANGJIE_MACRO_IDE_SMOKE_PROJECT")?.let(Path::of)
        fun smokeProjectFile(relativePath: String): Path? {
            if (smokeProjectRoot == null) return null
            val path = smokeProjectRoot.resolve(relativePath)
            require(Files.isRegularFile(path)) {
                "CANGJIE_MACRO_IDE_SMOKE_PROJECT must contain $relativePath; missing $path"
            }
            return path
        }

        val hostFile = smokeProjectFile("src/main.cj")
        val macroFile = smokeProjectFile("src/macros/ide_smoke_macros.cj")
        val macroFileName = if (macroFile != null) "ide_smoke_macros.cj" else "IdeSmokeMacros.cj"
        val hostSource = hostFile?.let(Files::readString) ?:
            """
            package untitled89

            import untitled89.macros.AttributeConcat
            import untitled89.macros.ContextInner
            import untitled89.macros.ContextOuter
            import untitled89.macros.DeclareGeneratedApi
            import untitled89.macros.DeclareGeneratedReference
            import untitled89.macros.EchoTokens
            import untitled89.macros.MakeInt64
            import untitled89.macros.ReportWarning

            func ideTarget(): Int64 { return 40 }

            @DeclareGeneratedApi
            func generatedApiCarrier(): Unit {}

            @DeclareGeneratedReference
            func generatedReferenceCarrier(): Unit {}

            func generatedSemanticProbe(): Int64 {
                return generatedApiValue() + generatedReferenceValue()
            }

            func expressionMacroProbe(): Int64 {
                let constant: Int64 = @MakeInt64()
                let echoed: Int64 = @EchoTokens(1 + 1)
                return constant + echoed
            }

            @AttributeConcat[public]
            class AttributeMacroProbe {
                var value: Int64 = 42
            }

            @ContextOuter
            class ContextMacroProbe {
                @ContextInner
                var firstCount: Int64 = 40

                @ContextInner
                var secondCount: Int64 = 2
            }

            func generatedContextProbe(): Int64 {
                let value = ContextMacroProbe()
                return value.generatedCount()
            }

            func macroWarningProbe(): Int64 {
                return @ReportWarning(7)
            }

            main(): Int64 {
                println("generated API = ${'$'}{generatedSemanticProbe()}")
                println("nested macro result = ${'$'}{generatedContextProbe()}")
                println("expression macros = ${'$'}{expressionMacroProbe()}")
                return 0
            }
            """.trimIndent()
        val macroSource = macroFile?.let(Files::readString) ?:
            """
            macro package untitled89.macros

            import std.ast.*

            public macro EchoTokens(input: Tokens): Tokens { return input }

            public macro MakeInt64(input: Tokens): Tokens { return quote(42) }

            public macro ReportWarning(input: Tokens): Tokens {
                diagReport(
                    DiagReportLevel.WARNING,
                    input,
                    "IDE 宏手工测试警告",
                    "这是由 ReportWarning 宏产生的 hint。"
                )
                return input
            }

            public macro AttributeConcat(attributeTokens: Tokens, inputTokens: Tokens): Tokens {
                return attributeTokens + inputTokens
            }

            public macro DeclareGeneratedApi(input: Tokens): Tokens {
                return quote(public func generatedApiValue(): Int64 { return 40 + 2 })
            }

            public macro DeclareGeneratedReference(input: Tokens): Tokens {
                return quote(public func generatedReferenceValue(): Int64 { return ideTarget() })
            }

            public macro ContextOuter(input: Tokens): Tokens {
                let childMessages = getChildMessages("ContextInner")
                let generatedFunction = quote(public func generatedCount() {
                )
                for (message in childMessages) {
                    let identifierName = message.getString("identifierName")
                    generatedFunction.append(Token(TokenKind.IDENTIFIER, identifierName))
                    generatedFunction.append(quote(+))
                }
                generatedFunction.append(quote(0))
                generatedFunction.append(quote(}))
                let generatedDeclaration = parseDecl(generatedFunction)
                let classDeclaration = (parseDecl(input) as ClassDecl).getOrThrow()
                classDeclaration.body.decls.add(generatedDeclaration)
                return classDeclaration.toTokens()
            }

            public macro ContextInner(input: Tokens): Tokens {
                assertParentContext("ContextOuter")
                let declaration = parseDecl(input)
                setItem("identifierName", declaration.identifier.value)
                return input
            }
            """.trimIndent()
        val sdkHome = System.getenv("CANGJIE_HOME")?.let(Path::of)
        val compilerName = if (System.getProperty("os.name").startsWith("Windows")) "cjc.exe" else "cjc"
        val macroServerName = if (System.getProperty("os.name").startsWith("Windows")) "LSPMacroServer.exe" else "LSPMacroServer"
        assumeTrue(
            "Set CANGJIE_HOME to run the real user macro diagnostic integration test",
            sdkHome != null &&
                Files.isRegularFile(sdkHome.resolve("bin").resolve(compilerName)) &&
                Files.isRegularFile(sdkHome.resolve("tools/bin").resolve(macroServerName)),
        )

        val registry = CjSdkRegistry.getInstance()
        val existingSdk = registry.getSdkByPath(requireNotNull(sdkHome))
        val externalSdk = existingSdk ?: registry.registerSdkPath(requireNotNull(sdkHome))
        if (externalSdk?.isValid != true) {
            if (existingSdk == null) externalSdk?.let { registry.unregisterSdk(it.id) }
            assumeTrue("The configured CangJie SDK is not valid", false)
        }

        val realSdk = requireNotNull(externalSdk)
        val sdkConfig = CjProjectSdkConfig.getInstance(project)
        val originalProjectSdkId = sdkConfig.getProjectSdkId()
        try {
            ApplicationManager.getApplication().invokeAndWait {
                sdkConfig.setProjectSdkId(realSdk.id)
            }
            val module = runOnEdt {
                val appModule = createModuleInTmpDir("macro-user-diagnostic-app") {
                    listOf(
                        FileWithText("main.cj", hostSource),
                    )
                }
                val sourceRoot = runProjectStructureReadAction {
                    Path.of(ModuleRootManager.getInstance(appModule).contentRoots.single().path)
                }
                val moduleRoot = requireNotNull(sourceRoot.parent) {
                    "The temporary module source root must be nested under its content root: $sourceRoot"
                }
                val macroSourceDirectory = sourceRoot.resolve("macros")
                Files.createDirectories(macroSourceDirectory)
                Files.writeString(
                    macroSourceDirectory.resolve(macroFileName),
                    macroSource,
                )
                val sourceRootVirtualFile = requireNotNull(
                    LocalFileSystem.getInstance().refreshAndFindFileByNioFile(sourceRoot),
                ) { "Cannot find CangJie source root: $sourceRoot" }
                sourceRootVirtualFile.refresh(false, true)
                val moduleRootVirtualFile = requireNotNull(
                    LocalFileSystem.getInstance().refreshAndFindFileByNioFile(moduleRoot),
                ) { "Cannot find temporary module content root: $moduleRoot" }
                ApplicationManager.getApplication().runWriteAction {
                    val rootModel = ModuleRootManager.getInstance(appModule).modifiableModel
                    try {
                        rootModel.contentEntries.forEach(rootModel::removeContentEntry)
                        val contentEntry = rootModel.addContentEntry(moduleRootVirtualFile)
                        contentEntry.addSourceFolder(sourceRootVirtualFile, CangJieSourceRootType)
                        rootModel.commit()
                    } finally {
                        if (!rootModel.isDisposed) rootModel.dispose()
                    }
                }
                appModule
            }

            IndexingTestUtil.waitUntilIndexesAreReady(project)
            val sourceModule = runProjectStructureReadAction { module.toCaSourceModule() }
            val file = runProjectStructureReadAction { sourceFile(module, "main.cj") }
            val expectedSourceRoot = runProjectStructureReadAction {
                assertNotNull(file.virtualFile).parent.path
            }
            val contentRoots = runProjectStructureReadAction {
                ModuleRootManager.getInstance(module).contentRoots.map {
                    Path.of(it.path).toAbsolutePath().normalize().toString()
                }
            }
            assertEquals(
                listOf(Path.of(expectedSourceRoot).parent.toAbsolutePath().normalize().toString()),
                contentRoots,
                "The temporary module content root and src source root must match untitled89.iml.",
            )
            val sourceRoots = runProjectStructureReadAction {
                sourceModule.psiRoots.mapNotNull { it.virtualFile?.path }
            }
            assertEquals(
                listOf(expectedSourceRoot),
                sourceRoots,
                "The macro navigation test must use the same single `src` CangJie source root as untitled89.iml.",
            )
            val session = runProjectStructureReadAction {
                LLCfirSessionCache.getInstance(project).getSession(sourceModule) as LLCfirResolvableModuleSession
            }
            val snapshot = awaitMacroSemanticSnapshot(session, timeoutSeconds = 90)
            val expressionMacroNames = snapshot.registry.originSurfaceById.values
                .filterIsInstance<MacroSurfaceExpr>()
                .mapNotNull { it.qualifiedName?.shortName()?.asString() }
                .sorted()
            assertEquals(
                listOf("EchoTokens", "MakeInt64", "ReportWarning"),
                expressionMacroNames,
                "The module macro construction input must traverse function bodies and collect each expression macro surface once.",
            )

            val unmappedSourceClassifiers = runProjectStructureReadAction {
                PsiTreeUtil.findChildrenOfType(file, CjClassLikeDeclaration::class.java)
                    .filter { it.isPhysical }
                    .filter { snapshot.classifierForSource(it) == null }
                    .map { declaration -> "${declaration.name} at ${declaration.textRange}" }
            }
            assertTrue(
                unmappedSourceClassifiers.isEmpty(),
                "Every physical class-like declaration must have an identity-preserving expanded CFIR mapping; " +
                    "unmapped=$unmappedSourceClassifiers",
            )

            val expectedFalseDiagnosticSites = listOf(
                "ideTarget declaration" to "ideTarget(): Int64",
                "AttributeConcat declaration" to "@AttributeConcat[public]",
                "ContextOuter declaration" to "@ContextOuter",
                "ContextMacroProbe constructor call" to "ContextMacroProbe()",
                "generatedSemanticProbe call" to "generatedSemanticProbe()",
                "generatedContextProbe call" to "generatedContextProbe()",
                "expressionMacroProbe call" to "expressionMacroProbe()",
            )
            val diagnosticSiteRanges = runProjectStructureReadAction {
                val text = file.text
                expectedFalseDiagnosticSites.map { (site, needle) ->
                    val start = if (site.endsWith(" call")) text.lastIndexOf(needle) else text.indexOf(needle)
                    assertTrue(start >= 0, "The regression fixture must retain the exact '$site' source site.")
                    site to TextRange(start, start + needle.length)
                }
            }

            val makeInt64MacroForPartialResolve = runProjectStructureReadAction {
                PsiTreeUtil.findChildrenOfType(file, CjMacroExpression::class.java)
                    .single { it.text == "@MakeInt64()" }
            }
            val echoTokensMacroForPartialResolve = runProjectStructureReadAction {
                PsiTreeUtil.findChildrenOfType(file, CjMacroExpression::class.java)
                    .single { it.text == "@EchoTokens(1 + 1)" }
            }
            val expressionMacroProbePsi = runProjectStructureReadAction {
                PsiTreeUtil.findChildrenOfType(file, CjNamedFunction::class.java)
                    .single { it.name == "expressionMacroProbe" }
            }
            val expressionMacroProbeCfir = assertNotNull(snapshot.declarationForSource(expressionMacroProbePsi) as? CfirFunction)
            val semanticCfirFile = assertNotNull(snapshot.fileForSource(file))
            assertSame(
                semanticCfirFile,
                expressionMacroProbeCfir.getContainingFile(),
                "A declaration from the published macro snapshot must resolve its CFIR owner to that same semantic file.",
            )
            assertTrue(
                Registry.`is`("kotlin.analysis.partialBodyAnalysis", true),
                "The macro CFIR regression requires the partial body analysis path to be enabled.",
            )
            assertTrue(
                expressionMacroProbeCfir.resolvePhase < CfirResolvePhase.BODY_RESOLVE,
                "The first macro mapping query must exercise partial body resolution before file diagnostics complete the body.",
            )
            fun collectCfirTreeElements(): List<org.cangnova.cangjie.cfir.CfirElement> = runProjectStructureReadAction {
                buildList {
                    expressionMacroProbeCfir.acceptChildren(object : org.cangnova.cangjie.cfir.visitors.CfirVisitorVoid() {
                        override fun visitElement(element: org.cangnova.cangjie.cfir.CfirElement) {
                            add(element)
                            element.acceptChildren(this, null)
                        }
                    }, null)
                }
            }
            fun collectCfirTreePaths(target: org.cangnova.cangjie.cfir.CfirElement): List<String> = runProjectStructureReadAction {
                val paths = mutableListOf<String>()
                fun visit(parent: org.cangnova.cangjie.cfir.CfirElement, path: String) {
                    val children = buildList {
                        parent.acceptChildren(object : org.cangnova.cangjie.cfir.visitors.CfirVisitorVoid() {
                            override fun visitElement(element: org.cangnova.cangjie.cfir.CfirElement) {
                                add(element)
                            }
                        }, null)
                    }
                    for ((index, child) in children.withIndex()) {
                        val childPath = "$path/${child::class.simpleName}[$index]"
                        if (child === target) paths += childPath
                        if (child !== target) visit(child, childPath)
                    }
                }
                visit(expressionMacroProbeCfir, expressionMacroProbeCfir::class.simpleName.orEmpty())
                paths
            }
            fun describeCfirTree(elements: List<org.cangnova.cangjie.cfir.CfirElement>): List<String> = runProjectStructureReadAction {
                elements.map { element ->
                    val sourcePsi = element.psi
                    "${element::class.simpleName}[${sourcePsi?.javaClass?.simpleName}: ${sourcePsi?.text}]"
                }
            }
            val cfirTreeBeforeMapping = describeCfirTree(collectCfirTreeElements())
            val partialMacroCfir = runProjectStructureReadAction {
                makeInt64MacroForPartialResolve.getOrBuildCfir(sourceModule.getResolutionFacade(project))
            }
            val macroReplacement = assertNotNull(snapshot.expressionForMacroSource(makeInt64MacroForPartialResolve))
            val cfirTreeAfterMapping = describeCfirTree(collectCfirTreeElements())
            assertTrue(
                partialMacroCfir is CfirLiteralExpression,
                "Partial body mapping must return MakeInt64's final literal instead of the construction carrier; " +
                    "actual=$partialMacroCfir, replacement=$macroReplacement, " +
                    "replacementSource=${macroReplacement.psi?.javaClass?.simpleName}:${macroReplacement.psi?.text}, " +
                    "treeBefore=$cfirTreeBeforeMapping, treeAfter=$cfirTreeAfterMapping",
            )
            assertSame(
                macroReplacement,
                partialMacroCfir,
                "Partial body resolution must retain the exact expression node published by the current macro snapshot.",
            )
            assertEquals("42", (partialMacroCfir as CfirLiteralExpression).value.toString())
            assertEquals(
                1,
                collectCfirTreeElements().count { it === macroReplacement },
                "The first partial body query must attach MakeInt64's replacement once; " +
                    "paths=${collectCfirTreePaths(macroReplacement)}",
            )
            val echoTokensReplacement = assertNotNull(snapshot.expressionForMacroSource(echoTokensMacroForPartialResolve))
            val partialEchoTokensCfir = runProjectStructureReadAction {
                echoTokensMacroForPartialResolve.getOrBuildCfir(sourceModule.getResolutionFacade(project))
            }
            assertSame(
                echoTokensReplacement,
                partialEchoTokensCfir,
                "Resolving a later expression macro in the same body must retain its own snapshot node without duplicating earlier expansions.",
            )
            val cfirTreeAfterBothMappings = collectCfirTreeElements()
            assertEquals(
                1,
                cfirTreeAfterBothMappings.count { it === macroReplacement },
                "MakeInt64's snapshot replacement must occur exactly once in the partially resolved function body.",
            )
            assertEquals(
                1,
                cfirTreeAfterBothMappings.count { it === echoTokensReplacement },
                "EchoTokens' snapshot replacement must occur exactly once in the partially resolved function body.",
            )

            val (falseSemanticDiagnostics, diagnosticsAtExpectedSites) = analyzeOffEdt {
                analyze(file) {
                    val falseDiagnostics = file.collectDiagnostics(CaDiagnosticCheckerFilter.ONLY_COMMON_CHECKERS)
                        .filter { diagnostic ->
                            diagnostic.factoryName in setOf(
                                "NOT_A_TYPE",
                                "AMBIGUOUS_CONSTRUCTOR_CALL",
                                "AMBIGUOUS_FUNCTION_CALL",
                                "CONFLICTING_OVERLOADS",
                            )
                        }
                        .map { diagnostic ->
                            val diagnosticPsi = (diagnostic as? CaDiagnosticWithPsi<*>)?.psi
                            Triple(
                                diagnostic.factoryName,
                                diagnosticPsi?.textRange,
                                "${diagnostic.factoryName}: ${diagnostic.defaultMessage} at '${diagnosticPsi?.text}'",
                            )
                        }
                        .toList()
                    falseDiagnostics.map { it.third } to diagnosticSiteRanges.map { (site, range) ->
                        site to falseDiagnostics.filter { (_, diagnosticRange, _) ->
                            diagnosticRange?.intersects(range) == true
                        }.map { it.third }
                    }
                }
            }
            assertTrue(
                falseSemanticDiagnostics.isEmpty(),
                "The user's macro declarations compiled with the official SDK must not report false type, " +
                    "ambiguity, or overload diagnostics; actual=$falseSemanticDiagnostics",
            )
            diagnosticsAtExpectedSites.forEach { (site, diagnostics) ->
                assertTrue(diagnostics.isEmpty(), "The '$site' PSI range must not own a false macro diagnostic: $diagnostics")
            }

            assertEquals(
                1,
                snapshot.callables(CallableId(FqName("untitled89"), Name.identifier("ideTarget"))).size,
                "The final macro semantic snapshot must contain exactly one physical ideTarget declaration.",
            )
            assertEquals(
                1,
                snapshot.classifiers(ClassId(FqName("untitled89"), Name.identifier("ContextMacroProbe"))).size,
                "Nested attribute macro expansion must not duplicate ContextMacroProbe in the semantic snapshot.",
            )
            assertEquals(
                1,
                snapshot.classifiers(ClassId(FqName("untitled89"), Name.identifier("AttributeMacroProbe"))).size,
                "AttributeConcat must preserve exactly one semantic AttributeMacroProbe declaration.",
            )
            assertTrue(
                Name.identifier("generatedApiValue") in snapshot.macroGeneratedCallableNames(FqName("untitled89")) &&
                    Name.identifier("generatedReferenceValue") in snapshot.macroGeneratedCallableNames(FqName("untitled89")),
                "The final snapshot must expose both generated top-level API declarations.",
            )
            val generatedApiCallable = snapshot.callables(
                CallableId(FqName("untitled89"), Name.identifier("generatedApiValue")),
            ).single()
            val generatedApiSourceRegistry = runProjectStructureReadAction {
                val declarationSource = assertNotNull(generatedApiCallable.source)
                val sessionRegistry = generatedApiCallable.moduleData.session.macroExpansionRegistry
                sessionRegistry to (sessionRegistry?.isGeneratedSource(declarationSource) == true)
            }
            assertSame(
                snapshot.registry,
                generatedApiSourceRegistry.first,
                "The generated declaration's CFIR session must own the same provenance registry as its published snapshot.",
            )
            assertTrue(
                generatedApiSourceRegistry.second,
                "The CFIR session provenance registry must recognize the generated declaration's exact source identity.",
            )
            val generatedApiDeclarationOrigin = runProjectStructureReadAction {
                assertNotNull(
                    generatedApiCallable
                        .source
                        ?.let(snapshot.registry::originSourceForGeneratedSource)
                        ?.psiOrNull,
                    "The generated API declaration must retain its originating macro invocation for navigation.",
                )
            }
            val generatedApiSurfaceIds = assertNotNull(
                snapshot.macroSurfaceIdsForDeclaration(generatedApiCallable),
                "The final semantic snapshot must publish identity-based macro provenance for generatedApiValue.",
            )
            assertEquals(
                1,
                generatedApiSurfaceIds.size,
                "A directly generated API declaration must have one unambiguous stable-splice surface owner.",
            )
            assertSame(
                generatedApiDeclarationOrigin,
                snapshot.registry.originSurfaceById[generatedApiSurfaceIds.single()]?.sourceRange?.source?.psiOrNull,
                "The identity provenance must resolve to the same source invocation used for navigation.",
            )
            val generatedApiDeclarationPsi = runProjectStructureReadAction {
                generatedApiCallable.psi as? CjNamedFunction
            }
            assertNotNull(
                generatedApiDeclarationPsi,
                "The generated API must retain its semantic declaration PSI independently of its navigation origin.",
            )
            val generatedApiDeclarationPresentation = analyzeOffEdt {
                analyze(generatedApiDeclarationPsi) {
                    val symbol = generatedApiDeclarationPsi.symbol
                    symbol.name.asString() to symbol.returnType.presentation
                }
            }
            assertEquals(
                "generatedApiValue" to "Int64",
                generatedApiDeclarationPresentation,
                "A macro-generated declaration PSI must resolve its own Analysis API symbol from the published CFIR snapshot.",
            )
            val generatedApiMacroInvocation = runProjectStructureReadAction {
                PsiTreeUtil.findChildrenOfType(file, CjMacroExpression::class.java)
                    .single { it.shortName?.asString() == "DeclareGeneratedApi" }
            }
            val macroInvocationIsLivePhysicalPsi = runProjectStructureReadAction {
                generatedApiMacroInvocation.isPhysical && generatedApiMacroInvocation.isValid &&
                    generatedApiDeclarationOrigin.navigationElement === generatedApiMacroInvocation
            }
            val generatedApiDeclarationNavigationElement = runProjectStructureReadAction {
                generatedApiDeclarationOrigin.navigationElement
            }
            assertSame(
                generatedApiMacroInvocation,
                generatedApiDeclarationNavigationElement,
                "The generated declaration provenance must independently identify the physical @DeclareGeneratedApi invocation.",
            )
            assertTrue(
                macroInvocationIsLivePhysicalPsi,
                "The macro source target must be live physical PSI in the user's configured source root.",
            )

            val (apiElements, contextElements, expressionMacroElements) = runProjectStructureReadAction {
                val references = PsiTreeUtil.findChildrenOfType(file, CjSimpleNameExpression::class.java)
                val calls = PsiTreeUtil.findChildrenOfType(file, CjCallExpression::class.java)
                val macroCalls = PsiTreeUtil.findChildrenOfType(file, CjMacroExpression::class.java)
                fun <T> exactlyOne(description: String, candidates: Collection<T>, predicate: (T) -> Boolean): T {
                    val matches = candidates.filter(predicate)
                    assertEquals(
                        "Expected exactly one $description; matches=${matches.map { (it as? PsiElement)?.text ?: it }}, " +
                            "available=${candidates.map { (it as? PsiElement)?.text ?: it }}",
                        1,
                        matches.size,
                    )
                    return matches.single()
                }
                Triple(
                    Pair(
                        exactlyOne("generatedApiValue reference", references) { it.referencedName == "generatedApiValue" },
                        exactlyOne("generatedApiValue call", calls) { it.text == "generatedApiValue()" },
                    ),
                    Triple(
                        exactlyOne("generatedReferenceValue call", calls) { it.text == "generatedReferenceValue()" },
                        exactlyOne("generatedCount reference", references) { it.referencedName == "generatedCount" },
                        exactlyOne("value.generatedCount call", calls) {
                            it.text == "generatedCount()" && it.parent?.text == "value.generatedCount()"
                        },
                    ),
                    Pair(
                        exactlyOne("@MakeInt64 call", macroCalls) { it.text == "@MakeInt64()" },
                        exactlyOne("@EchoTokens call", macroCalls) { it.text == "@EchoTokens(1 + 1)" },
                    ),
                )
            }
            val (generatedApiReference, generatedApiCall) = apiElements
            val (generatedReferenceCall, generatedCountReference, generatedCountCall) = contextElements
            val (makeInt64Macro, echoTokensMacro) = expressionMacroElements
            for (macroCall in listOf(makeInt64Macro, echoTokensMacro)) {
                val matchingReplacements = runProjectStructureReadAction {
                    snapshot.registry.appliedExpressionReplacements.filter { replacement ->
                        val targetPsi = replacement.carrier.psi ?: return@filter false
                        val product = (targetPsi.containingFile as? CjFile)?.compilationParsingResultOrNull()
                        val original = if (product == null) targetPsi else product.originalElementOrNull(targetPsi)
                        original === macroCall
                    }
                }
                val macroCallText = runProjectStructureReadAction {
                    macroCall.text
                }
                val replacementDescriptions = runProjectStructureReadAction {
                    Pair(
                        snapshot.registry.appliedExpressionReplacements
                            .map { "${it.carrier.psi?.text} -> ${it.replacement}" },
                        snapshot.expressionReplacementsForSource(file).keys.map { it.text },
                    )
                }
                assertEquals(
                    "Expected one stable-splice record for $macroCallText; " +
                        "registered=${replacementDescriptions.first}, " +
                        "snapshot=${replacementDescriptions.second}",
                    1,
                    matchingReplacements.size,
                )
                val recorded = matchingReplacements.single()
                assertSame(
                    snapshot.registry.originSurfaceById[recorded.surfaceId]?.replaceHandle?.carrier,
                    recorded.carrier,
                    "Stable splice 必须保留原 surface 的实际 CFIR carrier，而不是按文本选择另一项。",
                )
                val registeredReplacement = recorded.replacement
                assertSame(
                    registeredReplacement,
                    snapshot.expressionForMacroSource(macroCall),
                    "The physical $macroCallText call must map to the exact final expression recorded by stable splice.",
                )
            }
            val (apiResults, contextResults, expressionMacroTypes) = analyzeOffEdt {
                val apiName = analyze(generatedApiReference) {
                    (generatedApiReference.resolveToSymbol() as? CaNamedSymbol)?.name?.asString()
                }
                val apiReferenceTarget = analyze(generatedApiReference) {
                    generatedApiReference.mainReference.resolve()
                }
                val apiType = analyze(generatedApiCall) { generatedApiCall.expressionType?.presentation }
                val generatedReferenceType = analyze(generatedReferenceCall) {
                    generatedReferenceCall.expressionType?.presentation
                }
                val generatedCountName = analyze(generatedCountReference) {
                    (generatedCountReference.resolveToSymbol() as? CaNamedSymbol)?.name?.asString()
                }
                val generatedCountType = analyze(generatedCountCall) { generatedCountCall.expressionType?.presentation }
                val makeInt64Type = analyze(makeInt64Macro) { makeInt64Macro.expressionType?.presentation }
                val echoTokensType = analyze(echoTokensMacro) { echoTokensMacro.expressionType?.presentation }
                Triple(
                    Triple(apiName, apiType, apiReferenceTarget),
                    Triple(generatedReferenceType, generatedCountName, generatedCountType),
                    Pair(makeInt64Type, echoTokensType),
                )
            }
            val (generatedApiTargetName, generatedApiType, generatedApiReferenceTarget) = apiResults
            val (generatedReferenceType, generatedCountTargetName, generatedCountType) = contextResults
            val (makeInt64Type, echoTokensType) = expressionMacroTypes
            val macroOriginIsInAnalysisScope = analyzeOffEdt {
                analyze(generatedApiReference) {
                    analysisScope.contains(assertNotNull(generatedApiDeclarationNavigationElement.containingFile.virtualFile))
                }
            }
            assertTrue(
                macroOriginIsInAnalysisScope,
                "The physical macro invocation must be inside the reference's analysis scope.",
            )
            assertEquals("generatedApiValue", generatedApiTargetName)
            assertEquals("Int64", generatedApiType)
            val generatedCountReferenceTarget = analyzeOffEdt {
                analyze(generatedCountReference) {
                    generatedCountReference.mainReference.resolve()
                }
            }
            val contextOuterMacroInvocation = runProjectStructureReadAction {
                PsiTreeUtil.findChildrenOfType(file, CjMacroExpression::class.java)
                    .single { it.shortName?.asString() == "ContextOuter" }
            }
            assertSame(
                contextOuterMacroInvocation,
                generatedCountReferenceTarget,
                "The generatedCount reference must navigate to the @ContextOuter invocation that generated it.",
            )
            assertNotNull(
                generatedApiReferenceTarget,
                "Go to Declaration from generatedApiValue() must produce a PSI target; symbol resolution alone is insufficient.",
            )
            val generatedApiReferenceNavigationTarget = runProjectStructureReadAction {
                generatedApiReferenceTarget?.navigationElement
            }
            val generatedApiReferenceTargets = analyzeOffEdt {
                analyze(generatedApiReference) {
                    generatedApiReference.mainReference.multiResolve(false).mapNotNull { it.element }
                }
            }
            assertEquals(
                1,
                generatedApiReferenceTargets.size,
                "Go to Declaration must receive one target for the uniquely generated API, not an empty or duplicate target set.",
            )
            val (multiResolveNavigationTarget, multiResolveTargetIsLivePhysicalPsi) = runProjectStructureReadAction {
                val target = generatedApiReferenceTargets.single()
                target.navigationElement to (target.isPhysical && target.isValid)
            }
            assertSame(
                generatedApiDeclarationNavigationElement,
                generatedApiReferenceNavigationTarget,
                "Go to Declaration from generatedApiValue() must navigate to the source macro invocation that produced it.",
            )
            assertSame(
                generatedApiDeclarationNavigationElement,
                multiResolveNavigationTarget,
                "The IntelliJ multi-resolve target must preserve the macro-origin navigation element.",
            )
            assertTrue(
                multiResolveTargetIsLivePhysicalPsi,
                "The resolved Go to Declaration target must be valid physical PSI, not generated non-physical PSI.",
            )
            assertGotoDeclarationActionTargetsGeneratedMacroInvocation(
                file = file,
                reference = generatedApiReference,
                macroInvocation = generatedApiMacroInvocation,
            )
            val generatedApiDocumentation = assertNotNull(renderDocumentationAt(generatedApiCall))
            assertTrue(
                generatedApiDocumentation.html.contains("generatedApiValue") &&
                    generatedApiDocumentation.html.contains("Int64"),
                "Quick Documentation for generatedApiValue() must render its expanded CFIR signature; " +
                    "actual=$generatedApiDocumentation",
            )
            assertTrue(
                generatedApiDocumentation.hint.contains("generatedApiValue") &&
                    generatedApiDocumentation.hint.contains("Int64"),
                "Quick Documentation hint for generatedApiValue() must render its expanded CFIR signature; " +
                    "actual=${generatedApiDocumentation.hint}",
            )
            val generatedCountDocumentation = assertNotNull(renderDocumentationAt(generatedCountCall))
            assertTrue(
                generatedCountDocumentation.html.contains("generatedCount") &&
                    generatedCountDocumentation.html.contains("Int64") &&
                    generatedCountDocumentation.html.contains("ContextMacroProbe"),
                "Quick Documentation for value.generatedCount() must render its inferred expanded CFIR signature " +
                    "and containing declaration; " +
                    "actual=$generatedCountDocumentation",
            )
            assertTrue(
                generatedCountDocumentation.hint.contains("generatedCount") &&
                    generatedCountDocumentation.hint.contains("Int64") &&
                    generatedCountDocumentation.hint.contains("ContextMacroProbe"),
                "Quick Documentation hint for value.generatedCount() must render its inferred expanded CFIR signature " +
                    "and containing declaration; " +
                    "actual=${generatedCountDocumentation.hint}",
            )
            assertEquals("Int64", generatedReferenceType)
            assertEquals("generatedCount", generatedCountTargetName)
            assertEquals("Int64", generatedCountType)
            assertEquals("Int64", makeInt64Type)
            assertEquals("Int64", echoTokensType)

            val hostDocument = assertNotNull(PsiDocumentManager.getInstance(project).getDocument(file))
            val previousMacroSnapshot = snapshot
            val originalHostText = runProjectStructureReadAction { file.text }
            val oldMacroCall = "@MakeInt64()"
            val newMacroCall = "@EchoTokens(9)"
            val macroCallStart = originalHostText.indexOf(oldMacroCall)
            assertTrue(macroCallStart >= 0, "The test must locate the expression macro call inside the function body.")
            runOnEdt {
                WriteCommandAction.runWriteCommandAction(project) {
                    hostDocument.replaceString(macroCallStart, macroCallStart + oldMacroCall.length, newMacroCall)
                    PsiDocumentManager.getInstance(project).commitDocument(hostDocument)
                }
            }
            awaitSessionInvalidation(
                session,
                "Editing an expression macro invocation inside a function body must invalidate the module semantic snapshot.",
            )
            val rebuiltSession = runProjectStructureReadAction {
                LLCfirSessionCache.getInstance(project).getSession(sourceModule) as LLCfirResolvableModuleSession
            }
            assertNotSame(session, rebuiltSession, "An in-block macro input change must create a new semantic session.")
            val rebuiltSnapshot = awaitMacroSemanticSnapshot(rebuiltSession, timeoutSeconds = 90)
            assertNotSame(previousMacroSnapshot, rebuiltSnapshot, "The edited expression macro must publish a fresh snapshot.")
            assertTrue(
                rebuiltSnapshot.registry.originSurfaceById.values.any {
                    it.qualifiedName?.shortName()?.asString() == "EchoTokens"
                },
                "The rebuilt snapshot must contain the replacement expression macro surface.",
            )

            val rebuiltHostText = runProjectStructureReadAction { file.text }
            val whitespaceEditOffset = rebuiltHostText.indexOf("@EchoTokens(9)")
            assertTrue(whitespaceEditOffset >= 0, "The edited expression macro call must still be present before the whitespace test.")
            runOnEdt {
                WriteCommandAction.runWriteCommandAction(project) {
                    hostDocument.insertString(whitespaceEditOffset, " ")
                    PsiDocumentManager.getInstance(project).commitDocument(hostDocument)
                }
            }
            awaitSessionInvalidation(
                rebuiltSession,
                "Whitespace changes must invalidate snapshot-backed CFIR source ranges and PSI mappings.",
            )
            val whitespaceRebuiltSession = runProjectStructureReadAction {
                LLCfirSessionCache.getInstance(project).getSession(sourceModule) as LLCfirResolvableModuleSession
            }
            assertNotSame(rebuiltSession, whitespaceRebuiltSession, "Whitespace edits must retire the previous snapshot session.")
            val whitespaceRebuiltSnapshot = awaitMacroSemanticSnapshot(whitespaceRebuiltSession, timeoutSeconds = 90)
            assertNotSame(
                rebuiltSnapshot,
                whitespaceRebuiltSnapshot,
                "Whitespace edits must publish a new snapshot instead of retaining stale macro source mappings.",
            )
            val whitespaceUpdatedMacroCall = runProjectStructureReadAction {
                val currentMacroCall = PsiTreeUtil.findChildrenOfType(file, CjMacroExpression::class.java)
                    .single { it.text == newMacroCall }
                val matchingSurfaces = whitespaceRebuiltSnapshot.registry.originSurfaceById.values.filter { surface ->
                    surface.qualifiedName?.shortName()?.asString() == "EchoTokens" &&
                        surface.sourceRange?.source?.psiOrNull?.navigationElement === currentMacroCall
                }
                assertEquals(
                    1,
                    matchingSurfaces.size,
                    "The rebuilt registry must map exactly one EchoTokens surface to the edited macro PSI.",
                )
                val currentSurfaceRange = assertNotNull(matchingSurfaces.single().sourceRange)
                val currentSourcePsi = assertNotNull(currentSurfaceRange.source?.psiOrNull?.navigationElement)
                assertSame(file, currentSourcePsi.containingFile)
                assertSame(currentMacroCall, currentSourcePsi)
                assertEquals(currentMacroCall.textRange.startOffset, currentSurfaceRange.startOffset)
                assertEquals(currentMacroCall.textRange.endOffset, currentSurfaceRange.endOffset)
                assertEquals(whitespaceEditOffset + 1, currentMacroCall.textRange.startOffset)
                currentMacroCall
            }
            val macroTypeAfterWhitespaceEdit = analyzeOffEdt {
                analyze(whitespaceUpdatedMacroCall) { whitespaceUpdatedMacroCall.expressionType?.presentation }
            }
            assertTrue(
                macroTypeAfterWhitespaceEdit == "Int64",
                "After a whitespace edit, the current macro PSI must still resolve and infer its expression type; " +
                    "actual=$macroTypeAfterWhitespaceEdit",
            )
        } finally {
            ApplicationManager.getApplication().invokeAndWait {
                sdkConfig.setProjectSdkId(originalProjectSdkId)
            }
            if (existingSdk == null) externalSdk?.let { registry.unregisterSdk(it.id) }
        }
    }

    /** 验证真实 SDK 宏从产品 PSI 提取进入单层/递归预览、来源着色与逐层下钻。 */
    fun testRealNestedMacroArtifactFeedsExpansionPreviewAndContributionDrilldown() = runBlocking<Unit> {
        val sdkHome = System.getenv("CANGJIE_HOME")?.let(Path::of)
        val compilerName = if (System.getProperty("os.name").startsWith("Windows")) "cjc.exe" else "cjc"
        val macroServerName = if (System.getProperty("os.name").startsWith("Windows")) "LSPMacroServer.exe" else "LSPMacroServer"
        assumeTrue(
            "Set CANGJIE_HOME to run the real macro expansion preview integration test",
            sdkHome != null &&
                Files.isRegularFile(sdkHome.resolve("bin").resolve(compilerName)) &&
                Files.isRegularFile(sdkHome.resolve("tools/bin").resolve(macroServerName)),
        )

        val registry = CjSdkRegistry.getInstance()
        val existingSdk = registry.getSdkByPath(requireNotNull(sdkHome))
        val externalSdk = existingSdk ?: registry.registerSdkPath(requireNotNull(sdkHome))
        if (externalSdk?.isValid != true) {
            if (existingSdk == null) externalSdk?.let { registry.unregisterSdk(it.id) }
            assumeTrue("The configured CangJie SDK is not valid", false)
        }
        val realSdk = requireNotNull(externalSdk)
        val sdkConfig = CjProjectSdkConfig.getInstance(project)
        val expansionSettings = MacroExpansionSettings.getInstance(project)
        val previousEngineId = expansionSettings.preferredEngineId
        val disableProjectRefreshProperty = "cangjie.disable.project.refresh.on.creation"
        val previousDisableProjectRefresh = System.getProperty(disableProjectRefreshProperty)
        System.setProperty(disableProjectRefreshProperty, "true")
        var panel: MacroExpansionPanel? = null
        try {
            ApplicationManager.getApplication().invokeAndWait {
                sdkConfig.setProjectSdkId(realSdk.id)
            }
            expansionSettings.preferredEngineId = LspMacroServerEngine.id

            val module = runOnEdt {
                createModuleInTmpDir(
                    "macro-expansion-preview",
                ) {
                    listOf(
                        FileWithText(
                            "Host.cj",
                            """
                            package sample
                            import macros.EmitNested

                            public func host() { @EmitNested() }
                            """.trimIndent(),
                        ),
                    )
                }
            }
            val projectRoot = Path.of(ModuleRootManager.getInstance(module).contentRoots.single().path)
            val macroSourceRoot = projectRoot.resolve("macro-src")
            val outputDirectory = projectRoot.resolve("target")
            Files.createDirectories(macroSourceRoot)
            Files.createDirectories(outputDirectory)
            Files.writeString(
                projectRoot.resolve("cjpm.toml"),
                """
                [package]
                cjc-version = "1.0.0"
                name = "macro_expansion_preview"
                version = "1.0.0"
                output-type = "executable"
                """.trimIndent(),
            )
            Files.writeString(
                macroSourceRoot.resolve("Macros.cj"),
                """
                macro package macros

                import std.ast.*

                public macro EmitNested(input: Tokens): Tokens {
                    quote(@EmitDeepExpansionStageTwo())
                }

                public macro EmitDeepExpansionStageTwo(input: Tokens): Tokens {
                    quote(@EmitDeepExpansionStageThree())
                }

                public macro EmitDeepExpansionStageThree(input: Tokens): Tokens {
                    quote(@EmitDeepExpansionStageFour())
                }

                public macro EmitDeepExpansionStageFour(input: Tokens): Tokens {
                    quote(@EmitDeepExpansionStageFive())
                }

                public macro EmitDeepExpansionStageFive(input: Tokens): Tokens {
                    quote(@EmitDeepExpansionStageSix())
                }

                public macro EmitDeepExpansionStageSix(input: Tokens): Tokens {
                    quote(@EmitDeepExpansionStageSeven())
                }

                public macro EmitDeepExpansionStageSeven(input: Tokens): Tokens {
                    quote(@EmitMarker())
                }

                public macro EmitMarker(input: Tokens): Tokens {
                    quote(42)
                }
                """.trimIndent(),
            )
            runOnEdt { module.addSourceContentRoot(macroSourceRoot) }

            val rootVirtualFile = requireNotNull(
                VirtualFileManager.getInstance().findFileByNioPath(projectRoot),
            )
            rootVirtualFile.refresh(false, true)
            val projectsService = CjProjectsService.getInstance(project)
            projectsService.discoverProject(rootVirtualFile)
            awaitCjpmProject(projectsService, projectRoot)

            val compiler = ProcessBuilder(
                realSdk.getExecutable("cjc").toString(),
                "-p",
                macroSourceRoot.toString(),
                "--compile-macro",
                "-o",
                outputDirectory.toString(),
            ).apply {
                directory(outputDirectory.toFile())
                redirectErrorStream(true)
                environment().putAll(realSdk.getEnvironment())
            }.start()
            val compilerOutput = compiler.inputStream.bufferedReader().use { it.readText() }
            assertTrue(compiler.waitFor(60, TimeUnit.SECONDS), "cjc timed out: $compilerOutput")
            assertEquals(0, compiler.exitValue(), "cjc failed to compile the nested macro package: $compilerOutput")
            val macroLibrary = outputDirectory.resolve("lib-macro_macros.${realSdk.macroLibExtension}")
            assertTrue(Files.isRegularFile(macroLibrary), "cjc did not produce $macroLibrary")

            val hostFile = runProjectStructureReadAction { sourceFile(module) }
            val macroCall = runProjectStructureReadAction {
                val macroExpressions = PsiTreeUtil.findChildrenOfType(hostFile, CjMacroExpression::class.java)
                macroExpressions.singleOrNull { it.text == "@EmitNested()" }
                    ?: error(
                        "The product PSI must expose @EmitNested() as a macro expression; " +
                            "file=${hostFile.text}, parsedMacros=${macroExpressions.map { it.text }}",
                    )
            }
            val service = MacroExpansionService.getInstance(project)
            val expansionOptions = MacroExpansionOptions(
                recursive = false,
                useCache = false,
                timeoutMs = 60_000,
                autoCompileMacros = false,
            )
            val singleLayer = service.expandAllMacrosInFile(hostFile.virtualFile, expansionOptions)
                .singleOrFail("Single-layer PSI expansion failed")
            assertTrue(singleLayer.expandedText.contains("@EmitDeepExpansionStageTwo()"))

            val recursive = service.expandAllMacrosInFile(
                hostFile.virtualFile,
                expansionOptions.copy(recursive = true),
            ).singleOrFail("Recursive PSI expansion failed")
            assertFalse(recursive.expandedText.contains("@EmitDeepExpansionStageTwo()"))
            assertTrue(recursive.expandedText.contains("42"))
            assertEquals(
                "LSPMacroServer",
                (recursive.source as? MacroExpansionSource.Engine)?.engine?.displayName,
            )

            panel = runOnEdt { MacroExpansionPanel(project, recursive, sourceContext = macroCall) }
            runOnEdt {
                MacroExpansionPanelLayoutAssertions.layoutAtPreferredSize(panel!!)
                assertNotNull(findContributionLegend(panel!!, "EmitNested", 1))
                listOf(
                    "EmitDeepExpansionStageTwo",
                    "EmitDeepExpansionStageThree",
                    "EmitDeepExpansionStageFour",
                    // 五层 fixture 的信息仅192px，小于200px视口；八层真实宏输入才要求实际滚动。
                    "EmitDeepExpansionStageFive",
                    "EmitDeepExpansionStageSix",
                    "EmitDeepExpansionStageSeven",
                    "EmitMarker",
                )
                    .forEachIndexed { index, macroName ->
                        assertNotNull(findContributionLegend(panel!!, macroName, index + 2))
                    }
                MacroExpansionPanelLayoutAssertions.assertScrollableContentRemainsReachable(panel!!)
                val editor = EditorFactory.getInstance().allEditors
                    .filterIsInstance<EditorEx>()
                    .single { it.isViewer && it.document.text == recursive.expandedText }
                val markerStart = recursive.expandedText.indexOf("42")
                assertTrue(markerStart >= 0)
                val contributionHighlights = editor.markupModel.allHighlighters
                    .filter { it.textAttributes?.backgroundColor != null }
                    .map { it.startOffset to it.endOffset }
                    .toSet()
                assertTrue(
                    contributionHighlights.contains(0 to recursive.expandedText.length),
                    "The editor must color the outer macro's generated range.",
                )
                assertTrue(
                    contributionHighlights.contains(markerStart to markerStart + 2),
                    "The editor must color the nested macro's generated range.",
                )

                listOf(
                    "EmitDeepExpansionStageTwo",
                    "EmitDeepExpansionStageThree",
                    "EmitDeepExpansionStageFour",
                    "EmitDeepExpansionStageFive",
                    "EmitDeepExpansionStageSix",
                    "EmitDeepExpansionStageSeven",
                    "EmitMarker",
                )
                    .forEach { macroName ->
                        val drilldownButton = assertNotNull(
                            findNestedContributionButton(panel!!, macroName, 1),
                            "递归来源路径必须能下钻到 $macroName。",
                        )
                        drilldownButton.doClick()
                        MacroExpansionPanelLayoutAssertions.assertNarrowLayoutAndScrollReachability(panel!!)
                    }
                assertEquals("42", editor.document.text.trim())
                assertTrue(findButton(panel!!, "EmitNested")?.isEnabled == true)
                MacroExpansionPanelLayoutAssertions.assertScrollableContentRemainsReachable(panel!!)
            }
        } finally {
            panel?.let { runOnEdt { it.dispose() } }
            expansionSettings.preferredEngineId = previousEngineId
            if (previousDisableProjectRefresh == null) {
                System.clearProperty(disableProjectRefreshProperty)
            } else {
                System.setProperty(disableProjectRefreshProperty, previousDisableProjectRefresh)
            }
            if (existingSdk == null) {
                externalSdk?.let { registry.unregisterSdk(it.id) }
            }
        }
    }

    private fun Module.toCaSourceModule(): CaSourceModule {
        val provider = CangJieProjectStructureProvider.getInstance(project) as CangJieIdeProjectStructureProvider
        return assertNotNull(
            runProjectStructureReadAction {
                provider.getCaSourceModule(this, CaSourceModuleKind.PRODUCTION)
            },
            "测试 IntelliJ 模块必须映射为仓颉生产 source module。",
        )
    }

    /**
     * 这个用例直接注入确定性 executor 验证 stable splice；自动配置器的产品生命周期由相邻用例单独覆盖。
     *
     * 触发点属于 analysis 框架；宿主侧只注册环境，因此这里反注册环境即可关闭自动构造。
     */
    private fun unregisterProductionMacroSessionEnvironment() {
        val environment = org.cangnova.cangjie.analysis.macro.expansion.MacroSemanticExpansionEnvironment
            .getInstance(project)
            ?: error("产品插件应注册宏语义展开环境。")
        val extensionPoint = project.extensionArea.getExtensionPoint(
            org.cangnova.cangjie.analysis.macro.expansion.MacroSemanticExpansionEnvironment.extensionPointName,
        )
        val registered = extensionPoint.extensionList.single { it === environment }
        extensionPoint.unregisterExtension(registered)
    }

    private fun <T> analyzeOffEdt(action: () -> T): T =
        com.intellij.openapi.application.ApplicationManager.getApplication()
            .executeOnPooledThread<T> {
                runProjectStructureReadAction(action)
            }
            .get()

    private data class RenderedQuickDocumentation(
        val html: String,
        val hint: String,
    )

    /** 通过真实编辑器 caret 和平台注册的 documentation providers 请求 Quick Documentation。 */
    private fun renderDocumentationAt(call: CjCallExpression): RenderedQuickDocumentation? {
        val editorContext = runProjectStructureReadAction {
            val calleeReference = call.referenceExpression
                ?: (call.calleeExpression as? CjQualifiedExpression)?.selectorExpression as? CjSimpleNameExpression
                ?: return@runProjectStructureReadAction null
            val file = call.containingFile
            val document = PsiDocumentManager.getInstance(project).getDocument(file)
                ?: return@runProjectStructureReadAction null
            Triple(file, document, calleeReference.textRange.startOffset + calleeReference.textLength / 2)
        } ?: return null
        val (file, document, offset) = editorContext
        val editor = runOnEdt {
            EditorFactory.getInstance().createEditor(document, project).also {
                it.caretModel.moveToOffset(offset)
            }
        }

        return try {
            ApplicationManager.getApplication().executeOnPooledThread<RenderedQuickDocumentation?> {
                project.runReadActionInSmartMode {
                    val targets = IdeDocumentationTargetProvider.getInstance(project)
                        .documentationTargets(editor, file, offset)
                    val target = targets.firstOrNull()
                        ?: error("No IDE documentation target at caret offset $offset")
                    val html = computeDocumentationBlocking(target.createPointer())?.html
                    val hint = target.computeDocumentationHint()
                    check(html != null && hint != null) {
                        "IDE documentation target returned no documentation for caret offset $offset; " +
                            "target=${target.javaClass.name}, presentation=${target.computePresentation().presentableText}, " +
                            "hint=$hint, html=$html, candidateTargets=${targets.map { candidate ->
                                "${candidate.javaClass.name}:${candidate.computePresentation().presentableText}"
                            }}"
                    }
                    RenderedQuickDocumentation(html, hint)
                }
            }.get()
        } finally {
            runOnEdt { EditorFactory.getInstance().releaseEditor(editor) }
        }
    }

    private fun <T : Any> runOnEdt(action: () -> T): T {
        val application = ApplicationManager.getApplication()
        if (application.isDispatchThread) return action()

        val result = AtomicReference<T>()
        application.invokeAndWait { result.set(action()) }
        return result.get()
    }

    /** EDT 等待后台构造时仍派发写入屏障，保持真实 session 发布与取消协议。 */
    private fun awaitConstructionSignal(signal: CountDownLatch, description: String): Boolean {
        if (ApplicationManager.getApplication().isDispatchThread) {
            PlatformTestUtil.waitWithEventsDispatching(
                { "Waiting for $description" },
                { signal.count == 0L },
                60,
            )
            return signal.count == 0L
        }
        return signal.await(60, TimeUnit.SECONDS)
    }

    private fun awaitMacroSemanticSnapshot(
        session: LLCfirResolvableModuleSession,
        timeoutSeconds: Long = 20,
    ): LLCfirMacroSemanticSnapshot {
        if (ApplicationManager.getApplication().isDispatchThread) {
            PlatformTestUtil.waitWithEventsDispatching(
                { "Waiting for macro semantic snapshot publication for ${session.caModule.moduleDescription}" },
                { session.macroSemanticSnapshot != null },
                timeoutSeconds.toInt(),
            )
        } else {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds)
            while (session.macroSemanticSnapshot == null && System.nanoTime() < deadline) {
                Thread.sleep(10)
            }
        }
        return assertNotNull(
            session.macroSemanticSnapshot,
            "已注册的 LL session 配置器应在后台发布完整宏语义快照；sessionValid=${session.isValid}",
        )
    }

    /**
     * 等待该模块所有在途宏构造结束，然后断言没有发布快照。
     *
     * 用服务级 `awaitIdle` 而不是固定 sleep：无宏模块会走 PSI 预扫描短路，
     * 任务结束时间取决于文件数量与索引状态。
     */
    private fun awaitNoMacroSemanticSnapshot(session: LLCfirResolvableModuleSession) {
        val module = session.caModule as? CaSourceModule
            ?: error("宏语义快照只在源码模块上构造")
        awaitMacroConstructionIdle(module)
    }

    /** 等待服务真正空闲时不能占住它的 EDT 发布线程。 */
    private fun awaitMacroConstructionIdle(module: CaSourceModule) {
        val completion = ApplicationManager.getApplication().executeOnPooledThread(Callable {
            MacroSemanticExpansionService.getInstance(project).awaitIdle(module)
        })
        PlatformTestUtil.waitForFuture(completion, TimeUnit.SECONDS.toMillis(30))
    }

    private fun awaitSessionInvalidation(
        session: LLCfirResolvableModuleSession,
        message: String,
    ) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (session.isValid && System.nanoTime() < deadline) Thread.sleep(10)
        assertFalse(session.isValid, message)
    }

    private fun sourceFile(module: Module, fileName: String = "Host.cj"): CjFile {
        val matchingSourceFiles = ModuleRootManager.getInstance(module).contentEntries
            .flatMap { contentEntry ->
                contentEntry.file?.let { contentRoot ->
                    listOfNotNull(
                        contentRoot.findFileByRelativePath(fileName),
                        contentRoot.findFileByRelativePath("src/$fileName"),
                    ).distinct()
                }.orEmpty()
            }
        assertEquals(
            1,
            matchingSourceFiles.size,
            "Expected exactly one content-root file named $fileName or src/$fileName in module ${module.name}.",
        )
        val virtualFile = matchingSourceFiles.single()
        return assertNotNull(PsiManager.getInstance(project).findFile(virtualFile) as? CjFile)
    }

    private fun awaitCjpmProject(projectsService: CjProjectsService, expectedRoot: Path) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (System.nanoTime() < deadline) {
            val current = projectsService.cjProject
            if (current.isValid && Path.of(current.rootDir.path).toAbsolutePath().normalize() ==
                expectedRoot.toAbsolutePath().normalize()
            ) {
                return
            }
            Thread.sleep(10)
        }
        val current = projectsService.cjProject
        error(
            "CJPM project model was not discovered: " +
                "expectedRoot=$expectedRoot, actualRoot=${current.rootDir.path}, valid=${current.isValid}",
        )
    }

    private fun CjResult<List<MacroExpansionResult>, MacroExpansionError>.singleOrFail(
        action: String,
    ): MacroExpansionResult = when (this) {
        is CjResult.Ok -> ok.single()
        is CjResult.Err -> error("$action: $err")
    }

    private fun findContributionLegend(component: Component, macroName: String, layer: Int): JLabel? {
        val expected = org.cangnova.cangjie.macro.messages.CangJieMacroBundle.message(
            "macro.expansion.panel.contribution",
            macroName,
            layer,
        )
        if (component is JLabel && component.text == expected) return component
        if (component !is Container) return null
        return component.components.firstNotNullOfOrNull { child ->
            findContributionLegend(child, macroName, layer)
        }
    }

    private fun findNestedContributionButton(component: Component, macroName: String, index: Int): JButton? {
        // 原型（macro expansion preview）将下钻入口显示为「→ 进入 宏名」，完整标识在 tooltip 中。
        val expectedText = org.cangnova.cangjie.macro.messages.CangJieMacroBundle.message(
            "macro.expansion.panel.contribution.drilldown.enter",
            macroName,
        )
        val expectedTooltip = org.cangnova.cangjie.macro.messages.CangJieMacroBundle.message(
            "macro.expansion.panel.contribution.drilldown.item",
            macroName,
            index,
        )
        if (component is JButton && (component.text == expectedText || component.toolTipText == expectedTooltip)) {
            return component
        }
        if (component !is Container) return null
        return component.components.firstNotNullOfOrNull { child ->
            findNestedContributionButton(child, macroName, index)
        }
    }

    private fun findButton(component: Component, text: String): JButton? {
        if (component is JButton && component.text == text) return component
        if (component !is Container) return null
        return component.components.firstNotNullOfOrNull { child -> findButton(child, text) }
    }

    private fun assertGeneratedStructureNode(file: CjFile, navigationElement: com.intellij.psi.PsiElement) {
        val factory = assertNotNull(LanguageStructureViewBuilder.INSTANCE.forLanguage(file.language))
        val builder = assertNotNull(factory.getStructureViewBuilder(file)) as TreeBasedStructureViewBuilder
        val document = assertNotNull(PsiDocumentManager.getInstance(project).getDocument(file))
        val editor = EditorFactory.getInstance().createEditor(document, project)
        try {
            val model = builder.createStructureViewModel(editor)
            try {
                val root = model.root as StructureViewTreeElement
                val generated = root.children
                    .filterIsInstance<StructureViewTreeElement>()
                    .single { it.presentation.presentableText == "generated" }
                assertEquals("由宏生成", generated.presentation.locationString)
                assertTrue(generated.canNavigate())
                generated.navigate(false)

                val selectedEditor = com.intellij.openapi.fileEditor.FileEditorManager.getInstance(project).selectedTextEditor
                assertNotNull(selectedEditor, "结构视图导航应打开宏来源文件。")
                assertSame(file, PsiDocumentManager.getInstance(project).getPsiFile(selectedEditor.document))
                assertEquals(navigationElement.textOffset, selectedEditor.caretModel.offset)
            } finally {
                model.dispose()
            }
        } finally {
            EditorFactory.getInstance().releaseEditor(editor)
        }
    }

    /**
     * 从真实编辑器 caret 执行 IntelliJ 的 Go to Declaration action，验证平台最终消费的引用与导航目标。
     */
    private fun assertGotoDeclarationActionTargetsGeneratedMacroInvocation(
        file: CjFile,
        reference: CjSimpleNameExpression,
        macroInvocation: PsiElement,
    ) {
        val (sourceVirtualFile, caretOffset, macroInvocationRange) = runProjectStructureReadAction {
            Triple(
                assertNotNull(file.virtualFile),
                reference.textRange.startOffset + reference.textLength / 2,
                macroInvocation.textRange,
            )
        }
        val (caretReference, initialCaretOffset, finalCaretOffset) = runOnEdt {
            val fileEditorManager = FileEditorManager.getInstance(project)
            val editor = assertNotNull(
                fileEditorManager.openTextEditor(OpenFileDescriptor(project, sourceVirtualFile, caretOffset), true),
                "The generatedApiValue source file must open in an editor before invoking Go to Declaration.",
            )
            try {
                editor.caretModel.moveToOffset(caretOffset)

                val caretReference = runProjectStructureReadAction {
                    assertNotNull(
                        file.findReferenceAt(editor.caretModel.offset),
                        "The actual editor caret over generatedApiValue must expose the PSI reference used by navigation.",
                    )
                }
                assertSame(reference, caretReference.element)
                val initialCaretOffset = editor.caretModel.offset
                assertFalse(
                    macroInvocationRange.contains(initialCaretOffset),
                    "The generatedApiValue reference caret must start outside the producing macro invocation.",
                )

                EditorTestUtil.executeAction(editor, IdeActions.ACTION_GOTO_DECLARATION, true)

                // 平台导航动作在后台解析后派发编辑器跳转，必须等待真实动作完成。
                PlatformTestUtil.waitWithEventsDispatching(
                    "等待 Go to Declaration 跳转到宏来源",
                    {
                        fileEditorManager.selectedTextEditor?.let { selected ->
                            selected.virtualFile == sourceVirtualFile &&
                                macroInvocationRange.contains(selected.caretModel.offset)
                        } == true
                    },
                    30,
                )

                val selectedEditor = assertNotNull(
                    (fileEditorManager as FileEditorManagerEx).selectedTextEditor,
                    "Go to Declaration must leave an active editor after resolving generatedApiValue.",
                )
                assertSame(sourceVirtualFile, selectedEditor.virtualFile)
                assertTrue(
                    macroInvocationRange.contains(selectedEditor.caretModel.offset),
                    "Go to Declaration must move the editor caret into the physical @DeclareGeneratedApi invocation; " +
                        "caret=${selectedEditor.caretModel.offset}, invocation=$macroInvocationRange",
                )
                Triple(caretReference, initialCaretOffset, selectedEditor.caretModel.offset)
            } finally {
                fileEditorManager.closeFile(sourceVirtualFile)
            }
        }
        assertFalse(macroInvocationRange.contains(initialCaretOffset))
        assertTrue(macroInvocationRange.contains(finalCaretOffset))
        val resolvedNavigationElement = analyzeOffEdt {
            analyze(reference) { caretReference.resolve()?.navigationElement }
        }
        assertSame(
            macroInvocation,
            resolvedNavigationElement,
            "After the real Go to Declaration action, the caret reference must resolve to the producing macro invocation.",
        )
    }

    private fun assertGeneratedReferenceSearch(
        file: CjFile,
        navigationElement: com.intellij.psi.PsiElement,
        targetName: String,
    ) {
        val target = PsiTreeUtil.findChildrenOfType(file, CjNamedFunction::class.java).single { it.name == targetName }
        val references = mutableListOf<PsiReference>()
        val parameters = ReferencesSearch.SearchParameters(
            target,
            GlobalSearchScope.projectScope(project),
            false,
            SearchRequestCollector(SearchSession(target)),
        )
        analyzeOffEdt {
            CangJieReferencesSearchExecutor().execute(parameters, Processor { reference ->
                references += reference
                true
            })
        }

        val generatedUsages = references.filter { it.element === navigationElement }
        assertEquals(
            1,
            generatedUsages.size,
            "真实 LL source-module 宏快照中的 $targetName 引用应映射到宏调用点。",
        )
        assertTrue(generatedUsages.single().isReferenceTo(target), "映射后的 usage 仍须解析到真实 $targetName 声明。")
        assertSame(target, generatedUsages.single().resolve(), "映射后的 usage 应保留最终 CFIR 解析出的 $targetName PSI。")
    }

    private class DeterministicMacroExecutor(
        private val generatedText: String,
        private val generatedTextByMacroName: Map<String, String> = emptyMap(),
    ) : MacroExecutor {
        val calls = mutableListOf<MacroCallInfo>()

        override fun loadLibraries(libPaths: List<String>): MacroLibraryLoadResult =
            MacroLibraryLoadResult.Success(libPaths.toList())

        override fun execute(calls: List<MacroCallInfo>): List<ExecutorMacroExpansionResult> {
            this.calls += calls
            return calls.map { call ->
                val expandedText = generatedTextByMacroName[call.idName] ?: generatedText
                val tokens = MacroPayloadTokenizer.tokenize(expandedText).mapNotNull { token ->
                    MacroTokenKind.fromLexerToken(token.kindName, token.text)?.let { encoded ->
                        TokenInfo(encoded.kind, encoded.value)
                    }
                }
                ExecutorMacroExpansionResult.Success(
                    tokens = tokens,
                    expandedText = expandedText,
                )
            }
        }

        override fun reset() = Unit

        override fun isAvailable(): Boolean = true

        override fun close() = Unit
    }

    private object IntelliJTestMacroConstructionReadAccess : MacroConstructionReadAccess {
        override fun <T> compute(action: () -> T): T =
            com.intellij.openapi.application.ReadAction.compute<T, RuntimeException> { action() }
    }
}
