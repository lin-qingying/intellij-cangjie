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

import com.intellij.ide.structureView.StructureViewTreeElement
import com.intellij.ide.structureView.TreeBasedStructureViewBuilder
import com.intellij.lang.LanguageStructureViewBuilder
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.module.Module
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiReference
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.SearchRequestCollector
import com.intellij.psi.search.SearchSession
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.util.Processor
import org.cangnova.cangjie.analysis.api.analyze
import org.cangnova.cangjie.analysis.api.components.CaDiagnosticCheckerFilter
import org.cangnova.cangjie.analysis.api.diagnostics.CaDiagnosticWithPsi
import org.cangnova.cangjie.analysis.api.projectStructure.CaSourceModule
import org.cangnova.cangjie.analysis.api.platform.projectStructure.CangJieProjectStructureProvider
import org.cangnova.cangjie.analysis.low.level.api.cfir.sessions.LLCfirResolvableModuleSession
import org.cangnova.cangjie.analysis.low.level.api.cfir.sessions.LLCfirSessionCache
import org.cangnova.cangjie.analysis.low.level.api.cfir.sessions.LLCfirSessionInvalidationService
import org.cangnova.cangjie.analysis.low.level.api.cfir.sessions.LLCfirSessionConfigurator
import org.cangnova.cangjie.analysis.low.level.api.cfir.sessions.buildPreMacroRawBuildResultForModule
import org.cangnova.cangjie.analysis.low.level.api.cfir.macro.LLCfirMacroSemanticSnapshot
import org.cangnova.cangjie.analysis.api.symbols.markers.CaNamedSymbol
import org.cangnova.cangjie.cfir.resolve.providers.macro.MacroConstructionResult
import org.cangnova.cangjie.cfir.resolve.providers.macro.MacroConstructionService
import org.cangnova.cangjie.cfir.resolve.providers.macro.MacroDemandClassification
import org.cangnova.cangjie.cfir.resolve.providers.macro.bindMacroImports
import org.cangnova.cangjie.cfir.resolve.providers.macro.buildMacroSymbolIndex
import org.cangnova.cangjie.config.CompilerConfiguration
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
import org.cangnova.cangjie.macro.MacroCallInfo
import org.cangnova.cangjie.macro.MacroExecutor
import org.cangnova.cangjie.macro.MacroExpansionResult as ExecutorMacroExpansionResult
import org.cangnova.cangjie.macro.MacroLibraryLoadResult
import org.cangnova.cangjie.macro.TokenInfo
import org.cangnova.cangjie.macro.server.LspMacroServerEngine
import org.cangnova.cangjie.macro.service.MacroExpansionOptions
import org.cangnova.cangjie.macro.service.MacroExpansionError
import org.cangnova.cangjie.macro.service.MacroExpansionResult
import org.cangnova.cangjie.macro.service.MacroExpansionService
import org.cangnova.cangjie.macro.service.MacroExpansionSource
import org.cangnova.cangjie.macro.service.MacroExpansionSettings
import org.cangnova.cangjie.macro.ui.MacroExpansionPanel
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
import org.cangnova.cangjie.psi.CjCallExpression
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjMacroExpression
import org.cangnova.cangjie.psi.CjNamedFunction
import org.cangnova.cangjie.psi.CjSimpleNameExpression
import org.cangnova.cangjie.source.psiOrNull
import org.cangnova.cangjie.cfir.resolve.providers.macro.MacroDefinitionEntry
import org.junit.Assume.assumeTrue
import java.nio.file.Files
import java.nio.file.Path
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
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Exercises the real IDE source-module session and public Analysis API after a token-backed macro splice.
 * The executor is deterministic; PSI parsing, stable splicing, publication, and IDE consumers remain production code.
 */
class CjMacroSemanticSnapshotIntegrationTest : AbstractCangJieAnalysisStructureTest() {
    private lateinit var sdk: CjSdk

    private val realSdkTests = setOf(
        "testRealMacroArtifactCompilationFeedsPublishedSemanticSnapshot",
        "testRealNestedMacroArtifactFeedsExpansionPreviewAndContributionDrilldown",
    )

    override val runTestInDispatchThread: Boolean
        get() = getName() !in realSdkTests

    override fun setUp() {
        super.setUp()
        if (getName() !in realSdkTests) {
            sdk = runOnEdt { registerSlimSdk() }
        }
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

                    public func target(): Int64 { 42 }
                    @Generated public func marker(): Int64 { 0 }
                    public func use(): Int64 { generated() }
                    """.trimIndent(),
                ),
            )
        }
        val caSourceModule = sourceModule.toCaSourceModule()
        val sourceFile = sourceFile(sourceModule)
        unregisterProductionMacroSessionConfigurator()
        val llSession = runProjectStructureReadAction {
            LLCfirSessionCache.getInstance(project).getSession(caSourceModule) as LLCfirResolvableModuleSession
        }
        val pre = runProjectStructureReadAction {
            assertNotNull(llSession.buildPreMacroRawBuildResultForModule())
        }
        assertEquals(
            1,
            pre.allSurfaces.size,
            "测试源码应产生唯一的 declaration macro surface；rawFiles=${pre.size}, " +
                "surfaceCounts=${pre.files.map { it.surfaces.size }}, " +
                "macroExpressions=${PsiTreeUtil.findChildrenOfType(sourceFile, CjMacroExpression::class.java).map { it.text }}, " +
                "roots=${caSourceModule.psiRoots.map { it.virtualFile?.path }}",
        )

        val generatedText = "func generated(): Int64 { target() }"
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
        val executor = DeterministicMacroExecutor(generatedText)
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
        assertTrue(llSession.publishMacroSemanticSnapshot(pre, success), "同一 LL source session 应接受本批完整快照。")
        val publishedSnapshot = assertNotNull(llSession.macroSemanticSnapshot)
        assertFalse(
            llSession.publishMacroSemanticSnapshot(pre, success),
            "同一构造结果不能在同一个 LL source session 中重复发布。",
        )
        assertSame(
            publishedSnapshot,
            llSession.macroSemanticSnapshot,
            "拒绝重复发布后必须继续使用原子发布的那份快照。",
        )

        val macroSurface = pre.allSurfaces.single()
        val macroCallNavigationElement = assertNotNull(macroSurface.sourceRange?.source?.psiOrNull)
        val generatedReference = PsiTreeUtil.findChildrenOfType(sourceFile, CjSimpleNameExpression::class.java)
            .single { it.referencedName == "generated" }
        val generatedCall = PsiTreeUtil.findChildrenOfType(sourceFile, CjCallExpression::class.java)
            .single { it.text == "generated()" }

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
        assertEquals("普通 Analysis API 名称解析应解析到宏生成成员。", "generated", resolvedGeneratedName)
        assertEquals(
            "普通表达式类型查询应得到宏生成成员的返回类型。",
            "Int64",
            generatedCallType,
        )

        assertGeneratedStructureNode(sourceFile, macroCallNavigationElement)
        assertGeneratedReferenceSearch(sourceFile, macroCallNavigationElement)
    }

    fun testRegisteredSessionConfiguratorPublishesAndRebuildsSnapshotAfterInvalidation() {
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
        val firstSnapshot = awaitMacroSemanticSnapshot(firstSession)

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
        val rebuiltSnapshot = awaitMacroSemanticSnapshot(rebuiltSession)
        assertNotSame(firstSnapshot, rebuiltSnapshot, "新 session 必须发布由当前输入构造的新快照。")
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

                            public func ideTarget(): Int64 { return 42 }
                            @Generate
                            public func carrier(): Unit {}
                            public func useGenerated(): Int64 { return generated() }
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
                    .any { it.javaClass.name == "org.cangnova.cangjie.macro.analysis.LLCfirMacroSessionConfigurator" },
                "产品插件应在 project extension point 中注册宏 session 配置器。",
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
                ideTargetOverloadDiagnostics.isEmpty(),
                "一个 source ideTarget 被宏生成函数体引用时不能报告重载冲突；" +
                    "actual=$ideTargetOverloadDiagnostics, " +
                    "snapshotCallables=${snapshot.callableNames(FqName("sample"))}",
            )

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
                    FileDocumentManager.getInstance().saveDocument(macroDocument)
                }
            }
            assertEquals(changedMacroText, Files.readString(Path.of(macroVirtualFile.path)))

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
                    quote(@EmitMarker() + 1)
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
            assertTrue(singleLayer.expandedText.contains("@EmitMarker()"))

            val recursive = service.expandAllMacrosInFile(
                hostFile.virtualFile,
                expansionOptions.copy(recursive = true),
            ).singleOrFail("Recursive PSI expansion failed")
            assertFalse(recursive.expandedText.contains("@EmitMarker()"))
            assertTrue(recursive.expandedText.contains("42"))
            assertEquals(
                "LSPMacroServer",
                (recursive.source as? MacroExpansionSource.Engine)?.engine?.displayName,
            )

            panel = runOnEdt { MacroExpansionPanel(project, recursive, sourceContext = macroCall) }
            runOnEdt {
                assertNotNull(findContributionLegend(panel!!, "EmitNested", 1))
                assertNotNull(findContributionLegend(panel!!, "EmitMarker", 2))
                val drilldownButton = assertNotNull(findNestedContributionButton(panel!!, "EmitMarker", 1))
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

                drilldownButton.doClick()
                assertEquals("42", editor.document.text.trim())
                assertTrue(findButton(panel!!, "EmitNested")?.isEnabled == true)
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
     */
    private fun unregisterProductionMacroSessionConfigurator() {
        val extensionPoint = project.extensionArea.getExtensionPoint(
            LLCfirSessionConfigurator.extensionPointName,
        )
        val configurator = extensionPoint.extensionList.single {
            it.javaClass.name == "org.cangnova.cangjie.macro.analysis.LLCfirMacroSessionConfigurator"
        }
        extensionPoint.unregisterExtension(configurator)
    }

    private fun <T> analyzeOffEdt(action: () -> T): T =
        com.intellij.openapi.application.ApplicationManager.getApplication()
            .executeOnPooledThread<T> {
                runProjectStructureReadAction(action)
            }
            .get()

    private fun <T : Any> runOnEdt(action: () -> T): T {
        val application = ApplicationManager.getApplication()
        if (application.isDispatchThread) return action()

        val result = AtomicReference<T>()
        application.invokeAndWait { result.set(action()) }
        return result.get()
    }

    private fun awaitMacroSemanticSnapshot(
        session: LLCfirResolvableModuleSession,
        timeoutSeconds: Long = 20,
    ): LLCfirMacroSemanticSnapshot {
        val result = ApplicationManager.getApplication().executeOnPooledThread<LLCfirMacroSemanticSnapshot?> {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds)
            while (System.nanoTime() < deadline) {
                session.macroSemanticSnapshot?.let { return@executeOnPooledThread it }
                Thread.sleep(10)
            }
            null
        }.get(timeoutSeconds + 5, TimeUnit.SECONDS)

        return assertNotNull(
            result,
            "已注册的 LL session 配置器应在后台发布完整宏语义快照；sessionValid=${session.isValid}",
        )
    }

    private fun awaitSessionInvalidation(
        session: LLCfirResolvableModuleSession,
        message: String,
    ) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (session.isValid && System.nanoTime() < deadline) Thread.sleep(10)
        assertFalse(session.isValid, message)
    }

    private fun sourceFile(module: Module): CjFile {
        val sourceRoot = ModuleRootManager.getInstance(module).sourceRoots.single {
            it.findFileByRelativePath("Host.cj") != null
        }
        val virtualFile: VirtualFile = assertNotNull(sourceRoot.findFileByRelativePath("Host.cj"))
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
        val expected = org.cangnova.cangjie.macro.messages.CangJieMacroBundle.message(
            "macro.expansion.panel.contribution.drilldown.item",
            macroName,
            index,
        )
        if (component is JButton && component.text == expected) return component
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

    private fun assertGeneratedReferenceSearch(file: CjFile, navigationElement: com.intellij.psi.PsiElement) {
        val target = PsiTreeUtil.findChildrenOfType(file, CjNamedFunction::class.java).single { it.name == "target" }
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
            "真实 LL source-module 宏快照中的 target 引用应映射到宏调用点。",
        )
        assertTrue(generatedUsages.single().isReferenceTo(target), "映射后的 usage 仍须解析到真实 target 声明。")
        assertSame(target, generatedUsages.single().resolve(), "映射后的 usage 应保留最终 CFIR 解析出的目标 PSI。")
    }

    private class DeterministicMacroExecutor(
        private val generatedText: String,
    ) : MacroExecutor {
        val calls = mutableListOf<MacroCallInfo>()

        override fun loadLibraries(libPaths: List<String>): MacroLibraryLoadResult =
            MacroLibraryLoadResult.Success(libPaths.toList())

        override fun execute(calls: List<MacroCallInfo>): List<ExecutorMacroExpansionResult> {
            this.calls += calls
            return calls.map {
                ExecutorMacroExpansionResult.Success(
                    tokens = listOf(TokenInfo(0u.toUByte(), generatedText)),
                    expandedText = generatedText,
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
