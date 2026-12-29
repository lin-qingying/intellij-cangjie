package org.cangnova.cangjie.ide.highlighter

import com.intellij.codeInsight.daemon.impl.HighlightInfo
import com.intellij.codeInsight.daemon.impl.HighlightInfoType
import com.intellij.codeInsight.daemon.impl.HighlightVisitor
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.WriteAction
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.util.Disposer
import com.intellij.psi.util.PsiModificationTracker
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.openapi.editor.colors.TextAttributesKey
import org.cangnova.cangjie.analysis.macro.expansion.MacroSemanticExpansionEnvironment
import org.cangnova.cangjie.analysis.macro.expansion.MacroInvocationSemanticKind
import org.cangnova.cangjie.analysis.macro.expansion.MacroSemanticExpansionService
import org.cangnova.cangjie.analysis.api.analyze
import org.cangnova.cangjie.analysis.api.permissions.allowAnalysisOnEdt
import org.cangnova.cangjie.analysis.api.projectStructure.CaSourceModule
import org.cangnova.cangjie.cfir.resolve.providers.macro.FinalMacroSurfaceDecision
import org.cangnova.cangjie.cfir.resolve.providers.macro.MacroConstructionDiagnostic
import org.cangnova.cangjie.cfir.resolve.providers.macro.MacroConstructionResult
import org.cangnova.cangjie.cfir.resolve.providers.macro.MacroConstructionService
import org.cangnova.cangjie.cfir.resolve.providers.macro.MacroDemandClassification
import org.cangnova.cangjie.cfir.resolve.providers.macro.MacroResolution
import org.cangnova.cangjie.cfir.resolve.providers.macro.MacroResolutionContext
import org.cangnova.cangjie.cfir.resolve.providers.macro.PreMacroRawBuildResult
import org.cangnova.cangjie.highlighter.visitor.CangJieSemanticHighlightingVisitor
import org.cangnova.cangjie.psi.CjMacroExpression
import org.cangnova.cangjie.highlighter.CangJieColorSettingsPage
import org.cangnova.cangjie.highlighter.CangJieHighlightingColors
import org.cangnova.cangjie.highlighter.CangJieHighlightInfoTypeSemanticNames
import org.cangnova.cangjie.highlighter.CangJieUnusedHighlightingProcessor
import org.cangnova.cangjie.ide.inspections.CangJieUnusedSymbolInspection
import org.cangnova.cangjie.ide.inspections.CangJieUnusedImportInspection
import org.cangnova.cangjie.cfir.resolve.providers.macro.MacroDefinitionEntry
import org.cangnova.cangjie.config.CompilerConfiguration
import org.cangnova.cangjie.macro.expansion.MacroConstructionReadAccess
import org.cangnova.cangjie.macro.expansion.MacroExpansionArtifactPreparation
import org.cangnova.cangjie.macro.expansion.MacroExpansionBarrier
import org.cangnova.cangjie.macro.expansion.MacroExpansionOutcome
import org.cangnova.cangjie.macro.expansion.MacroExpansionRevision
import org.cangnova.cangjie.macro.expansion.MacroSemanticExpansionEngine
import org.cangnova.cangjie.macro.expansion.ModuleRoots
import org.cangnova.cangjie.macro.expansion.SdkHandle
import org.cangnova.cangjie.name.FqName
import org.cangnova.cangjie.name.Name
import org.cangnova.cangjie.test.CangJieLightPlatformCodeInsightFixtureTestCase
import org.cangnova.cangjie.test.CangJieStdlibLightProjectDescriptor
import com.intellij.testFramework.LightProjectDescriptor
import org.cangnova.cangjie.psi.CjClass
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjExtend
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.reflect.full.memberProperties
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class CangJiePostAnalysisSemanticHighlightingTest : CangJieLightPlatformCodeInsightFixtureTestCase() {
    // Option、String 与自定义类的 Analysis 语义依赖真实标准库输入。
    override fun getProjectDescriptor(): LightProjectDescriptor = CangJieStdlibLightProjectDescriptor.INSTANCE
    fun testEveryHighlightKeyHasAnEditableColorSettingsDescriptor() {
        val expectedKeys = CangJieHighlightingColors::class.memberProperties
            .map { property -> property.getter.call(CangJieHighlightingColors) as TextAttributesKey }
            .map(TextAttributesKey::getExternalName)
            .toSet()
        val configuredKeys = CangJieColorSettingsPage().attributeDescriptors
            .map { descriptor -> descriptor.key.externalName }
            .toSet()

        assertEquals(expectedKeys, configuredKeys)
    }

    fun testBuiltInSchemesOnlyContainKnownUniqueCangJieKeys() {
        val page = CangJieColorSettingsPage()
        val knownKeys = CangJieHighlightingColors::class.memberProperties
            .map { property -> property.getter.call(CangJieHighlightingColors) as TextAttributesKey }
            .map(TextAttributesKey::getExternalName)
            .toSet()
        val optionName = Regex("<option name=\"((?:CANGJIE|CDOC)_[A-Z0-9_]+)\">")

        for (schemeName in listOf("Default_CangJie.xml", "Darcula_CangJie.xml")) {
            val scheme = requireNotNull(page.javaClass.getResource("/colorScheme/$schemeName"))
                .openStream().bufferedReader(Charsets.UTF_8).use { reader -> reader.readText() }
            val configuredNames = optionName.findAll(scheme).map { match -> match.groupValues[1] }.toList()

            assertTrue(
                configuredNames.all { name -> name in knownKeys },
                "$schemeName contains scheme options without a current TextAttributesKey: $configuredNames",
            )
            assertEquals(
                configuredNames.size,
                configuredNames.toSet().size,
                "$schemeName must not define the same CangJie key more than once",
            )
        }
    }

    fun testBasicAndUserTypeReferencesHaveSeparatePreviewCategories() {
        val page = CangJieColorSettingsPage()
        val descriptors = page.attributeDescriptors.associateBy { descriptor -> descriptor.key.externalName }
        val userTypeDescriptor = descriptors.getValue(CangJieHighlightingColors.TYPE_REFERENCE.externalName)
        val basicTypeDescriptor = descriptors.getValue(CangJieHighlightingColors.BASIC_TYPE_REFERENCE.externalName)

        assertTrue(userTypeDescriptor.displayName.contains("Type references") ||
            userTypeDescriptor.displayName.contains("类型引用"))
        assertTrue(userTypeDescriptor.displayName.contains("User type reference") ||
            userTypeDescriptor.displayName.contains("用户类型引用"))
        assertTrue(basicTypeDescriptor.displayName.contains("Type references") ||
            basicTypeDescriptor.displayName.contains("类型引用"))
        assertTrue(basicTypeDescriptor.displayName.contains("Basic type reference") ||
            basicTypeDescriptor.displayName.contains("基本类型引用"))
        assertEquals(
            CangJieHighlightingColors.TYPE_REFERENCE,
            page.getAdditionalHighlightingTagToDescriptorMap()["USER_TYPE_REFERENCE"],
        )
        assertEquals(
            CangJieHighlightingColors.PROPERTY,
            page.getAdditionalHighlightingTagToDescriptorMap()["STATIC_PROPERTY"],
        )

        val preview = page.getDemoText()
        assertTrue(preview.contains("<USER_TYPE_REFERENCE>String</USER_TYPE_REFERENCE>"))
        assertFalse(preview.contains("<BASIC_TYPE_REFERENCE>String</BASIC_TYPE_REFERENCE>"))
        assertTrue(preview.contains("<LT_COLON><:</LT_COLON>"))
        assertFalse(preview.contains("<OPERATOR_SIGN><:</OPERATOR_SIGN>"))
        assertTrue(preview.contains("<STATIC_PROPERTY>sharedTitle</STATIC_PROPERTY>"))
        assertTrue(preview.contains("<EXTENSION_PROPERTY>displayName</EXTENSION_PROPERTY>"))
        assertTrue(preview.contains("<MACRO_DECLARATION>Identity</MACRO_DECLARATION>"))
        assertTrue(preview.contains("@<MACRO_CALL>Identity</MACRO_CALL>"))
        assertTrue(preview.contains("| <ENUM_CONSTRUCTOR>RED</ENUM_CONSTRUCTOR>"))
        assertFalse(preview.contains("<ENUM_CONSTRUCTOR>RED</ENUM_CONSTRUCTOR><COMMA>,"))
        assertTrue(preview.contains("<MACRO_ESCAPE>\\@</MACRO_ESCAPE>"))
        assertTrue(preview.contains("<SAFE_ACCESS>?</SAFE_ACCESS>"))
        assertTrue(preview.contains("<INSTANCE_VARIABLE><MUTABLE_VARIABLE>itemStorage</MUTABLE_VARIABLE></INSTANCE_VARIABLE>"))
        assertFalse(preview.contains("BACKING_FIELD_VARIABLE"))
        assertTrue(preview.contains("<FUNCTION_CALL>localHelper</FUNCTION_CALL>"))
        assertTrue(preview.contains("<KEYWORD>init</KEYWORD>"))
        assertTrue(preview.contains("<KEYWORD>main</KEYWORD>"))
        assertTrue(preview.contains("<BAD_CHARACTER>§</BAD_CHARACTER>"))
        assertTrue(preview.contains("<CDOC_LINK><RESOLVED_TO_ERROR>MissingDocumentationTarget"))
        assertFalse(preview.contains("<BAD_CHARACTER>@</BAD_CHARACTER>"))
        assertFalse(preview.contains("<FUNCTION_DECLARATION>init</FUNCTION_DECLARATION>"))

        val previewTags = Regex("""<([A-Z][A-Z0-9_]*)>""").findAll(preview)
            .map { match -> match.groupValues[1] }
            .distinct()
        val tagMap = page.getAdditionalHighlightingTagToDescriptorMap()
        val configuredExternalNames = descriptors.keys
        previewTags.forEach { tag ->
            val key = requireNotNull(tagMap[tag]) { "Preview tag <$tag> has no TextAttributesKey mapping" }
            assertTrue(
                key.externalName in configuredExternalNames,
                "Preview tag <$tag> maps to an undescribed color key ${key.externalName}",
            )
        }
        val previewExternalNames = previewTags.mapNotNull { tag -> tagMap[tag]?.externalName }.toSet()
        assertEquals(
            configuredExternalNames,
            previewExternalNames,
            "Every configurable color key must be represented by a tagged example in the preview",
        )

        fun colorScheme(name: String): String = requireNotNull(
            page.javaClass.getResource("/colorScheme/$name"),
        ).openStream().bufferedReader(Charsets.UTF_8).use { reader -> reader.readText() }

        assertTrue(
            colorScheme("Default_CangJie.xml").contains("""<option name="CANGJIE_BASIC_TYPE_REFERENCE">"""),
            "Default scheme must define a basic-type color instead of relying on the user-type fallback",
        )
        assertTrue(
            colorScheme("Darcula_CangJie.xml").contains("""<option name="CANGJIE_BASIC_TYPE_REFERENCE">"""),
            "Darcula scheme must define a basic-type color instead of relying on the user-type fallback",
        )
    }

    fun testMacroDeclarationAndEscapeTokensUseTheirBoundCategories() {
        configureCangJieByText(
            """
            macro package demo_macros
            import std.ast.*

            public macro Identity(input: Tokens): Tokens { return input }
            """.trimIndent(),
        )

        val declarationSource = myFixture.file.text
        assertHighlightAt(
            myFixture.doHighlighting(),
            declarationSource,
            "Identity",
            "public macro Identity",
            CangJieHighlightInfoTypeSemanticNames.MACRO_DECLARATION,
        )

        configureCangJieByText(
            """
            func escapedMacroInput(): Unit {
                @MissingMacro(\@)
            }
            """.trimIndent(),
        )
        val escapeSource = myFixture.file.text
        assertHighlightAt(
            myFixture.doHighlighting(),
            escapeSource,
            "\\@",
            "@MissingMacro(\\@)",
            CangJieHighlightInfoTypeSemanticNames.MACRO_ESCAPE,
        )
    }

    fun testLambdaAndOptionalChainSyntaxUseTheirDedicatedCategories() {
        configureCangJieByText(
            """
            class SafeTarget {
                prop title: String { get() { return "title" } }
            }

            func sample(target: ?SafeTarget): ?String {
                let mapper = { value: Int64 => value }
                return target?.title
            }
            """.trimIndent(),
        )

        val source = myFixture.file.text
        val highlights = myFixture.doHighlighting()
        assertHighlightAt(
            highlights,
            source,
            "{",
            "let mapper = { value:",
            CangJieHighlightInfoTypeSemanticNames.FUNCTION_LITERAL_BRACES_AND_ARROW,
        )
        assertHighlightAt(
            highlights,
            source,
            "=>",
            "value: Int64 => value",
            CangJieHighlightInfoTypeSemanticNames.FUNCTION_LITERAL_BRACES_AND_ARROW,
        )
        assertHighlightAt(
            highlights,
            source,
            "}",
            "value: Int64 => value }",
            CangJieHighlightInfoTypeSemanticNames.FUNCTION_LITERAL_BRACES_AND_ARROW,
        )
        assertHighlightAt(
            highlights,
            source,
            "?",
            "target?.title",
            CangJieHighlightInfoTypeSemanticNames.SAFE_ACCESS,
        )
    }

    @OptIn(CompilerConfiguration.Internals::class)
    fun testResolvedAnnotationAndMacroCallsUseDedicatedColors() {
        val macroProject = project
        val previousEnvironments = MacroSemanticExpansionEnvironment.getInstances(macroProject)
        assertTrue(previousEnvironments.isEmpty(), "IDE base 测试宿主不得携带上一个用例的宏环境")
        val requestedModules = ConcurrentHashMap.newKeySet<CaSourceModule>()
        val environmentLifetime = Disposer.newDisposable("macro semantic highlighting environment")
        Disposer.register(testRootDisposable, environmentLifetime)
        val macroService = MacroSemanticExpansionService.getInstance(macroProject)
        val macroResolutionFinished = CountDownLatch(1)
        val highlightedFile = AtomicReference<CjFile?>()
        val routing = AtomicReference<Pair<List<FinalMacroSurfaceDecision>, MacroResolutionContext>?>()
        val macroEngine = object : MacroSemanticExpansionEngine by MacroSemanticExpansionEngine.Unavailable {
            override fun prepareArtifacts(
                configuration: CompilerConfiguration,
                classifications: List<org.cangnova.cangjie.cfir.resolve.providers.macro.MacroDemandClassification>,
            ): MacroExpansionArtifactPreparation = MacroExpansionArtifactPreparation(
                definitions = listOf(
                    MacroDefinitionEntry(
                        packageFqName = FqName("sample.macros"),
                        name = Name.identifier("MakeInt64"),
                        source = MacroDefinitionEntry.Source.MACRO_ARTIFACT,
                        supportsPlainAttrOverload = true,
                    ),
                ),
            )

            override fun expand(
                pre: PreMacroRawBuildResult,
                context: MacroResolutionContext,
                classification: MacroDemandClassification,
                configuration: CompilerConfiguration,
                diagnostics: List<MacroConstructionDiagnostic>,
                mode: MacroConstructionService.Mode,
            ): MacroConstructionResult {
                // 记录正式构造器的分类与 import 绑定，不在测试里制造宏类别或高亮结果。
                if (pre.files.any { it.sourceFileIdentity === highlightedFile.get() }) {
                    routing.set(classification.finalDecisions to context)
                }
                return MacroSemanticExpansionEngine.Unavailable.expand(
                    pre, context, classification, configuration, diagnostics, mode,
                )
            }
        }
        val environment = object : MacroSemanticExpansionEnvironment {
            override fun sdk(module: org.cangnova.cangjie.analysis.api.projectStructure.CaSourceModule): SdkHandle? = null
            override fun roots(module: org.cangnova.cangjie.analysis.api.projectStructure.CaSourceModule): ModuleRoots =
                ModuleRoots(emptyList(), emptyList())

            override fun revision(module: org.cangnova.cangjie.analysis.api.projectStructure.CaSourceModule): MacroExpansionRevision {
                // 保存真实请求模块，移除测试环境后等待其构造结束并退役测试路由。
                requestedModules.add(module)
                return MacroExpansionRevision(
                    module.moduleDescription,
                    PsiModificationTracker.getInstance(macroProject).modificationCount,
                    ProjectRootManager.getInstance(macroProject).modificationCount,
                    0,
                    null,
                )
            }

            // 与正式 IntelliJ 宿主相同：每个 PSI 阶段使用短读动作，宏执行仍留在读锁之外。
            override fun readAccess(): MacroConstructionReadAccess = object : MacroConstructionReadAccess {
                override fun <T> compute(action: () -> T): T = ReadAction.compute<T, RuntimeException> { action() }
            }
            override fun barrier(): MacroExpansionBarrier = IntelliJTestMacroExpansionBarrier
            override fun compilerConfiguration(
                module: org.cangnova.cangjie.analysis.api.projectStructure.CaSourceModule,
                roots: ModuleRoots,
                sdk: SdkHandle?,
            ): CompilerConfiguration = CompilerConfiguration()

            override fun installFragmentParser(
                module: org.cangnova.cangjie.analysis.api.projectStructure.CaSourceModule,
                configuration: CompilerConfiguration,
            ) = Unit

            override fun engine(): MacroSemanticExpansionEngine = macroEngine
            override fun externalMacroPackages(
                module: org.cangnova.cangjie.analysis.api.projectStructure.CaSourceModule,
            ): Set<FqName> = setOf(FqName("sample.macros"))

            override fun onConstructionStarted(
                session: org.cangnova.cangjie.analysis.low.level.api.cfir.sessions.LLCfirResolvableModuleSession,
            ) = Unit

            override fun onPublished(
                session: org.cangnova.cangjie.analysis.low.level.api.cfir.sessions.LLCfirResolvableModuleSession,
                files: Set<com.intellij.openapi.vfs.VirtualFile>,
            ) {
                if (routing.get() != null) macroResolutionFinished.countDown()
            }

            override fun onAbandoned(
                session: org.cangnova.cangjie.analysis.low.level.api.cfir.sessions.LLCfirResolvableModuleSession,
                outcome: MacroExpansionOutcome,
            ) {
                if (routing.get() != null) macroResolutionFinished.countDown()
            }
        }
        macroProject.extensionArea.getExtensionPoint(MacroSemanticExpansionEnvironment.extensionPointName)
            .registerExtension(environment, environmentLifetime)
        assertSame(environment, MacroSemanticExpansionEnvironment.getInstance(macroProject))
        try {
            myFixture.addFileToProject(
                "macros.cj",
                """
                macro package sample.macros
                import std.ast.*

                public macro MakeInt64(input: Tokens): Tokens {
                    return quote(41)
                }
                """.trimIndent(),
            )
            myFixture.addFileToProject(
                "sample/annotations/VersionTag.cj",
                """
                package sample.version

                @Annotation[target: [Parameter]]
                public class VersionTag {
                    public const init(code!: String) {}
                }
                """.trimIndent(),
            )
            configureCangJieByText(
                """
                import sample.macros.MakeInt64
                import sample.version.VersionTag

                class UserText {}

                @Deprecated[message: "legacy API"]
                func deprecatedApi(): Int64 { return 0 }

                func parameterAnnotation(@Deprecated[message: "parameter API"] value: Int64): Int64 { return value }
                func customAnnotation(@VersionTag[code: "1.0"] value: Int64): Int64 { return value }

                func consume(message: UserText): Unit {}
                func ordinaryNamedArgument(): Unit { consume(message: "ordinary") }

                func macroCall(): Int64 { return @MakeInt64() }

                func unresolvedAnnotation(@MissingAnnotation[message: "unresolved"] value: Int64): Int64 { return value }

                func unresolvedMacro(): Unit { @MissingMacro() }
                """.trimIndent(),
            )

            val source = myFixture.file.text
            highlightedFile.set(myFixture.file as CjFile)
            val module = allowAnalysisOnEdt {
                analyze(myFixture.file as CjFile) { assertIs<CaSourceModule>(useSiteModule) }
            }
            myFixture.doHighlighting()
            // 后台构造通过 EDT 写动作发布；等待时必须派发该动作，遵守生产发布协议。
            if (ApplicationManager.getApplication().isDispatchThread) {
                PlatformTestUtil.waitWithEventsDispatching(
                    { "Waiting for macro semantic routing and publication" },
                    { macroResolutionFinished.count == 0L },
                    30,
                )
            } else {
                macroResolutionFinished.await(30, TimeUnit.SECONDS)
            }
            val routingFinished = macroResolutionFinished.count == 0L
            if (!routingFinished) {
                // 保存超时瞬间的真实工作线程，不能用延长等待或人工回调代替构造完成。
                Thread.getAllStackTraces().entries.sortedBy { it.key.name }.forEach { (thread, stack) ->
                    println("MACRO_ROUTING_TIMEOUT thread=${thread.name} state=${thread.state}\n" +
                        stack.joinToString("\n") { "    $it" })
                }
            }
            assertTrue(
                routingFinished,
                "Macro semantic routing must finish before recoloring calls. " +
                    "module=${module.moduleDescription}, metrics=${macroService.metrics(module)}, " +
                    "requested=${requestedModules.map { it.moduleDescription }}, routed=${routing.get() != null}",
            )
            macroService.awaitIdle(module)
            val highlights = myFixture.doHighlighting()
            val file = myFixture.file as CjFile
            val macroCall = PsiTreeUtil.findChildrenOfType(file, CjMacroExpression::class.java)
                .single { it.text == "@MakeInt64()" }
            val (decisions, context) = assertNotNull(routing.get())
            val decision = decisions.single { it.surface.sourceRange?.startOffset == macroCall.textRange.startOffset }
            val resolved = assertIs<MacroResolution.Resolved>(decision.resolution)
            assertEquals(FqName("sample.macros.MakeInt64"), resolved.entry.fqName)
            assertEquals(MacroDefinitionEntry.Source.MACRO_ARTIFACT, resolved.entry.source)
            assertEquals(macroCall.textRange.endOffset, decision.surface.sourceRange?.endOffset)
            assertTrue(context.resolvesUniquelyTo(decision.surface, resolved.entry))
            assertEquals(MacroExpansionOutcome.FAILED, macroService.metrics(module).lastOutcome)
            assertEquals(MacroInvocationSemanticKind.MACRO, macroService.invocationKind(macroCall))
            assertTrue(HighlightVisitor.EP_HIGHLIGHT_VISITOR.getExtensionList(macroProject).any {
                it is CangJieSemanticHighlightingVisitor
            })

            assertHighlightAt(
                highlights,
                source,
                "Deprecated",
                "@Deprecated[message:",
                CangJieHighlightInfoTypeSemanticNames.ANNOTATION,
            )
            assertHighlightAt(
                highlights,
                source,
                "message",
                "@Deprecated[message:",
                CangJieHighlightInfoTypeSemanticNames.ANNOTATION_ATTRIBUTE_NAME_ATTRIBUTES,
            )
            assertHighlightAt(
                highlights,
                source,
                "VersionTag",
                "customAnnotation(@VersionTag[code:",
                CangJieHighlightInfoTypeSemanticNames.ANNOTATION,
            )
            assertNoHighlightAt(
                highlights,
                source,
                "VersionTag",
                "customAnnotation(@VersionTag[code:",
                CangJieHighlightInfoTypeSemanticNames.CLASS_CONSTRUCTOR_CALL,
            )
            assertHighlightAt(
                highlights,
                source,
                "code",
                "customAnnotation(@VersionTag[code:",
                CangJieHighlightInfoTypeSemanticNames.ANNOTATION_ATTRIBUTE_NAME_ATTRIBUTES,
            )
            assertHighlightAt(
                highlights,
                source,
                "message",
                "parameterAnnotation(@Deprecated[message:",
                CangJieHighlightInfoTypeSemanticNames.ANNOTATION_ATTRIBUTE_NAME_ATTRIBUTES,
            )
            assertHighlightAt(
                highlights,
                source,
                "message",
                "ordinaryNamedArgument(): Unit { consume(message:",
                CangJieHighlightInfoTypeSemanticNames.NAMED_ARGUMENT,
            )
            assertHighlightAt(
                highlights,
                source,
                "UserText",
                "func consume(message: UserText)",
                CangJieHighlightInfoTypeSemanticNames.TYPE_REFERENCE,
            )
            assertNoHighlightAt(
                highlights,
                source,
                "UserText",
                "func consume(message: UserText)",
                CangJieHighlightInfoTypeSemanticNames.STRUCT,
            )
            assertNoHighlightAt(
                highlights,
                source,
                "UserText",
                "func consume(message: UserText)",
                CangJieHighlightInfoTypeSemanticNames.BASIC_TYPE_REFERENCE,
            )
            assertNoHighlightAt(
                highlights,
                source,
                "message",
                "ordinaryNamedArgument(): Unit { consume(message:",
                CangJieHighlightInfoTypeSemanticNames.ANNOTATION_ATTRIBUTE_NAME_ATTRIBUTES,
            )
            assertHighlightAt(
                highlights,
                source,
                "MakeInt64",
                "return @MakeInt64()",
                CangJieHighlightInfoTypeSemanticNames.MACRO_CALL,
            )
            assertNoHighlightAt(
                highlights,
                source,
                "MissingAnnotation",
                "unresolvedAnnotation(@MissingAnnotation[message:",
                CangJieHighlightInfoTypeSemanticNames.ANNOTATION,
            )
            assertNoHighlightAt(
                highlights,
                source,
                "message",
                "unresolvedAnnotation(@MissingAnnotation[message:",
                CangJieHighlightInfoTypeSemanticNames.ANNOTATION_ATTRIBUTE_NAME_ATTRIBUTES,
            )
            assertNoHighlightAt(
                highlights,
                source,
                "MissingMacro",
                "@MissingMacro()",
                CangJieHighlightInfoTypeSemanticNames.MACRO_CALL,
            )
        } finally {
            // 扩展先退出项目查找，再等待实际请求结束；下一用例不能继续消费本测试路由。
            Disposer.dispose(environmentLifetime)
            requestedModules.forEach { requestedModule ->
                macroService.awaitIdle(requestedModule)
                macroService.invalidate(requestedModule)
            }
        }
        assertEquals(previousEnvironments, MacroSemanticExpansionEnvironment.getInstances(macroProject))

        // 在同一 light project、同一源码与调用范围重新高亮，验证环境不会跨用例存活。
        val sourceAfterRemoval = requireNotNull(highlightedFile.get()).text
        configureCangJieByText(sourceAfterRemoval)
        assertNoHighlightAt(
            myFixture.doHighlighting(),
            sourceAfterRemoval,
            "MakeInt64",
            "return @MakeInt64()",
            CangJieHighlightInfoTypeSemanticNames.MACRO_CALL,
        )
    }

    fun testResolvedTypesReferencesCallsAndNamedArgumentsUseAnalysisSemantics() {
        configureCangJieByText(
            """
            interface SemanticMarker {
                func markerAmount(): Int64
            }

            abstract class SemanticAbstract {
            }

            class SemanticClass <: SemanticMarker {
                var amount: Int64 = 1

                public override func markerAmount(): Int64 {
                    return amount
                }
            }

            struct SemanticStruct {
                let amount: Int64 = 2
            }

            struct SemanticOperator {
                public operator func +(right: SemanticOperator): SemanticOperator {
                    return right
                }
            }

            func verifyOperatorHighlighting(): SemanticOperator {
                return SemanticOperator() + SemanticOperator()
            }

            enum SemanticEnum {
                Red | Blue
            }

            type SemanticAlias = SemanticClass

            func topLevel(value: Int64): Int64 {
                return value
            }

            func identity<T>(value: T): T {
                return value
            }

            class SemanticHolder {
                private var field: Int64 = 3
                public static var staticField: Int64 = 4

                public static func staticMember(): Int64 {
                    return staticField
                }

                public mut static prop staticWritable: Int64 {
                    get() { return staticField }
                    set(v) { staticField = v }
                }

                public mut prop writable: Int64 {
                    get() { return field }
                    set(v) { field = v }
                }

                public prop callable: (Int64) -> Int64 {
                    get() { return topLevel }
                }

                public func member(parameter: Int64): Int64 {
                    return field + writable + parameter
                }
            }

            extend SemanticHolder {
                public prop extensionValue: Int64 {
                    get() { return writable }
                }

                public func extended(): Int64 {
                    return writable
                }
            }

            func consume(value: SemanticMarker): Int64 {
                return value.markerAmount()
            }

            func consumeAbstract(value: SemanticAbstract): Int64 {
                return 0
            }

            func verifySemanticHighlighting(): Int64 {
                let callback: (Int64) -> Int64 = topLevel
                let fromFunctionValue = callback(1)
                let holder = SemanticHolder()
                let fromPropertyFunctionValue = holder.callable(1)
                let fromStatic = SemanticHolder.staticMember()
                let fromStaticField = SemanticHolder.staticField
                let fromStaticProperty = SemanticHolder.staticWritable
                let fromMember = holder.member(topLevel(fromFunctionValue))
                let fromExtension = holder.extended()
                let fromExtensionProperty = holder.extensionValue
                var localMutable = 1
                let localImmutable = localMutable
                let classValue: SemanticAlias = SemanticClass()
                let structValue: SemanticStruct = SemanticStruct()
                let enumValue = SemanticEnum.Red
                let enumScore = match (enumValue) {
                    case Red => 1
                    case Blue => 2
                }
                let genericValue = identity<SemanticClass>(value: classValue)
                let markerValue: SemanticMarker = classValue
                let namedArgumentValue = consume(value: markerValue)
                return fromPropertyFunctionValue + fromStatic + fromStaticField + fromStaticProperty + fromMember + fromExtension + fromExtensionProperty + localImmutable + enumScore +
                    genericValue.amount + structValue.amount + namedArgumentValue
            }
            """.trimIndent(),
        )

        val source = myFixture.file.text
        val highlights = myFixture.doHighlighting()

        assertHighlightAt(
            highlights,
            source,
            "callback",
            "let fromFunctionValue = callback(1)",
            CangJieHighlightInfoTypeSemanticNames.VARIABLE_AS_FUNCTION_CALL,
        )
        assertHighlightAt(
            highlights,
            source,
            "callback",
            "let fromFunctionValue = callback(1)",
            CangJieHighlightInfoTypeSemanticNames.LOCAL_VARIABLE,
        )
        assertHighlightAt(
            highlights, source, "callback", "let callback: (Int64) -> Int64 = topLevel",
            CangJieHighlightInfoTypeSemanticNames.LOCAL_VARIABLE,
        )
        assertHighlightAt(
            highlights,
            source,
            "callable",
            "let fromPropertyFunctionValue = holder.callable(1)",
            CangJieHighlightInfoTypeSemanticNames.INSTANCE_PROPERTY_CUSTOM_PROPERTY_DECLARATION,
        )
        assertHighlightAt(
            highlights,
            source,
            "topLevel",
            "topLevel(fromFunctionValue)",
            CangJieHighlightInfoTypeSemanticNames.PACKAGE_FUNCTION_CALL,
        )
        assertHighlightAt(
            highlights,
            source,
            "member",
            "holder.member(topLevel(",
            CangJieHighlightInfoTypeSemanticNames.INSTANCE_FUNCTION_CALL,
        )
        assertHighlightAt(
            highlights,
            source,
            "staticMember",
            "SemanticHolder.staticMember()",
            CangJieHighlightInfoTypeSemanticNames.STATIC_FUNCTION_CALL,
        )
        assertHighlightAt(
            highlights,
            source,
            "staticField",
            "public static var staticField",
            CangJieHighlightInfoTypeSemanticNames.STATIC_VARIABLE,
        )
        assertHighlightAt(
            highlights,
            source,
            "staticWritable",
            "public mut static prop staticWritable",
            CangJieHighlightInfoTypeSemanticNames.STATIC_PROPERTY_CUSTOM_PROPERTY_DECLARATION,
        )
        assertHighlightAt(
            highlights,
            source,
            "extended",
            "holder.extended()",
            CangJieHighlightInfoTypeSemanticNames.EXTENSION_FUNCTION_CALL,
        )
        assertHighlightAt(
            highlights,
            source,
            "+",
            "return SemanticOperator() + SemanticOperator()",
            CangJieHighlightInfoTypeSemanticNames.INSTANCE_FUNCTION_CALL,
        )
        assertHighlightAt(
            highlights,
            source,
            "SemanticClass",
            "let classValue: SemanticAlias = SemanticClass()",
            CangJieHighlightInfoTypeSemanticNames.CLASS_CONSTRUCTOR_CALL,
        )
        assertHighlightAt(
            highlights,
            source,
            "SemanticStruct",
            "= SemanticStruct()",
            CangJieHighlightInfoTypeSemanticNames.STRUCT_CONSTRUCTOR_CALL,
        )
        assertHighlightAt(
            highlights,
            source,
            "SemanticClass",
            "type SemanticAlias = SemanticClass",
            CangJieHighlightInfoTypeSemanticNames.TYPE_REFERENCE,
        )
        assertHighlightAt(
            highlights,
            source,
            "SemanticAlias",
            "let classValue: SemanticAlias",
            CangJieHighlightInfoTypeSemanticNames.TYPE_REFERENCE,
        )
        assertHighlightAt(
            highlights,
            source,
            "SemanticMarker",
            "value: SemanticMarker",
            CangJieHighlightInfoTypeSemanticNames.TYPE_REFERENCE,
        )
        assertHighlightAt(
            highlights,
            source,
            "SemanticAbstract",
            "value: SemanticAbstract",
            CangJieHighlightInfoTypeSemanticNames.TYPE_REFERENCE,
        )
        assertHighlightAt(
            highlights,
            source,
            "SemanticStruct",
            "let structValue: SemanticStruct",
            CangJieHighlightInfoTypeSemanticNames.TYPE_REFERENCE,
        )
        assertHighlightAt(
            highlights,
            source,
            "Int64",
            "func topLevel(value: Int64)",
            CangJieHighlightInfoTypeSemanticNames.BASIC_TYPE_REFERENCE,
        )
        assertHighlightAt(
            highlights,
            source,
            "T",
            "value: T): T",
            CangJieHighlightInfoTypeSemanticNames.TYPE_PARAMETER,
        )
        assertHighlightAt(
            highlights,
            source,
            "Red",
            "let enumValue = SemanticEnum.Red",
            CangJieHighlightInfoTypeSemanticNames.ENUM_CONSTRUCTOR,
        )
        assertHighlightAt(
            highlights,
            source,
            "field",
            "return field + writable + parameter",
            CangJieHighlightInfoTypeSemanticNames.INSTANCE_VARIABLE,
        )
        assertHighlightAt(
            highlights,
            source,
            "staticField",
            "let fromStaticField = SemanticHolder.staticField",
            CangJieHighlightInfoTypeSemanticNames.STATIC_VARIABLE,
        )
        assertHighlightAt(
            highlights,
            source,
            "staticWritable",
            "let fromStaticProperty = SemanticHolder.staticWritable",
            CangJieHighlightInfoTypeSemanticNames.STATIC_PROPERTY_CUSTOM_PROPERTY_DECLARATION,
        )
        assertHighlightAt(
            highlights,
            source,
            "field",
            "set(v) { field = v }",
            CangJieHighlightInfoTypeSemanticNames.INSTANCE_VARIABLE,
        )
        assertHighlightAt(
            highlights,
            source,
            "amount",
            "structValue.amount",
            CangJieHighlightInfoTypeSemanticNames.INSTANCE_VARIABLE,
        )
        assertHighlightAt(
            highlights,
            source,
            "writable",
            "return field + writable + parameter",
            CangJieHighlightInfoTypeSemanticNames.INSTANCE_PROPERTY_CUSTOM_PROPERTY_DECLARATION,
        )
        assertHighlightAt(
            highlights,
            source,
            "writable",
            "return field + writable + parameter",
            CangJieHighlightInfoTypeSemanticNames.MUTABLE_PROPERTY,
        )
        assertHighlightAt(
            highlights,
            source,
            "extensionValue",
            "holder.extensionValue",
            CangJieHighlightInfoTypeSemanticNames.EXTENSION_PROPERTY,
        )
        assertHighlightAt(
            highlights,
            source,
            "value",
            "let namedArgumentValue = consume(value:",
            CangJieHighlightInfoTypeSemanticNames.NAMED_ARGUMENT,
        )
        assertHighlightAt(
            highlights,
            source,
            "fromFunctionValue",
            "topLevel(fromFunctionValue)",
            CangJieHighlightInfoTypeSemanticNames.LOCAL_VARIABLE,
        )
        assertHighlightAt(
            highlights,
            source,
            "localMutable",
            "let localImmutable = localMutable",
            CangJieHighlightInfoTypeSemanticNames.MUTABLE_VARIABLE,
        )
        assertHighlightAt(
            highlights,
            source,
            "localMutable",
            "let localImmutable = localMutable",
            CangJieHighlightInfoTypeSemanticNames.LOCAL_VARIABLE,
        )
        assertHighlightAt(
            highlights,
            source,
            "value",
            "return value",
            CangJieHighlightInfoTypeSemanticNames.PARAMETER,
        )
    }

    fun testUnresolvedTypesDoNotReceiveResolvedTypeColors() {
        configureCangJieByText(
            """
            func unresolved(value: MissingSemanticType): Int64 {
                return 0
            }
            """.trimIndent(),
        )

        val source = myFixture.file.text
        val tokenOffset = source.indexOf("MissingSemanticType")
        val tokenEnd = tokenOffset + "MissingSemanticType".length
        val resolvedTypeColors = setOf(
            CangJieHighlightInfoTypeSemanticNames.ABSTRACT_CLASS,
            CangJieHighlightInfoTypeSemanticNames.CLASS,
            CangJieHighlightInfoTypeSemanticNames.ENUM,
            CangJieHighlightInfoTypeSemanticNames.INTERFACE,
            CangJieHighlightInfoTypeSemanticNames.STRUCT,
            CangJieHighlightInfoTypeSemanticNames.TYPE_ALIAS,
            CangJieHighlightInfoTypeSemanticNames.TYPE_PARAMETER,
            CangJieHighlightInfoTypeSemanticNames.TYPE_REFERENCE,
            CangJieHighlightInfoTypeSemanticNames.BASIC_TYPE_REFERENCE,
        )

        assertTrue(
            myFixture.doHighlighting().none { highlight ->
                highlight.actualStartOffset == tokenOffset &&
                    highlight.actualEndOffset == tokenEnd &&
                    highlight.type in resolvedTypeColors
            },
            "An unresolved type name must not receive a resolved semantic type category.",
        )
    }

    fun testAmbiguousConstructorCallsDoNotReceiveResolvedCallColors() {
        configureCangJieByText(
            """
            class AmbiguousBox {
                init(value: Int64, left!: Int64 = 0) {}
                init(value: Int64, right!: Int64 = 0) {}
            }

            func ambiguousCall(): Unit {
                let _ = AmbiguousBox(1)
            }
            """.trimIndent(),
        )

        val source = myFixture.file.text
        val context = "let _ = AmbiguousBox(1)"
        val contextOffset = source.indexOf(context)
        val tokenOffset = source.indexOf("AmbiguousBox", contextOffset)
        val tokenEnd = tokenOffset + "AmbiguousBox".length
        val resolvedCallColors = setOf(
            CangJieHighlightInfoTypeSemanticNames.CLASS,
            CangJieHighlightInfoTypeSemanticNames.CONSTRUCTOR_CALL,
            CangJieHighlightInfoTypeSemanticNames.CLASS_CONSTRUCTOR_CALL,
            CangJieHighlightInfoTypeSemanticNames.STRUCT_CONSTRUCTOR_CALL,
            CangJieHighlightInfoTypeSemanticNames.STRUCT,
        )

        assertFalse(
            myFixture.doHighlighting().any { highlight ->
                highlight.actualStartOffset == tokenOffset &&
                    highlight.actualEndOffset == tokenEnd &&
                    highlight.type in resolvedCallColors
            },
            "An ambiguous constructor candidate must not receive a successful call color.",
        )
    }

    fun testPatternBindingsRetainScopeAndMutabilityColors() {
        configureCangJieByText(
            """
            let globalReadOnly: Int64 = 1
            var globalMutable: Int64 = 2

            func readBindings(): Int64 {
                let (first, second) = (globalReadOnly, globalMutable)
                var localMutable: Int64 = first
                return localMutable + second
            }
            """.trimIndent(),
        )
        val source = myFixture.file.text
        val highlights = myFixture.doHighlighting()
        assertHighlightAt(
            highlights, source, "globalReadOnly", "= (globalReadOnly, globalMutable)",
            CangJieHighlightInfoTypeSemanticNames.PACKAGE_VARIABLE,
        )
        assertNoHighlightAt(
            highlights, source, "globalReadOnly", "= (globalReadOnly, globalMutable)",
            CangJieHighlightInfoTypeSemanticNames.MUTABLE_VARIABLE,
        )
        assertHighlightAt(
            highlights, source, "globalMutable", "= (globalReadOnly, globalMutable)",
            CangJieHighlightInfoTypeSemanticNames.PACKAGE_VARIABLE,
        )
        assertHighlightAt(
            highlights, source, "globalMutable", "= (globalReadOnly, globalMutable)",
            CangJieHighlightInfoTypeSemanticNames.MUTABLE_VARIABLE,
        )
        assertHighlightAt(
            highlights, source, "first", "var localMutable: Int64 = first",
            CangJieHighlightInfoTypeSemanticNames.LOCAL_VARIABLE,
        )
        assertHighlightAt(
            highlights, source, "localMutable", "return localMutable + second",
            CangJieHighlightInfoTypeSemanticNames.LOCAL_VARIABLE,
        )
        assertHighlightAt(
            highlights, source, "localMutable", "return localMutable + second",
            CangJieHighlightInfoTypeSemanticNames.MUTABLE_VARIABLE,
        )
        assertHighlightAt(
            highlights, source, "second", "return localMutable + second",
            CangJieHighlightInfoTypeSemanticNames.LOCAL_VARIABLE,
        )
        assertNoHighlightAt(
            highlights, source, "second", "return localMutable + second",
            CangJieHighlightInfoTypeSemanticNames.MUTABLE_VARIABLE,
        )
    }

    /** 官方确认的同一组合源码覆盖 enum payload、类型绑定、bare binder 及两个非绑定分支。 */
    fun testPatternKindsKeepBindingColorsAndExcludeNonBinders() {
        configureCangJieByText(
            """
            package test.patterns.colors
            
            enum Parcel<T> { | Packet(T, (Bool, Int64)) }
            let Packet(globalSerial, (globalFlag, globalTail)) = Parcel<Int64>.Packet(1, (true, 2))
            
            enum Choice { | Ready | Payload(Int64, (Bool, Int64)) }
            
            func unwrap(value: Choice): Int64 {
                return match (value) {
                    case Payload(serial, (flag, tail)) => if (flag) { serial + tail } else { serial - tail }
                    case Ready => globalSerial + globalTail
                }
            }
            
            func typed(value: Int64): Int64 {
                return match (value) {
                    case narrowed: Int64 => narrowed
                }
            }
            
            func bare(value: Int64): Int64 {
                return match (value) {
                    case captured => captured
                }
            }
            
            func ignored(value: Int64): Int64 {
                return match (value) {
                    case _: Int64 => 0
                }
            }
            
            main() {
                let selected = if (globalFlag) { Payload(1, (true, 2)) } else { Ready }
                println(unwrap(selected) + typed(3) + bare(4) + ignored(5))
            }
            """.trimIndent(),
        )
        val source = myFixture.file.text
        val highlights = myFixture.doHighlighting()
        val globalBindings = listOf(
            "globalSerial" to "let Packet(globalSerial, (globalFlag, globalTail))",
            "globalFlag" to "let Packet(globalSerial, (globalFlag, globalTail))",
            "globalTail" to "let Packet(globalSerial, (globalFlag, globalTail))",
            "globalSerial" to "case Ready => globalSerial + globalTail",
            "globalTail" to "case Ready => globalSerial + globalTail",
            "globalFlag" to "if (globalFlag)",
        )
        globalBindings.forEach { (token, context) ->
            assertHighlightAt(highlights, source, token, context, CangJieHighlightInfoTypeSemanticNames.PACKAGE_VARIABLE)
            assertNoHighlightAt(highlights, source, token, context, CangJieHighlightInfoTypeSemanticNames.MUTABLE_VARIABLE)
            assertNoHighlightAt(highlights, source, token, context, CangJieHighlightInfoTypeSemanticNames.LOCAL_VARIABLE)
        }
        val localBindings = listOf(
            "serial" to "case Payload(serial, (flag, tail))",
            "flag" to "case Payload(serial, (flag, tail))",
            "tail" to "case Payload(serial, (flag, tail))",
            "flag" to "if (flag)",
            "serial" to "{ serial + tail }",
            "tail" to "{ serial + tail }",
            "serial" to "{ serial - tail }",
            "tail" to "{ serial - tail }",
            "narrowed" to "case narrowed: Int64 =>",
            "narrowed" to "=> narrowed",
            "captured" to "case captured =>",
            "captured" to "=> captured",
        )
        localBindings.forEach { (token, context) ->
            assertHighlightAt(highlights, source, token, context, CangJieHighlightInfoTypeSemanticNames.LOCAL_VARIABLE)
            assertNoHighlightAt(highlights, source, token, context, CangJieHighlightInfoTypeSemanticNames.MUTABLE_VARIABLE)
            assertNoHighlightAt(highlights, source, token, context, CangJieHighlightInfoTypeSemanticNames.PACKAGE_VARIABLE)
        }
        val constructors = listOf(
            "Packet" to "| Packet(T, (Bool, Int64))",
            "Packet" to "let Packet(",
            "Packet" to "Parcel<Int64>.Packet(1, (true, 2))",
            "Ready" to "enum Choice { | Ready |",
            "Payload" to "| Payload(Int64, (Bool, Int64))",
            "Payload" to "case Payload(",
            "Ready" to "case Ready =>",
            "Payload" to "{ Payload(1, (true, 2)) }",
            "Ready" to "else { Ready }",
        )
        constructors.forEach { (token, context) ->
            assertHighlightAt(highlights, source, token, context, CangJieHighlightInfoTypeSemanticNames.ENUM_CONSTRUCTOR)
        }
        val nonBindings = constructors + listOf(
            "_" to "case _: Int64 =>",
            "Int64" to "case _: Int64 =>",
            "Int64" to "case narrowed: Int64 =>",
        )
        val variableColors = listOf(
            CangJieHighlightInfoTypeSemanticNames.LOCAL_VARIABLE,
            CangJieHighlightInfoTypeSemanticNames.PACKAGE_VARIABLE,
            CangJieHighlightInfoTypeSemanticNames.MUTABLE_VARIABLE,
            CangJieHighlightInfoTypeSemanticNames.PARAMETER,
            CangJieHighlightInfoTypeSemanticNames.INSTANCE_VARIABLE,
            CangJieHighlightInfoTypeSemanticNames.STATIC_VARIABLE,
            CangJieHighlightInfoTypeSemanticNames.VARIABLE_AS_FUNCTION_CALL,
        )
        nonBindings.forEach { (token, context) ->
            variableColors.forEach { color -> assertNoHighlightAt(highlights, source, token, context, color) }
        }
        assertHighlightAt(highlights, source, "Int64", "case _: Int64 =>",
            CangJieHighlightInfoTypeSemanticNames.BASIC_TYPE_REFERENCE)
        assertHighlightAt(highlights, source, "Int64", "case narrowed: Int64 =>",
            CangJieHighlightInfoTypeSemanticNames.BASIC_TYPE_REFERENCE)
    }

    fun testExtensionContainerIsExcludedFromUnusedDeclarations() {
        configureCangJieByText(
            """
            class ByteBuffer {
            }

            extend ByteBuffer {
                public func extensionLength(): Int64 {
                    return 0
                }
            }

            class UnusedClass {
            }
            """.trimIndent(),
        )

        val file = myFixture.file as CjFile
        val extension = requireNotNull(PsiTreeUtil.findChildOfType(file, CjExtend::class.java))
        val unusedClass = PsiTreeUtil.findChildrenOfType(file, CjClass::class.java)
            .single { it.name == "UnusedClass" }
        val processor = CangJieUnusedHighlightingProcessor(file)

        assertEquals("ByteBuffer", extension.name)
        assertNull(extension.nameIdentifier)
        assertFalse(processor.isApplicableByPsi(extension))

        val className = assertNotNull(unusedClass.nameIdentifier)
        assertEquals("UnusedClass", className.text)
        assertEquals(unusedClass.name!!.length, className.textRange.length)
        assertSame(className, processor.getProblemPsiElement(unusedClass))
    }

    /** 接口仅被当前文件的 extend/class 头引用时，也必须按真实实现关系视为已使用。 */
    fun testUnusedInspectionKeepsInterfacesImplementedInTheSameFile() {
        myFixture.enableInspections(CangJieUnusedSymbolInspection())
        configureCangJieByText(
            """
            package sample.binary
            protected interface MariaBinary<T> {
                static func fromBinary(): ?T
            }
            extend Bool <: MariaBinary<Bool> {
                public static func fromBinary(): ?Bool { return None }
            }
            interface ClassContract {}
            class Consumer <: ClassContract {}
            interface UnusedContract {}
            """.trimIndent(),
        )
        val source = myFixture.file.text
        val unusedTokens = myFixture.doHighlighting()
            .filter { it.description?.contains("is never used") == true }
            .map { source.substring(it.actualStartOffset, it.actualEndOffset) }
        assertFalse("MariaBinary" in unusedTokens, "extend 实现的接口不得灰显：$unusedTokens")
        assertFalse("ClassContract" in unusedTokens, "class 实现的接口不得灰显：$unusedTokens")
        assertFalse("T" in unusedTokens, "?T 中的真实类型参数不得灰显：$unusedTokens")
        assertTrue("UnusedContract" in unusedTokens, "未实现且未引用的接口仍应报告未使用")
    }

    /** 完整文件 inspection 保留远处方法体使用的星号导入，仍报告真正未使用的导入。 */
    fun testUnusedImportInspectionReadsOffscreenExtendBodies() {
        myFixture.addFileToProject("convert.cj", "package sample.convert\npublic func parse(): Int64 { return 1 }")
        myFixture.addFileToProject("unused.cj", "package sample.unused\npublic class Unused {}")
        myFixture.enableInspections(CangJieUnusedImportInspection())
        configureCangJieByText(
            """
            package sample.binary
            import sample.convert.*
            import sample.unused.*
            class Buffer {}
            extend Buffer {
                public func read(): Int64 { return parse() }
            }
            """.trimIndent(),
        )
        val source = myFixture.file.text
        val unusedImports = myFixture.doHighlighting()
            .filter { it.description?.startsWith("unused import ") == true }
            .map { source.substring(it.actualStartOffset, it.actualEndOffset) }
            .filter { "sample." in it }
        assertTrue(unusedImports.any { "sample.unused" in it }, "真实未使用导入必须由独立 inspection 报告")
        assertFalse(unusedImports.any { "sample.convert" in it }, "extend 正文使用的导入不得灰显")
    }

    fun testUnusedSymbolInspectionReportsUnusedFunctionsVariablesBindingsAndSkipsUsedOnes() {
        myFixture.enableInspections(CangJieUnusedSymbolInspection())
        configureCangJieByText(
            """
            package sample.unused

            open class Holder<T> {
                public let value: T
                public init(seed: T) {
                    value = seed
                }
            }

            class Meter <: Holder<Int64> {
                private let unusedField: Int64 = 0

                public init(seed: Int64) {
                    super(seed)
                }

                public func read(): Int64 {
                    return value
                }

                func inferred(): Int64 {
                    return value
                }

                ~init() {
                    let marker = "1"
                    println(marker)
                }
            }

            func helperAsValue(x: Int64): Int64 {
                return x
            }

            func compute(usedParam: Int64, unusedParam: Int64): Int64 {
                let unusedLocal = 10
                let (usedPart, unusedPart) = (usedParam, 20)
                let fn = helperAsValue
                return fn(usedPart)
            }

            main(): Int64 {
                let item = Meter(42)
                return item.read()
            }
            """.trimIndent(),
        )

        val source = myFixture.file.text
        val highlights = myFixture.doHighlighting()
        val unusedMessages = highlights
            .filter { it.description?.contains("is never used") == true }
            .mapNotNull { info ->
                source.substring(info.actualStartOffset, info.actualEndOffset) to info.description
            }

        assertTrue(
            unusedMessages.any { (token, desc) -> token == "compute" && desc == "Function 'compute' is never used" },
            "未调用函数 compute 应报未使用：$unusedMessages",
        )
        assertTrue(
            unusedMessages.any { (token, desc) -> token == "inferred" && desc == "Function 'inferred' is never used" },
            "未调用成员函数 inferred 应报未使用：$unusedMessages",
        )
        assertTrue(
            unusedMessages.any { (token, desc) -> token == "unusedParam" && desc == "Parameter 'unusedParam' is never used" },
            "未使用参数 unusedParam 应报未使用：$unusedMessages",
        )
        assertTrue(
            unusedMessages.any { (token, desc) -> token == "unusedField" && desc == "Field 'unusedField' is never used" },
            "未使用字段 unusedField 应报未使用：$unusedMessages",
        )
        assertTrue(
            unusedMessages.any { (token, desc) -> token == "unusedLocal" && desc == "Variable 'unusedLocal' is never used" },
            "未使用局部变量 unusedLocal 应报未使用：$unusedMessages",
        )
        assertTrue(
            unusedMessages.any { (token, desc) -> token == "unusedPart" && desc == "Variable 'unusedPart' is never used" },
            "解构中未使用绑定 unusedPart 应报未使用：$unusedMessages",
        )
        assertFalse(
            unusedMessages.any { (token, _) -> token == "usedPart" },
            "已使用解构绑定 usedPart 不应误报：$unusedMessages",
        )
        assertFalse(
            unusedMessages.any { (token, _) -> token == "helperAsValue" },
            "作为函数值引用的 helperAsValue 不应误报：$unusedMessages",
        )
        assertFalse(
            unusedMessages.any { (token, _) -> token == "item" || token == "Meter" || token == "Holder" || token == "read" },
            "已使用的声明不应误报：$unusedMessages",
        )
        assertFalse(
            unusedMessages.any { (token, _) -> token == "init" },
            "通过 Meter(42) 和 super(seed) 调用的构造器不应误报：$unusedMessages",
        )
    }

    /**
     * 跨文件验证 `let item = Meter(42)` 场景下：
     * 1. 在 `model.cj` 中对 `class Meter` 与 `public init(seed: Int64)` 执行 `ReferencesSearch` 均能命中 `main.cj` 中的 `Meter(42)`；
     * 2. 光标停在 `init` 关键字上时 `TargetElementUtil` 与 `CangJieFindUsagesProvider` 能解析出构造器本身；
     * 3. `CangJieUnusedSymbolInspection` 在 `model.cj` 中不会把跨文件通过 `Meter(42)` 构造的 `Meter` 或 `init` 误报为未使用。
     */
    fun testCrossFileConstructorCallFindUsagesAndUnusedInspection() {
        myFixture.enableInspections(CangJieUnusedSymbolInspection())
        val modelFile = myFixture.configureByText(
            "model.cj",
            """
            package sample.cross

            public open class Holder<T> {
                public let value: T
                public init(seed: T) {
                    value = seed
                }
            }

            public class Meter <: Holder<Int64> {
                public init(seed: Int64) {
                    super(seed)
                }

                public func read(): Int64 {
                    return value
                }
            }
            """.trimIndent(),
        ) as CjFile
        myFixture.addFileToProject(
            "main.cj",
            """
            package sample.cross

            main(): Int64 {
                let item = Meter(42)
                return item.read()
            }
            """.trimIndent(),
        )

        val meterClass = PsiTreeUtil.findChildrenOfType(modelFile, CjClass::class.java)
            .single { it.name == "Meter" }
        val meterInit = PsiTreeUtil.findChildrenOfType(meterClass, org.cangnova.cangjie.psi.CjConstructor::class.java).single()
        val initOffset = requireNotNull(meterInit.getIdentifyingElement()).textRange.startOffset

        myFixture.editor.caretModel.moveToOffset(initOffset)
        allowAnalysisOnEdt {
            val targetAtInit = com.intellij.codeInsight.TargetElementUtil.findTargetElement(
                myFixture.editor,
                com.intellij.codeInsight.TargetElementUtil.ELEMENT_NAME_ACCEPTED or
                    com.intellij.codeInsight.TargetElementUtil.REFERENCED_ELEMENT_ACCEPTED,
            )
            assertSame(meterInit, targetAtInit)

            val classUsages = com.intellij.psi.search.searches.ReferencesSearch.search(meterClass).findAll()
            assertTrue(
                classUsages.any { it.element.containingFile.name == "main.cj" && it.element.parent.text == "Meter(42)" },
                "跨文件查找 class Meter 应命中 main.cj 中的 Meter(42)，实际=${classUsages.map { "${it.element.containingFile.name}:${it.element.parent.text}" }}",
            )

            val initUsages = com.intellij.psi.search.searches.ReferencesSearch.search(meterInit).findAll()
            assertTrue(
                initUsages.any { it.element.containingFile.name == "main.cj" && it.element.parent.text == "Meter(42)" },
                "跨文件查找 Meter.init 应命中 main.cj 中的 Meter(42)，实际=${initUsages.map { "${it.element.containingFile.name}:${it.element.parent.text}" }}",
            )
        }

        val highlights = myFixture.doHighlighting()
        val unusedMessages = highlights
            .filter { it.description?.contains("is never used") == true }
            .mapNotNull { info ->
                modelFile.text.substring(info.actualStartOffset, info.actualEndOffset) to info.description
            }
        assertFalse(
            unusedMessages.any { (token, _) -> token == "Meter" || token == "init" || token == "read" },
            "跨文件被 Meter(42) 使用的类、构造器和方法不应误报未使用：$unusedMessages",
        )
    }

    private fun assertHighlightAt(
        highlights: List<HighlightInfo>,
        source: String,
        token: String,
        context: String,
        expectedType: HighlightInfoType,
    ) {
        val contextStart = source.indexOf(context)
        assertTrue(contextStart >= 0, "Missing source context `$context`")
        val tokenOffset = source.indexOf(token, contextStart)
        assertTrue(tokenOffset >= contextStart && tokenOffset < contextStart + context.length, "`$token` is not in `$context`")
        val tokenEnd = tokenOffset + token.length
        assertTrue(
            highlights.any { highlight ->
                highlight.actualStartOffset == tokenOffset &&
                    highlight.actualEndOffset == tokenEnd &&
                    highlight.type == expectedType
            },
            "Expected `$token` in `$context` as $expectedType; matching=${highlights.filter { it.actualStartOffset == tokenOffset && it.actualEndOffset == tokenEnd }.map { it.type }}",
        )
    }

    private fun assertNoHighlightAt(
        highlights: List<HighlightInfo>,
        source: String,
        token: String,
        context: String,
        excludedType: HighlightInfoType,
    ) {
        val contextStart = source.indexOf(context)
        assertTrue(contextStart >= 0, "Missing source context `$context`")
        val tokenOffset = source.indexOf(token, contextStart)
        assertTrue(tokenOffset >= contextStart && tokenOffset < contextStart + context.length, "`$token` is not in `$context`")
        val tokenEnd = tokenOffset + token.length
        assertFalse(
            highlights.any { highlight ->
                highlight.actualStartOffset == tokenOffset &&
                    highlight.actualEndOffset == tokenEnd &&
                    highlight.type == excludedType
            },
            "`$token` in `$context` must not receive $excludedType",
        )
    }
}

/** 测试与生产环境使用相同的 EDT 写入发布协议。 */
private object IntelliJTestMacroExpansionBarrier : MacroExpansionBarrier {
    override fun <T> publish(block: () -> T): T? {
        var result: T? = null
        ApplicationManager.getApplication().invokeAndWait(
            Runnable { result = WriteAction.compute<T?, RuntimeException> { block() } },
            ModalityState.defaultModalityState(),
        )
        return result
    }
}
