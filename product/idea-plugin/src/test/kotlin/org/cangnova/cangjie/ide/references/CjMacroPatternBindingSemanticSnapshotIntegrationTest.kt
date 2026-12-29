@file:OptIn(
    org.cangnova.cangjie.analysis.api.CaNonPublicApi::class,
    org.cangnova.cangjie.analysis.api.CaImplementationDetail::class,
    org.cangnova.cangjie.analysis.api.CaExperimentalApi::class,
    org.cangnova.cangjie.analysis.api.CaPlatformInterface::class,
    org.cangnova.cangjie.analysis.low.level.api.cfir.LLCfirInternals::class,
    org.cangnova.cangjie.psi.CjNonPublicApi::class,
    org.cangnova.cangjie.psi.CjImplementationDetail::class,
)

package org.cangnova.cangjie.ide.references

import com.intellij.lang.documentation.DocumentationMarkup.DEFINITION_END
import com.intellij.lang.documentation.DocumentationMarkup.DEFINITION_START
import com.intellij.lang.documentation.ide.IdeDocumentationTargetProvider
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.platform.backend.documentation.impl.computeDocumentationBlocking
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiReference
import com.intellij.psi.search.LocalSearchScope
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.model.psi.PsiSymbolService
import com.intellij.codeInsight.TargetElementUtil
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.search.searches.ReferenceDescriptor
import com.intellij.testFramework.IndexingTestUtil
import org.cangnova.cangjie.analysis.api.analyze
import org.cangnova.cangjie.analysis.api.platform.projectStructure.CangJieProjectStructureProvider
import org.cangnova.cangjie.analysis.api.projectStructure.CaSourceModule
import org.cangnova.cangjie.analysis.api.projectStructure.contextModule
import org.cangnova.cangjie.analysis.api.cfir.findPublishedMacroNavigationElement
import org.cangnova.cangjie.analysis.api.session.restoreSymbol
import org.cangnova.cangjie.analysis.api.symbols.CaClassKind
import org.cangnova.cangjie.analysis.api.symbols.CaClassSymbol
import org.cangnova.cangjie.analysis.api.symbols.CaPatternBindingSymbol
import org.cangnova.cangjie.analysis.api.symbols.CaSymbol
import org.cangnova.cangjie.analysis.api.symbols.CaSymbolLocation
import org.cangnova.cangjie.analysis.api.symbols.bindingSymbol
import org.cangnova.cangjie.analysis.api.symbols.pointers.CaSymbolPointer
import org.cangnova.cangjie.analysis.api.types.CaPrimitiveType
import org.cangnova.cangjie.analysis.api.types.CaType
import org.cangnova.cangjie.analysis.api.types.CaUsualClassType
import org.cangnova.cangjie.analysis.low.level.api.cfir.macro.LLCfirMacroSemanticSnapshot
import org.cangnova.cangjie.analysis.low.level.api.cfir.api.getOrBuildCfir
import org.cangnova.cangjie.analysis.low.level.api.cfir.api.getResolutionFacade
import org.cangnova.cangjie.analysis.low.level.api.cfir.sessions.LLCfirResolvableModuleSession
import org.cangnova.cangjie.analysis.low.level.api.cfir.sessions.LLCfirSessionCache
import org.cangnova.cangjie.analysis.low.level.api.cfir.sessions.LLCfirSessionInvalidationService
import org.cangnova.cangjie.cfir.declarations.CfirPatternBindingVariable
import org.cangnova.cangjie.cfir.CfirElement
import org.cangnova.cangjie.cfir.declarations.CfirPatternVariable
import org.cangnova.cangjie.cfir.declarations.CfirResolvePhase
import org.cangnova.cangjie.cfir.declarations.resolvePhase
import org.cangnova.cangjie.cfir.patterns.bindingVariables
import org.cangnova.cangjie.cfir.psi
import org.cangnova.cangjie.cfir.symbols.lazyResolveToPhase
import org.cangnova.cangjie.cfir.types.CfirResolvedTypeRef
import org.cangnova.cangjie.cfir.types.ConePrimitiveType
import org.cangnova.cangjie.cfir.types.ConeTupleType
import org.cangnova.cangjie.cfir.types.PrimitiveTypeKind
import org.cangnova.cangjie.cfir.types.StdlibClassIds
import org.cangnova.cangjie.cfir.types.isString
import org.cangnova.cangjie.cfir.visitors.CfirVisitorVoid
import org.cangnova.cangjie.idea.references.mainReference
import org.cangnova.cangjie.idea.references.unwrappedTargets
import org.cangnova.cangjie.idea.references.CjReference
import org.cangnova.cangjie.idea.references.CjReferenceRole
import org.cangnova.cangjie.idea.search.CjGeneratedReference
import org.cangnova.cangjie.idea.search.CjGeneratedReferenceSearchProvider
import org.cangnova.cangjie.macro.service.MacroExpansionSettings
import org.cangnova.cangjie.psi.CangJieResolveResult
import org.cangnova.cangjie.psi.CjImportAlias
import org.cangnova.cangjie.name.CallableId
import org.cangnova.cangjie.name.FqName
import org.cangnova.cangjie.name.Name
import org.cangnova.cangjie.projectStructure.CaSourceModuleKind
import org.cangnova.cangjie.projectStructure.CangJieIdeProjectStructureProvider
import org.cangnova.cangjie.psi.CjBindingPattern
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjElement
import org.cangnova.cangjie.parsing.compilationParsingResultOrNull
import org.cangnova.cangjie.psi.CjMacroExpression
import org.cangnova.cangjie.psi.CjNamedPattern
import org.cangnova.cangjie.psi.CjSimpleNameExpression
import org.cangnova.cangjie.psi.CjTypePattern
import org.cangnova.cangjie.test.projectStructureTest.AbstractCangJieAnalysisStructureTest
import org.cangnova.cangjie.toolchain.api.CjProjectSdkConfig
import org.cangnova.cangjie.toolchain.api.CjSdk
import org.cangnova.cangjie.toolchain.api.CjSdkRegistry
import org.junit.Assume.assumeTrue
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.assertContains as checkAssertContains
import kotlin.test.assertEquals as checkAssertEquals
import kotlin.test.assertFalse as checkAssertFalse
import kotlin.test.assertIs as checkAssertIs
import kotlin.test.assertNotNull as assertPatternPresent
import kotlin.test.assertNotSame as checkAssertNotSame
import kotlin.test.assertSame as checkAssertSame
import kotlin.test.assertTrue as checkAssertTrue

/**
 * Windows cjc DLL 与 LSPMacroServer 共同驱动真实宏快照，不注入 executor 或构造伪展开结果。
 * 官方依据：MacroExpansion::CheckNodesConsistency/ReplaceDecls 保留 outerDecl 并替换 carrier；
 * ParserImpl::ParseNodes 按调用作用域重解析。Keep 保留输入位置，quote 生成声明使用宏来源位置。
 */
class CjMacroPatternBindingSemanticSnapshotIntegrationTest : AbstractCangJieAnalysisStructureTest() {
    override val runTestInDispatchThread: Boolean = false

    fun testRealWindowsMacroPatternsPreserveTypesReferencesPointersAndDocumentation() {
        runRealWindowsMacroPatterns(withReferenceFixtures = false)
    }

    /** 独立 SDK case 保留原 fixture/导航/文档严格期望，增加逐叶 reference 协议的完整验收。 */
    fun testRealWindowsMacroPatternPhysicalGeneratedAliasesAndFreshTargets() {
        runRealWindowsMacroPatterns(withReferenceFixtures = true)
    }

    private fun runRealWindowsMacroPatterns(withReferenceFixtures: Boolean) {
        val configuredHome = System.getenv("CANGJIE_HOME")
        assumeTrue("配置 CANGJIE_HOME 后运行真实 Windows 宏验收。", !configuredHome.isNullOrBlank())
        checkAssertTrue(System.getProperty("os.name").startsWith("Windows"), "本用例需要真实 Windows SDK。")
        val sdkHome = Path.of(requireNotNull(configuredHome))
        checkAssertTrue(Files.isRegularFile(sdkHome.resolve("bin/cjc.exe")), "配置的 SDK 缺少 cjc.exe。")
        checkAssertTrue(Files.isRegularFile(sdkHome.resolve("tools/bin/LSPMacroServer.exe")), "配置的 SDK 缺少 LSPMacroServer.exe。")
        val registry = CjSdkRegistry.getInstance()
        val existingSdk = registry.getSdkByPath(sdkHome)
        val sdk = assertPatternPresent(existingSdk ?: registry.registerSdkPath(sdkHome))
        val macroSettings = MacroExpansionSettings.getInstance(project)
        val previousAutoCompile = macroSettings.autoCompileMacroSource
        try {
            checkAssertTrue(sdk.isValid, "已配置的真实 SDK 必须有效；不能将配置失败跳过。")
            runOnEdt {
                // 测试项目提供宏源码，须显式许可 IDE 按需编译其宏工件。
                macroSettings.autoCompileMacroSource = true
                CjProjectSdkConfig.getInstance(project).setProjectSdkId(sdk.id)
            }
            val module = runOnEdt {
                createModuleInTmpDir("macro-pattern-binding-app") {
                    buildList {
                        add(FileWithText("Host.cj", fixtureSource("Host.cj")))
                        add(FileWithText("macro-src/Macros.cj", fixtureSource("macros/Macros.cj")))
                        if (withReferenceFixtures) {
                            add(FileWithText("GeneratedUses.cj", fixtureSource("references/GeneratedUses.cj")))
                            add(FileWithText("consumer/AliasConsumer.cj", fixtureSource("references/AliasConsumer.cj")))
                            add(FileWithText("macro-src/ReferenceMacros.cj", fixtureSource("references/ReferenceMacros.cj")))
                        }
                    }
                }.also { appModule ->
                    val sourceRoot = ModuleRootManager.getInstance(appModule).sourceRoots.single()
                    appModule.addSourceContentRoot(Path.of(sourceRoot.path).resolve("macro-src"))
                }
            }
            IndexingTestUtil.waitUntilIndexesAreReady(project)
            val hostFile = runProjectStructureReadAction {
                val root = ModuleRootManager.getInstance(module).sourceRoots.single {
                    it.findFileByRelativePath("Host.cj") != null
                }
                checkAssertIs<CjFile>(PsiManager.getInstance(project).findFile(assertPatternPresent(root.findFileByRelativePath("Host.cj"))))
            }
            validateOfficialArtifactsAndOutput(sdk, hostFile, withReferenceFixtures)
            val sourceModule = runProjectStructureReadAction {
                val provider = CangJieProjectStructureProvider.getInstance(project) as CangJieIdeProjectStructureProvider
                assertPatternPresent(provider.getCaSourceModule(module, CaSourceModuleKind.PRODUCTION))
            }
            val firstSession = sourceSession(sourceModule)
            val firstSnapshot = awaitSnapshot(firstSession)
            runProjectStructureReadAction { assertExpandedPatternTypes(firstSnapshot, hostFile) }
            val canonicalPatterns = runProjectStructureReadAction { originalPatterns(firstSnapshot, hostFile) }
            val pointers = runProjectStructureReadAction {
                captureCanonicalPointers(hostFile, canonicalPatterns, firstSnapshot)
            }
            assertCaretDocumentation(hostFile, canonicalPatterns)
            if (withReferenceFixtures) assertReferenceSurfaces(hostFile, pointers)

            // 真正失效 LL session，pointer 在重新发布的宏快照中恢复，不能依赖旧符号对象仍有效。
            runOnEdt {
                WriteAction.run<RuntimeException> {
                    LLCfirSessionInvalidationService.getInstance(project).invalidateAll(
                        includeLibraryModules = false,
                        diagnosticInformation = "real Windows macro pattern pointer acceptance",
                    )
                }
            }
            checkAssertFalse(firstSession.isValid)
            val freshSession = sourceSession(sourceModule)
            checkAssertNotSame(firstSession, freshSession)
            val freshSnapshot = awaitSnapshot(freshSession)
            checkAssertNotSame(firstSnapshot, freshSnapshot)
            runProjectStructureReadAction {
                assertExpandedPatternTypes(freshSnapshot, hostFile)
                originalPatterns(freshSnapshot, hostFile)
                analyze(hostFile) {
                    for ((name, pointer) in pointers) {
                        val restored = checkAssertIs<CaPatternBindingSymbol>(restoreSymbol(pointer), name)
                        checkAssertEquals(name, restored.name.asString())
                        assertBindingType(ALL_TYPES.getValue(name), restored.returnType)
                        for (reference in usages(hostFile, name)) {
                            checkAssertEquals(restored, reference.resolveToSymbol(), "$name 的使用处应指向 fresh pointer 恢复的声明。")
                        }
                        if (name in GENERATED_TYPES) {
                            checkAssertEquals(getTopLevelCallableSymbols(PACKAGE, Name.identifier(name)).single(), restored)
                        } else {
                            val pattern = canonicalPatterns.getValue(name)
                            checkAssertSame(pattern, restored.psi, "$name 必须恢复原始输入的规范模式 PSI。")
                            checkAssertEquals(pattern.bindingSymbol, restored)
                        }
                    }
                }
            }
            assertCaretDocumentation(hostFile, canonicalPatterns)
            if (withReferenceFixtures) assertReferenceSurfaces(hostFile, pointers)
        } finally {
            runOnEdt {
                macroSettings.autoCompileMacroSource = previousAutoCompile
                if (existingSdk == null) registry.unregisterSdk(sdk.id)
            }
        }
    }


    /** 使用 native ReferencesSearch/PSI Symbol/evaluator；目标来自当前正式 symbol 或 fresh pointer。 */
    private fun assertReferenceSurfaces(
        host: CjFile,
        pointers: Map<String, CaSymbolPointer<CaSymbol>>,
    ) = runProjectStructureReadAction {
        val root = host.virtualFile.parent
        val generated = checkAssertIs<CjFile>(PsiManager.getInstance(project).findFile(assertPatternPresent(root.findFileByRelativePath("GeneratedUses.cj"))))
        val consumer = checkAssertIs<CjFile>(PsiManager.getInstance(project).findFile(assertPatternPresent(root.findFileByRelativePath("consumer/AliasConsumer.cj"))))
        val invocation = PsiTreeUtil.findChildrenOfType(host, CjMacroExpression::class.java).single { it.text.startsWith("@EmitGlobals") }
        val referenceInvocation = PsiTreeUtil.findChildrenOfType(generated, CjMacroExpression::class.java).single()
        val symbolService = PsiSymbolService.getInstance()
        val platform = TargetElementUtil.getInstance()

        analyze(host) {
            val targets = GENERATED_TYPES.keys.associateWith { name ->
                val restored = checkAssertIs<CaPatternBindingSymbol>(restoreSymbol(pointers.getValue(name)))
                checkAssertEquals(getTopLevelCallableSymbols(PACKAGE, Name.identifier(name)).single(), restored)
                assertPatternPresent(restored.psi)
            }
            for ((name, target) in targets) {
                val expected = usages(host, name).flatMap { it.references.filterIsInstance<CjReference>() }
                val found = ReferencesSearch.search(target, LocalSearchScope(host), false).findAll()
                assertPhysicalReferenceResults(target, LocalSearchScope(host), expected, found)
                checkAssertEquals(if (name == "generatedCount") 3 else 1, expected.size)
                checkAssertEquals(if (name == "generatedCount") 2 else 1, found.size)
                for (reference in expected) {
                    val result = checkAssertIs<CangJieResolveResult>(reference.multiResolve(false).single())
                    checkAssertSame(target, result.canonicalTarget)
                    checkAssertSame(invocation, result.element)
                    checkAssertSame(invocation, reference.resolve())
                    checkAssertEquals(setOf(target), reference.unwrappedTargets)
                    val selectedDeclaration = platform.getTargetCandidates(reference).toSet().single()
                    checkAssertSame(target, selectedDeclaration)
                    val navigationElement = selectedDeclaration.navigationElement
                    checkAssertSame(invocation, navigationElement,
                        "$name 的规范声明应导航到生成它的宏调用。" +
                            " target=${target.javaClass.name}, file=${target.containingFile.javaClass.name}," +
                            " physical=${target.containingFile.isPhysical}," +
                            " context=${(target.containingFile as? CjFile)?.contextModule}," +
                            " published=${(target as? CjElement)?.findPublishedMacroNavigationElement()}",
                    )
                    checkAssertTrue(navigationElement.isPhysical, "$name 的声明导航目标应是物理 PSI。")
                    checkAssertSame(invocation, platform.getGotoDeclarationTarget(selectedDeclaration, navigationElement))
                    val symbolTargets = com.intellij.model.psi.impl.targetSymbols(host, reference.element.textRange.startOffset)
                        .mapNotNull(symbolService::extractElementFromSymbol).toSet()
                    checkAssertEquals(setOf(target), symbolTargets)
                    targets.values.forEach { other ->
                        checkAssertEquals(other === target, reference.isReferenceTo(other), "共同 producing invocation 不得合并三个 leaf identity。")
                    }
                }

                val aliasNames = when (name) {
                    "generatedCount" -> setOf("firstCount", "secondCount")
                    "generatedLabel" -> setOf("firstLabel")
                    "generatedFlag" -> setOf("firstFlag")
                    else -> error("Unexpected independent reference fixture")
                }
                val expectedAliases = PsiTreeUtil.findChildrenOfType(consumer, CjSimpleNameExpression::class.java)
                    .filter { it.referencedName == name || it.referencedName in aliasNames }
                    .flatMap { it.references.filterIsInstance<CjReference>() }
                val aliasUsages = ReferencesSearch.search(target, LocalSearchScope(consumer), false).findAll()
                assertPhysicalReferenceResults(target, LocalSearchScope(consumer), expectedAliases, aliasUsages)
                checkAssertEquals(if (name == "generatedCount") 8 else 2, expectedAliases.size)
                aliasUsages.forEach { reference ->
                    checkAssertEquals(setOf(target), reference.unwrappedTargets)
                    checkAssertTrue(reference.isReferenceTo(target))
                    checkAssertSame(invocation, reference.resolve())
                    targets.values.filter { it !== target }.forEach { sibling -> checkAssertFalse(reference.isReferenceTo(sibling)) }
                }
                val aliases = PsiTreeUtil.findChildrenOfType(consumer, CjImportAlias::class.java)
                    .filter { it.name in aliasNames }
                for (alias in aliases) {
                    val aliasOnly = ReferencesSearch.search(alias, LocalSearchScope(consumer), false).findAll()
                    val expectedOnly = expectedAliases.filter { (it.element as? CjSimpleNameExpression)?.referencedName == alias.name }
                    assertPhysicalReferenceResults(alias, LocalSearchScope(consumer), expectedOnly, aliasOnly)
                }

                val records = mutableListOf<CjGeneratedReference>()
                CjGeneratedReferenceSearchProvider.getInstances(project).forEach { provider ->
                    provider.processGeneratedReferences(project, LocalSearchScope(generated)) { record ->
                        if (record.resolveResult.canonicalTarget === target) records += record
                        true
                    }
                }
                checkAssertEquals(if (name == "generatedCount") 4 else 1, records.size, "$name 的 generated reference 必须逐 role 完整。")
                checkAssertEquals(if (name == "generatedCount") 1 else 0, records.count { it.referenceRole == CjReferenceRole.WRITE })
                checkAssertEquals(if (name == "generatedCount") 3 else 1, records.count { it.referenceRole == CjReferenceRole.READ })
                records.forEach { record ->
                    checkAssertSame(referenceInvocation, record.navigationElement)
                    checkAssertSame(invocation, record.resolveResult.element)
                    checkAssertSame(target, record.resolveResult.canonicalTarget)
                }
                val generatedUsages = ReferencesSearch.search(target, LocalSearchScope(generated), false).findAll()
                // 原生 ReferenceDescriptor 按物理文件和起点去重；同一 producing invocation 只展示一个用法。
                // 完整 generated owner/读写角色已在上面的正式 provider 结果中逐一核验。
                checkAssertEquals(1, generatedUsages.size)
                generatedUsages.forEach { reference ->
                    checkAssertSame(referenceInvocation, reference.element)
                    checkAssertSame(invocation, reference.resolve())
                    checkAssertEquals(setOf(target), reference.unwrappedTargets)
                    checkAssertTrue(reference.isReferenceTo(target))
                    targets.values.filter { it !== target }.forEach { sibling -> checkAssertFalse(reference.isReferenceTo(sibling)) }
                }
            }
            val firstCount = usages(host, "generatedCount").first().references.filterIsInstance<CjReference>()
            checkAssertEquals(setOf(CjReferenceRole.READ, CjReferenceRole.WRITE), firstCount.map { it.referenceRole }.toSet())
        }
    }

    /** 验证仓颉 producer 保留全部角色，同时遵循平台原生用法查询的物理位置去重协议。 */
    private fun assertPhysicalReferenceResults(
        target: PsiElement,
        scope: LocalSearchScope,
        expected: List<CjReference>,
        nativeResults: Collection<com.intellij.psi.PsiReference>,
    ) {
        val produced = mutableListOf<com.intellij.psi.PsiReference>()
        val executor = com.intellij.psi.search.searches.ReferencesSearch.EP_NAME.extensionList
            .filterIsInstance<org.cangnova.cangjie.idea.search.CangJieReferencesSearchExecutor>().single()
        checkAssertTrue(executor.execute(ReferencesSearch.SearchParameters(target, scope, false)) { reference ->
            produced += reference
            true
        })
        checkAssertEquals(expected.toSet(), produced.toSet(), "正式 producer 必须保留每个读写角色及全部 alias 使用。")
        val expectedDescriptors = expected.map { ReferenceDescriptor.MAPPER.`fun`(it) }.toSet()
        val actualDescriptors = nativeResults.map { ReferenceDescriptor.MAPPER.`fun`(it) }.toSet()
        checkAssertEquals(expectedDescriptors, actualDescriptors, "原生查询不能遗漏物理使用位置或混入兄弟绑定。")
        checkAssertEquals(expectedDescriptors.size, nativeResults.size)
    }

    /** 首查最深 String 叶子的 IMPLICIT_TYPES，验证整个生成 tuple 的类型和三个独立身份。 */
    private fun assertExpandedPatternTypes(snapshot: LLCfirMacroSemanticSnapshot, file: CjFile) {
        val expandedFile = assertPatternPresent(snapshot.fileForSource(file))
        val owner = expandedFile.declarations.filterIsInstance<CfirPatternVariable>().single { declaration ->
            declaration.pattern.bindingVariables().map { it.name.asString() } == GENERATED_TYPES.keys.toList()
        }
        checkAssertFalse(owner.isLocal)
        checkAssertTrue(owner.isVar)
        val leaves = owner.pattern.bindingVariables()
        checkAssertEquals(3, leaves.size, "quote 中的 wildcard 不得制造第四个变量。")
        leaves[1].lazyResolveToPhase(CfirResolvePhase.IMPLICIT_TYPES)
        checkAssertTrue(leaves[1].resolvePhase >= CfirResolvePhase.IMPLICIT_TYPES)
        val ownerType = checkAssertIs<ConeTupleType>(checkAssertIs<CfirResolvedTypeRef>(owner.returnTypeRef).coneType)
        checkAssertEquals(3, ownerType.elementTypes.size)
        checkAssertEquals(ConePrimitiveType.INT64, ownerType.elementTypes[0])
        val nestedType = checkAssertIs<ConeTupleType>(ownerType.elementTypes[1])
        checkAssertEquals(2, nestedType.elementTypes.size)
        checkAssertTrue(nestedType.elementTypes[0].isString)
        checkAssertEquals(ConePrimitiveType.BOOLEAN, nestedType.elementTypes[1])
        checkAssertEquals(ConePrimitiveType.INT64, ownerType.elementTypes[2])
        leaves.forEachIndexed { index, leaf ->
            checkAssertSame(owner, leaf.patternTreeOwner)
            checkAssertSame(leaf, owner.pattern.bindingVariables()[index], "类型查询不得替换真实叶子。")
            checkAssertSame(leaf, snapshot.callables(CallableId(PACKAGE, leaf.name)).single())
            val type = checkAssertIs<CfirResolvedTypeRef>(leaf.returnTypeRef).coneType
            when (leaf.name.asString()) {
                "generatedCount" -> checkAssertEquals(ConePrimitiveType.INT64, type)
                "generatedLabel" -> checkAssertTrue(type.isString)
                "generatedFlag" -> checkAssertEquals(ConePrimitiveType.BOOLEAN, type)
            }
        }
        checkAssertFalse(Name.identifier("carrier") in snapshot.callableNames(PACKAGE), "EmitGlobals 替换 carrier，不保留原函数。")
        checkAssertEquals(GENERATED_TYPES.keys, snapshot.macroGeneratedCallableNames(PACKAGE).map { it.asString() }.filter { it.startsWith("generated") }.toSet())
    }

    /** 原始 typed binder 和局部 tuple 的 PSI 身份由 Keep 输入决定，不能被宏调用包装节点替代。 */
    private fun originalPatterns(snapshot: LLCfirMacroSemanticSnapshot, file: CjFile): Map<String, CjNamedPattern> {
        val text = PsiTreeUtil.findChildrenOfType(file, CjTypePattern::class.java).single { it.name == "text" }
        checkAssertEquals("text: String", text.text)
        val wildcard = PsiTreeUtil.findChildrenOfType(file, CjTypePattern::class.java).single { it !== text }
        val locals = PsiTreeUtil.findChildrenOfType(file, CjBindingPattern::class.java)
            .filter { it.name in setOf("localCount", "localFlag") }
        checkAssertEquals(setOf("localCount", "localFlag"), locals.map { it.name }.toSet())
        val patterns = linkedMapOf<String, CjNamedPattern>("text" to text)
        locals.forEach { patterns[requireNotNull(it.name)] = it }
        val expandedFile = assertPatternPresent(snapshot.fileForSource(file))
        val targetFile = checkAssertIs<CjFile>(expandedFile.psi)
        val product = assertPatternPresent(targetFile.compilationParsingResultOrNull())
        checkAssertSame(file, product.originFile)
        val expandedBindings = mutableListOf<CfirPatternBindingVariable>()
        expandedFile.accept(object : CfirVisitorVoid() {
            override fun visitElement(element: CfirElement) {
                if (element is CfirPatternBindingVariable && element.name.asString() in patterns) expandedBindings += element
                element.acceptChildren(this)
            }
        })
        for ((name, pattern) in patterns) {
            val leaf = expandedBindings.single { it.name.asString() == name }
            leaf.lazyResolveToPhase(CfirResolvePhase.IMPLICIT_TYPES)
            val targetPattern = checkAssertIs<CjNamedPattern>(product.correspondingElementOrNull(pattern))
            checkAssertNotSame(pattern, targetPattern)
            checkAssertSame(targetPattern, leaf.psi, "Keep 必须保留同一编译产品中的真实输入模式。")
            checkAssertSame(pattern, product.originalElementOrNull(assertPatternPresent(leaf.psi)))
            analyze(file) {
                val module = CangJieProjectStructureProvider.getModule(project, file, useSiteModule = null)
                checkAssertSame(leaf, pattern.getOrBuildCfir(module.getResolutionFacade(project)))
                val symbol = assertPatternPresent(pattern.bindingSymbol)
                checkAssertSame(pattern, symbol.psi, "公开 Analysis PSI 必须恢复同一原始模式对象。")
                checkAssertEquals(leaf.name, symbol.name)
            }
            val type = checkAssertIs<CfirResolvedTypeRef>(leaf.returnTypeRef, name).coneType
            when (name) {
                "text" -> checkAssertTrue(type.isString)
                "localCount" -> checkAssertEquals(ConePrimitiveType.INT64, type)
                "localFlag" -> checkAssertEquals(ConePrimitiveType.BOOLEAN, type)
            }
        }
        analyze(file) { checkAssertEquals(null, wildcard.bindingSymbol, "_: Int64 不声明变量。") }
        return patterns
    }

    /** 类型验收检查真实类型身份；presentation 的实现格式由公开 API 自行决定。 */
    private fun assertBindingType(expected: String, actual: CaType) {
        when (expected) {
            "String" -> {
                val type = checkAssertIs<CaUsualClassType>(actual)
                checkAssertEquals(StdlibClassIds.String, type.classId)
                checkAssertTrue(type.typeArguments.isEmpty())
                val symbol = checkAssertIs<CaClassSymbol>(type.symbol)
                checkAssertEquals(StdlibClassIds.String, symbol.classId)
                checkAssertEquals(CaClassKind.STRUCT, symbol.classKind)
            }
            "Int64" -> checkAssertEquals(PrimitiveTypeKind.INT64, checkAssertIs<CaPrimitiveType>(actual).kind)
            "Bool" -> checkAssertEquals(PrimitiveTypeKind.BOOLEAN, checkAssertIs<CaPrimitiveType>(actual).kind)
            else -> error("Unsupported fixture type: $expected")
        }
    }

    private fun captureCanonicalPointers(
        file: CjFile,
        originals: Map<String, CjNamedPattern>,
        snapshot: LLCfirMacroSemanticSnapshot,
    ): Map<String, CaSymbolPointer<CaSymbol>> = analyze(file) {
        val producingInvocation = PsiTreeUtil.findChildrenOfType(file, CjMacroExpression::class.java)
            .single { it.text.startsWith("@EmitGlobals") }
        val symbols = GENERATED_TYPES.mapValues { (name, type) ->
            val symbol = checkAssertIs<CaPatternBindingSymbol>(getTopLevelCallableSymbols(PACKAGE, Name.identifier(name)).single())
            assertBindingType(type, symbol.returnType)
            checkAssertEquals(CaSymbolLocation.TOP_LEVEL, symbol.location)
            checkAssertEquals(CallableId(PACKAGE, Name.identifier(name)), symbol.callableId)
            checkAssertFalse(symbol.isLet)
            checkAssertFalse(symbol.isConst)
            for (reference in usages(file, name)) {
                checkAssertEquals(symbol, reference.resolveToSymbol(), name)
                val target = assertPatternPresent(reference.mainReference.resolve(), name)
                checkAssertSame(producingInvocation, target.navigationElement, "quote 生成变量的导航应回到 producing invocation。")
            }
            symbol
        }.toMutableMap()
        for ((name, pattern) in originals) {
            val owner = PsiTreeUtil.getParentOfType(pattern, org.cangnova.cangjie.psi.CjNamedFunction::class.java)
            val ownerMappings = owner?.let(snapshot::declarationsForSource).orEmpty()
            val symbol = checkAssertIs<CaPatternBindingSymbol>(pattern.bindingSymbol,
                "$name; ownerMappings=${ownerMappings.size}; ownerSources=" +
                    ownerMappings.joinToString { "${it.javaClass.simpleName}:${it.psi?.javaClass?.simpleName}" } +
                    "; snapshot declarations=" + snapshot.filesInPackage(PACKAGE).flatMap { it.declarations }
                        .joinToString { "${it.javaClass.simpleName}:${it.source?.kind}:${it.psi?.javaClass?.simpleName}:${it.source?.startOffset}-${it.source?.endOffset}" } +
                    "; physical owner=${owner?.textRange}")
            checkAssertSame(pattern, symbol.psi)
            assertBindingType(ALL_TYPES.getValue(name), symbol.returnType)
            checkAssertEquals(CaSymbolLocation.LOCAL, symbol.location)
            checkAssertEquals(name == "text", symbol.isLet)
            checkAssertFalse(symbol.isConst)
            for (reference in usages(file, name)) {
                checkAssertEquals(symbol, reference.resolveToSymbol())
                checkAssertSame(pattern, reference.mainReference.resolve(), "Keep 输入必须导航到原始规范 binder。")
            }
            symbols[name] = symbol
        }
        val allSymbols = symbols.values.toList()
        for (index in allSymbols.indices) {
            for (other in index + 1 until allSymbols.size) {
                checkAssertFalse(allSymbols[index] == allSymbols[other], "不同模式叶子不得因共同宏来源而合并身份。")
            }
        }
        symbols.mapValues { (_, symbol) -> symbol.createPointer() }
    }

    /** 完整平台 caret 入口检查生成变量、原始 binder 和使用处的 HINT/FULL。 */
    private fun assertCaretDocumentation(file: CjFile, originals: Map<String, CjNamedPattern>) {
        val positions = runProjectStructureReadAction {
            ALL_TYPES.keys.map { name -> name to usages(file, name).first().textOffset } +
                originals.map { (name, pattern) -> name to pattern.textOffset }
        }
        for ((name, offset) in positions) {
            withCaretTargets(file, offset) { targets ->
                checkAssertEquals(1, targets.size, name)
                val target = targets.single()
                val hint = assertPatternPresent(target.computeDocumentationHint(), "$name HINT")
                val full = assertPatternPresent(computeDocumentationBlocking(target.createPointer())?.html, "$name FULL")
                val signature = "${if (name == "text") "let" else "var"} $name: ${ALL_TYPES.getValue(name)}"
                checkAssertContains(hint.definition(), signature)
                checkAssertEquals(hint.definition(), full.definition(), name)
            }
        }
        val wildcardOffsets = runProjectStructureReadAction {
            listOf(file.text.indexOf("_: Int64"), file.text.indexOf("_ =>"))
        }
        for (offset in wildcardOffsets) {
            checkAssertTrue(offset >= 0)
            withCaretTargets(file, offset) { targets ->
                for (target in targets) {
                    checkAssertEquals(null, target.computeDocumentationHint(), "Keep 中的 wildcard 不应制造变量文档。")
                    checkAssertEquals(null, computeDocumentationBlocking(target.createPointer())?.html)
                }
            }
        }
    }

    private fun withCaretTargets(
        file: CjFile,
        offset: Int,
        assertions: (List<com.intellij.platform.backend.documentation.DocumentationTarget>) -> Unit,
    ) {
        val document = runProjectStructureReadAction { assertPatternPresent(PsiDocumentManager.getInstance(project).getDocument(file)) }
        val editor = runOnEdt {
            EditorFactory.getInstance().createEditor(document, project).also { it.caretModel.moveToOffset(offset) }
        }
        try {
            runProjectStructureReadAction {
                assertions(IdeDocumentationTargetProvider.getInstance(project).documentationTargets(editor, file, offset))
            }
        } finally {
            runOnEdt { EditorFactory.getInstance().releaseEditor(editor) }
        }
    }

    private fun usages(file: CjFile, name: String): List<CjSimpleNameExpression> =
        PsiTreeUtil.findChildrenOfType(file, CjSimpleNameExpression::class.java)
            .filter {
                it.referencedName == name && PsiTreeUtil.getParentOfType(it, CjNamedPattern::class.java, false) == null
            }
            .also { checkAssertTrue(it.isNotEmpty(), "$name 必须有真实使用处。") }

    private fun sourceSession(module: CaSourceModule): LLCfirResolvableModuleSession = runProjectStructureReadAction {
        checkAssertIs<LLCfirResolvableModuleSession>(LLCfirSessionCache.getInstance(project).getSession(module))
    }

    private fun awaitSnapshot(session: LLCfirResolvableModuleSession): LLCfirMacroSemanticSnapshot {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(45)
        while (session.macroSemanticSnapshot == null && session.isValid && System.nanoTime() < deadline) Thread.sleep(20)
        return assertPatternPresent(session.macroSemanticSnapshot, "真实 LSPMacroServer 应在 45 秒内发布快照；valid=${session.isValid}")
    }

    /** 官方宏 artifact 与宿主程序也必须实际执行成功，防止错误源码被模拟 executor 掩盖。 */
    private fun validateOfficialArtifactsAndOutput(sdk: CjSdk, file: CjFile, withReferenceFixtures: Boolean) {
        val output = createTempDirectory().toPath().resolve("official-output")
        Files.createDirectories(output)
        val hostPath = runProjectStructureReadAction { Path.of(file.virtualFile.path) }
        val compiler = sdk.getExecutable("cjc").toString()
        runSdkCommand(sdk, listOf(compiler, "-p", hostPath.parent.resolve("macro-src").toString(), "--compile-macro", "-o", output.toString()), output)
        checkAssertTrue(Files.isRegularFile(output.resolve("lib-macro_patternmacros.dll")))
        checkAssertTrue(Files.isRegularFile(output.resolve("patternmacros.cjo")))
        val executable = output.resolve("Host.exe")
        val inputs = buildList {
            add(compiler)
            add(hostPath.toString())
            if (withReferenceFixtures) add(hostPath.parent.resolve("GeneratedUses.cj").toString())
            addAll(listOf("--import-path", output.toString(), "-L", output.toString(), "-o", executable.toString()))
        }
        runSdkCommand(sdk, inputs, output)
        val result = runSdkCommand(sdk, listOf(executable.toString()), output)
        checkAssertEquals(listOf("41", "macro", "true", "4", "false", "hello", "integer"), result.lineSequence().filter { it.isNotBlank() }.toList())
    }

    private fun runSdkCommand(sdk: CjSdk, command: List<String>, directory: Path): String {
        val process = ProcessBuilder(command).apply {
            directory(directory.toFile())
            redirectErrorStream(true)
            environment().putAll(sdk.getEnvironment())
        }.start()
        val output = CompletableFuture.supplyAsync { process.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() } }
        if (!process.waitFor(45, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            checkAssertTrue(process.waitFor(5, TimeUnit.SECONDS), "超时的 cjc 子进程应被终止。")
            error("官方 SDK 命令超时：$command\n${output.get(5, TimeUnit.SECONDS)}")
        }
        val text = output.get(5, TimeUnit.SECONDS)
        checkAssertEquals(0, process.exitValue(), "官方 SDK 命令失败：$command\n$text")
        return text
    }

    private fun <T : Any> runOnEdt(action: () -> T): T {
        val application = ApplicationManager.getApplication()
        if (application.isDispatchThread) return action()
        val result = AtomicReference<T>()
        application.invokeAndWait { result.set(action()) }
        return result.get()
    }

    private fun fixtureSource(name: String): String = assertPatternPresent(
        javaClass.getResource("/macro/patternBinding/$name"),
    ).readText(Charsets.UTF_8)

    private fun String.definition(): String {
        checkAssertContains(this, DEFINITION_START)
        checkAssertContains(this, DEFINITION_END)
        return substringAfter(DEFINITION_START).substringBefore(DEFINITION_END)
            .replace(Regex("<[^>]*>"), "").replace("&nbsp;", " ").replace(Regex("\\s+"), " ").trim()
    }

    private companion object {
        val PACKAGE = FqName("sample.patternmacro")
        val GENERATED_TYPES = linkedMapOf("generatedCount" to "Int64", "generatedLabel" to "String", "generatedFlag" to "Bool")
        val ALL_TYPES = GENERATED_TYPES + mapOf("text" to "String", "localCount" to "Int64", "localFlag" to "Bool")
    }
}
