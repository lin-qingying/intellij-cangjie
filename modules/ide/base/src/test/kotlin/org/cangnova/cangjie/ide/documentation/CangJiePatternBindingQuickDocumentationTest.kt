@file:OptIn(
    org.cangnova.cangjie.analysis.api.CaNonPublicApi::class,
    org.cangnova.cangjie.analysis.api.CaAllowAnalysisOnEdt::class,
    org.cangnova.cangjie.psi.CjNonPublicApi::class,
    org.cangnova.cangjie.psi.CjImplementationDetail::class,
)

package org.cangnova.cangjie.ide.documentation

import org.cangnova.cangjie.AnalysisFlags
import org.cangnova.cangjie.LanguageFeature
import org.cangnova.cangjie.LanguageVersion
import org.cangnova.cangjie.LanguageVersionSettingsImpl
import org.cangnova.cangjie.ide.base.analysisApiPlatform.projectStructure.withLanguageVersionSettings
import org.cangnova.cangjie.psi.CjCatchParameter
import org.cangnova.cangjie.psi.CjCommandTypePattern
import org.cangnova.cangjie.psi.CjTryResource
import org.cangnova.cangjie.analysis.api.symbols.CaLocalVariableSymbol
import org.cangnova.cangjie.analysis.api.symbols.CaSymbolLocation
import org.cangnova.cangjie.analysis.api.types.CaPrimitiveType
import org.cangnova.cangjie.cfir.types.PrimitiveTypeKind
import com.intellij.lang.documentation.DocumentationMarkup.DEFINITION_END
import com.intellij.lang.documentation.DocumentationMarkup.DEFINITION_START
import com.intellij.lang.documentation.ide.IdeDocumentationTargetProvider
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.platform.backend.documentation.DocumentationTarget
import com.intellij.platform.backend.documentation.impl.computeDocumentationBlocking
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.LightProjectDescriptor
import org.cangnova.cangjie.analysis.api.analyze
import org.cangnova.cangjie.documentation.resolve.DefaultDocumentationService
import org.cangnova.cangjie.documentation.resolve.DocumentationMode
import org.cangnova.cangjie.documentation.resolve.DocumentationRequest
import org.cangnova.cangjie.documentation.resolve.DocumentationResolution
import org.cangnova.cangjie.analysis.api.permissions.allowAnalysisOnEdt
import org.cangnova.cangjie.analysis.api.symbols.CaClassKind
import org.cangnova.cangjie.analysis.api.symbols.CaClassSymbol
import org.cangnova.cangjie.analysis.api.symbols.CaEnumConstructorSymbol
import org.cangnova.cangjie.analysis.api.symbols.CaFieldSymbol
import org.cangnova.cangjie.analysis.api.symbols.CaPatternBindingSymbol
import org.cangnova.cangjie.analysis.api.symbols.CaPropertySymbol
import org.cangnova.cangjie.analysis.api.symbols.CaSymbolOrigin
import org.cangnova.cangjie.analysis.api.symbols.bindingSymbol
import org.cangnova.cangjie.analysis.api.symbols.symbol
import org.cangnova.cangjie.analysis.api.types.CaErrorType
import org.cangnova.cangjie.analysis.api.types.CaUsualClassType
import org.cangnova.cangjie.name.ClassId
import org.cangnova.cangjie.name.FqName
import org.cangnova.cangjie.psi.CjBindingPattern
import org.cangnova.cangjie.psi.CjDeclaration
import org.cangnova.cangjie.psi.CjElement
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjNamedPattern
import org.cangnova.cangjie.psi.CjReferenceExpression
import org.cangnova.cangjie.test.CangJieConfigLibraryUtil
import org.cangnova.cangjie.test.CangJieLightPlatformCodeInsightFixtureTestCase
import org.cangnova.cangjie.test.CangJieStdlibLightProjectDescriptor
import org.cangnova.cangjie.toolchain.api.CjProjectSdkConfig
import kotlin.test.assertContains
import kotlin.test.assertEquals as checkAssertEquals
import kotlin.test.assertFalse as checkAssertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull as assertDocumentationPresent
import kotlin.test.assertTrue as checkAssertTrue
import kotlin.test.fail

/**
 * 从平台光标入口验证真实绑定的 HINT/FULL，不绕过声明名定位、引用解析或模式语义判定。
 * 语法依据官方模式文档与 cjc 1.1.3；类型期望取自显式类型及已验证的 tuple/enum 分量。
 */
class CangJiePatternBindingQuickDocumentationTest : CangJieLightPlatformCodeInsightFixtureTestCase() {
    override fun getProjectDescriptor(): LightProjectDescriptor =
        // getTestName 会转成 snake_case；profile 按 JUnit 的原始方法名选择。
        if (name.startsWith("testCommandHost")) COMMAND_PROJECT_DESCRIPTOR
        else CangJieStdlibLightProjectDescriptor.INSTANCE

    private lateinit var libraryName: String

    /** String 字面量依赖 std.core 的真实 struct 声明，库根必须进入测试模块的依赖。 */
    override fun setUp() {
        super.setUp()
        libraryName = "stdlib-pattern-binding-quickdoc-${getTestName(true)}"
        val sdk = requireNotNull(CjProjectSdkConfig.getInstance(project).getProjectSdk())
        val module = requireNotNull(ModuleManager.getInstance(project).modules.firstOrNull())
        val root = requireNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(sdk.stdlibPath))
        CangJieConfigLibraryUtil.addLibrary(module, libraryName, root)
    }

    override fun tearDown() {
        try {
            ModuleManager.getInstance(project).modules.firstOrNull()?.let { module ->
                CangJieConfigLibraryUtil.removeLibrary(module, libraryName)
            }
        } finally {
            super.tearDown()
        }
    }

    fun testGlobalVarDeclarationAndUsage() {
        assertPairedDocumentation(GLOBAL_VAR, "counter", "var counter: Int64", Family.BINDING)
    }

    fun testGlobalLetDeclarationAndUsage() {
        assertPairedDocumentation(GLOBAL_LET, "greeting", "let greeting: String", Family.BINDING)
    }

    fun testGlobalConstDeclarationAndUsage() {
        assertPairedDocumentation(GLOBAL_CONST, "limit", "const limit: Int64", Family.BINDING)
    }

    fun testGlobalTupleFirstLeafDeclarationAndUsage() {
        assertPairedDocumentation(GLOBAL_TUPLE, "first", "var first: Int64", Family.BINDING, doc = TUPLE_DOC)
    }

    fun testGlobalTupleNestedStringLeafDeclarationAndUsage() {
        withCaretTargets(GLOBAL_TUPLE, "labelDeclaration") {
            analyze(myFixture.file as CjFile) {
                // 在正式 use-site session 确认库声明，再独立检查源码叶子的类型，避免只凭渲染文本判断。
                val stringClass = assertDocumentationPresent(getClassSymbol(STRING_CLASS_ID), "stdlib 应提供 std.core.String")
                checkAssertEquals(STRING_CLASS_ID, stringClass.classId)
                checkAssertEquals(CaClassKind.STRUCT, stringClass.classKind)
                checkAssertEquals(CaSymbolOrigin.LIBRARY, stringClass.origin)

                val leaf = assertDocumentationPresent(
                    PsiTreeUtil.getParentOfType(
                        myFixture.file.findElementAt(myFixture.editor.caretModel.offset),
                        CjBindingPattern::class.java,
                        false,
                    ),
                    "label 声明标记应位于 tuple 的绑定叶子中",
                )
                val binding = assertIs<CaPatternBindingSymbol>(leaf.bindingSymbol)
                val returnType = binding.returnType
                checkAssertFalse(returnType is CaErrorType, "tuple String 叶子的返回类型不得为 CaErrorType")
                val stringType = assertIs<CaUsualClassType>(returnType)
                checkAssertEquals(STRING_CLASS_ID, stringType.classId)
                checkAssertEquals(CaClassKind.STRUCT, assertIs<CaClassSymbol>(stringType.symbol).classKind)
            }
        }
        assertPairedDocumentation(GLOBAL_TUPLE, "label", "var label: String", Family.BINDING, doc = TUPLE_DOC)
    }

    fun testGlobalTupleNestedBoolLeafDeclarationAndUsage() {
        assertPairedDocumentation(GLOBAL_TUPLE, "enabled", "var enabled: Bool", Family.BINDING, doc = TUPLE_DOC)
    }

    fun testGlobalEnumFirstPayloadDeclarationAndUsage() {
        assertPairedDocumentation(GLOBAL_ENUM, "serial", "var serial: Int64", Family.BINDING)
    }

    fun testGlobalEnumSecondPayloadDeclarationAndUsage() {
        assertPairedDocumentation(GLOBAL_ENUM, "caption", "var caption: String", Family.BINDING)
    }

    fun testTypePatternDeclarationAndUsage() {
        assertPairedDocumentation(TYPE_PATTERN, "text", "let text: String", Family.BINDING, local = true)
    }

    fun testSemanticVarOrEnumBinderDeclarationAndUsage() {
        assertPairedDocumentation(VAR_OR_ENUM, "bound", "let bound: Int64", Family.BINDING, local = true)
    }

    fun testBareEnumConstructorIsDocumentedAsConstructor() {
        // 与 case bound 共用 VarOrEnum 语法，Empty 的真实语义却是构造器使用。
        for (position in listOf("emptyDeclaration", "emptyPattern", "emptyUsage")) {
            withCaretTargets(CONSTRUCTOR, position) { targets ->
                checkAssertEquals(1, targets.size, position)
                val target = assertIs<CangJieDocumentationTarget>(targets.single())
                assertTargetFamily(target, Family.CONSTRUCTOR, isStatic = false)
                val hint = assertDocumentationPresent(target.computeDocumentationHint(), position)
                val full = assertDocumentationPresent(computeDocumentationBlocking(target.createPointer())?.html, position)
                for (html in listOf(hint, full)) {
                    val definition = html.definition()
                    assertContains(definition, "Empty", message = position)
                    checkAssertFalse(Regex("\\b(?:local|let|var|const|prop)\\b").containsMatchIn(definition), definition)
                }
            }
        }
    }

    fun testEnumPatternConstructorIsNotPayloadBinding() {
        withCaretTargets(GLOBAL_ENUM, "packetPattern") { targets ->
            checkAssertEquals(1, targets.size)
            val target = assertIs<CangJieDocumentationTarget>(targets.single())
            assertTargetFamily(target, Family.CONSTRUCTOR, isStatic = false)
            val hint = assertDocumentationPresent(target.computeDocumentationHint())
            val full = assertDocumentationPresent(computeDocumentationBlocking(target.createPointer())?.html)
            for (html in listOf(hint, full)) {
                val definition = html.definition()
                assertContains(definition, "Packet")
                checkAssertFalse(Regex("\\b(?:let|var|const|prop)\\s+Packet\\b").containsMatchIn(definition), definition)
            }
        }
    }

    fun testWildcardAndTypedWildcardHaveNoVariableDocumentation() {
        for (position in listOf("tupleWildcard", "typedWildcard", "caseWildcard")) {
            withCaretTargets(WILDCARDS, position) { targets ->
                // 平台可以返回无内容的语法 target；每个返回值都必须在两种模式下无文档。
                for (target in targets) {
                    checkAssertEquals(null, target.computeDocumentationHint(), position)
                    checkAssertEquals(null, computeDocumentationBlocking(target.createPointer())?.html, position)
                }
            }
        }
    }

    fun testInstanceFieldRetainsFieldFamilyAtDeclarationAndUsage() {
        assertPairedDocumentation(MEMBERS, "field", "var field: Int64", Family.FIELD, container = "$PACKAGE.Holder")
    }

    fun testStaticFieldRetainsFieldFamilyAtDeclarationAndUsage() {
        assertPairedDocumentation(
            MEMBERS, "total", "var total: Int64", Family.FIELD, isStatic = true, container = "$PACKAGE.Holder",
        )
    }

    fun testPropertyRetainsPropertyFamilyAtDeclarationAndUsage() {
        assertPairedDocumentation(MEMBERS, "value", "prop value: Int64", Family.PROPERTY, container = "$PACKAGE.Holder")
    }

    fun testStaticPropertyRetainsPropertyFamilyAtDeclarationAndUsage() {
        assertPairedDocumentation(
            MEMBERS, "maximum", "prop maximum: Int64", Family.PROPERTY, isStatic = true, container = "$PACKAGE.Holder",
        )
    }


    fun testCatchHostNameCaretHintAndFull() {
        assertPairedDocumentation(CATCH_HOST, "caught", "local let caught: Exception", Family.LOCAL,
            local = true, expectedHostClassId = ClassId.topLevel(FqName("std.core.Exception")))
    }

    fun testResourceHostNameCaretHintAndFull() {
        assertPairedDocumentation(RESOURCE_HOST, "resource", "local let resource: ManagedResource", Family.LOCAL,
            local = true, expectedHostClassId = ClassId.topLevel(FqName("sample.pattern.docs.ManagedResource")))
    }

    /** 实验性 feature 使用现有模块测试入口；真实库和正式类型仍是必须满足的前提。 */
    fun testCommandHostNameCaretHintAndFull() = withCommandLanguage {
        assertPairedDocumentation(COMMAND_HOST, "operation", "local let operation: Command<Int64>", Family.LOCAL,
            local = true, expectedHostClassId = ClassId.topLevel(FqName("stdx.effect.Command")))
    }

    private fun <T> withCommandLanguage(action: () -> T): T {
        val module = ModuleManager.getInstance(project).modules.single()
        val settings = LanguageVersionSettingsImpl(LanguageVersion.CANGJIE_1_1_3,
            mapOf(AnalysisFlags.ideMode to true), mapOf(LanguageFeature.EffectHandlers to LanguageFeature.State.ENABLED))
        return module.withLanguageVersionSettings(settings, action)
    }

    /** 每个位置独立配置源码，确保声明名和使用处分别经过完整平台入口。 */
    private fun assertPairedDocumentation(
        source: String,
        name: String,
        signature: String,
        family: Family,
        local: Boolean = false,
        isStatic: Boolean = false,
        container: String = PACKAGE,
        doc: String? = null,
        expectedHostClassId: ClassId? = null,
    ) {
        val definitions = mutableListOf<String>()
        for (position in listOf("${name}Declaration", "${name}Usage")) {
            withCaretTargets(source, position) { targets ->
                checkAssertEquals(1, targets.size, position)
                val target = assertIs<CangJieDocumentationTarget>(targets.single())
                assertTargetFamily(target, family, isStatic, expectedHostClassId)
                analyze(myFixture.file as CjFile) {
                    val resolution = DefaultDocumentationService.resolve(
                        DocumentationRequest(
                            target.element,
                            myFixture.file.findElementAt(myFixture.editor.caretModel.offset),
                            myFixture.file as CjFile,
                            DocumentationMode.HINT,
                        ),
                    )
                    assertIs<DocumentationResolution.Resolved>(resolution,
                        "$position shared documentation target=${target.element.javaClass.name} " +
                            "references=${target.element.references.map { it.javaClass.name + ':' + it.resolve() }}",
                    )
                }
                // 真实 target API 决定模式；FULL 同时经过平台 pointer 计算入口。
                val hint = assertDocumentationPresent(target.computeDocumentationHint(), "$position HINT")
                val full = assertDocumentationPresent(computeDocumentationBlocking(target.createPointer())?.html, "$position FULL")
                for (html in listOf(hint, full)) {
                    val definition = html.definition()
                    assertContains(definition, signature, message = position)
                    checkAssertEquals(local, Regex("\\blocal\\b").containsMatchIn(definition), definition)
                    checkAssertEquals(isStatic, Regex("\\bstatic\\b").containsMatchIn(definition), definition)
                    if (!local) assertContains(html.plainText(), container, message = position)
                    definitions += definition
                }
                checkAssertEquals(hint.definition(), full.definition(), position)
                if (doc != null) {
                    assertContains(full.plainText(), doc, message = position)
                    checkAssertFalse(hint.plainText().contains(doc), "$position HINT unexpectedly includes CDoc")
                }
            }
        }
        checkAssertTrue(definitions.all { it == definitions.first() }, "Declaration/use-site definitions differ: $definitions")
    }

    /** 符号族同样从实际平台 target 恢复，防止字段被渲染成同名模式叶子而误通过。 */
    private fun assertTargetFamily(target: CangJieDocumentationTarget, family: Family, isStatic: Boolean, expectedHostClassId: ClassId? = null) {
        analyze(myFixture.file as CjFile) {
            val element = assertIs<CjElement>(target.element)
            val symbol = when (element) {
                is CjCatchParameter -> element.bindingSymbol
                is CjCommandTypePattern -> element.bindingSymbol
                is CjTryResource -> element.bindingSymbol
                is CjNamedPattern -> element.bindingSymbol
                is CjReferenceExpression -> element.resolveToSymbol()
                is CjDeclaration -> element.symbol
                else -> fail("Unexpected caret target: ${element::class.qualifiedName}")
            }
            when (family) {
                Family.LOCAL -> {
                    val local = assertIs<CaLocalVariableSymbol>(symbol)
                    checkAssertEquals(CaSymbolLocation.LOCAL, local.location)
                    checkAssertEquals(null, local.callableId)
                    checkAssertTrue(local.isLet)
                    val type = assertIs<CaUsualClassType>(local.returnType)
                    checkAssertEquals(checkNotNull(expectedHostClassId), type.classId)
                    if (type.classId == ClassId.topLevel(FqName("stdx.effect.Command"))) {
                        val result = assertIs<CaPrimitiveType>(type.typeArguments.single())
                        checkAssertEquals(PrimitiveTypeKind.INT64, result.kind)
                    }
                }
                Family.BINDING -> assertIs<CaPatternBindingSymbol>(symbol)
                Family.FIELD -> checkAssertEquals(isStatic, assertIs<CaFieldSymbol>(symbol).isStatic)
                Family.PROPERTY -> checkAssertEquals(isStatic, assertIs<CaPropertySymbol>(symbol).isStatic)
                Family.CONSTRUCTOR -> assertIs<CaEnumConstructorSymbol>(symbol)
            }
        }
    }

    private fun withCaretTargets(
        source: String,
        position: String,
        assertions: (List<DocumentationTarget>) -> Unit,
    ) {
        val marker = "<caret_$position>"
        checkAssertEquals(1, Regex(Regex.escape(marker)).findAll(source).count(), position)
        configureCangJieByText(source.replace(marker, "<caret>").replace(Regex("<caret_\\w+>"), ""))
        allowAnalysisOnEdt {
            assertions(
                IdeDocumentationTargetProvider.getInstance(project)
                    .documentationTargets(myFixture.editor, myFixture.file, myFixture.editor.caretModel.offset),
            )
        }
    }

    private fun String.definition(): String {
        assertContains(this, DEFINITION_START)
        assertContains(this, DEFINITION_END)
        return substringAfter(DEFINITION_START).substringBefore(DEFINITION_END).plainText().trim()
    }

    private fun String.plainText(): String = replace(Regex("<[^>]*>"), "")
        .replace("&nbsp;", " ")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&amp;", "&")
        .replace(Regex("\\s+"), " ")

    private enum class Family { BINDING, FIELD, PROPERTY, CONSTRUCTOR, LOCAL }

    private companion object {

        /** stdx profile 挂载运行配置提供的实际官方附加库；不存在时明确失败。 */
        val COMMAND_PROJECT_DESCRIPTOR by lazy {
            org.cangnova.cangjie.test.CangJieStdxLightProjectDescriptor.fromConfiguredStdx()
        }
        val CATCH_HOST = """
            package sample.pattern.docs
            func catchHost(): Unit {
                try {
                    throw Exception("host")
                } catch (cau<caret_caughtDeclaration>ght: Exception) {
                    let alias = cau<caret_caughtUsage>ght
                }
            }
        """.trimIndent()

        val RESOURCE_HOST = """
            package sample.pattern.docs
            class ManagedResource <: Resource {
                public func isClosed(): Bool { true }
                public func close(): Unit {}
            }
            func resourceHost(): Unit {
                try (reso<caret_resourceDeclaration>urce = ManagedResource()) {
                    let alias = reso<caret_resourceUsage>urce
                }
            }
        """.trimIndent()

        val COMMAND_HOST = """
            package sample.pattern.docs
            import stdx.effect.Command
            func commandHost(): Int64 {
                return try { 1 } handle (opera<caret_operationDeclaration>tion: Command<Int64>) {
                    let alias = opera<caret_operationUsage>tion
                    2
                }
            }
        """.trimIndent()

        const val PACKAGE = "sample.pattern.docs"
        const val TUPLE_DOC = "Shared tuple binding documentation."
        val STRING_CLASS_ID = ClassId.topLevel(FqName("std.core.String"))

        val GLOBAL_VAR = """
            package sample.pattern.docs
            var coun<caret_counterDeclaration>ter: Int64 = 1
            func readCounter(): Int64 { return coun<caret_counterUsage>ter }
        """.trimIndent()

        val GLOBAL_LET = """
            package sample.pattern.docs
            let gree<caret_greetingDeclaration>ting: String = "hello"
            func readGreeting(): String { return gree<caret_greetingUsage>ting }
        """.trimIndent()

        val GLOBAL_CONST = """
            package sample.pattern.docs
            const li<caret_limitDeclaration>mit: Int64 = 10
            func readLimit(): Int64 { return li<caret_limitUsage>mit }
        """.trimIndent()

        val GLOBAL_TUPLE = """
            package sample.pattern.docs
            /** Shared tuple binding documentation. */
            var (fi<caret_firstDeclaration>rst, (la<caret_labelDeclaration>bel, ena<caret_enabledDeclaration>bled)) =
                (Int64(1), ("two", true))
            func readFirst(): Int64 { return fi<caret_firstUsage>rst }
            func readLabel(): String { return la<caret_labelUsage>bel }
            func readEnabled(): Bool { return ena<caret_enabledUsage>bled }
        """.trimIndent()

        val GLOBAL_ENUM = """
            package sample.pattern.docs
            enum Parcel { | Packet(Int64, String) }
            var Pac<caret_packetPattern>ket(se<caret_serialDeclaration>rial, cap<caret_captionDeclaration>tion) = Packet(1, "two")
            func readSerial(): Int64 { return se<caret_serialUsage>rial }
            func readCaption(): String { return cap<caret_captionUsage>tion }
        """.trimIndent()

        val TYPE_PATTERN = """
            package sample.pattern.docs
            func narrow(value: Any): String {
                return match (value) {
                    case te<caret_textDeclaration>xt: String => te<caret_textUsage>xt
                    case _ => ""
                }
            }
        """.trimIndent()

        val VAR_OR_ENUM = """
            package sample.pattern.docs
            func bind(value: Int64): Int64 {
                return match (value) {
                    case bo<caret_boundDeclaration>und => bo<caret_boundUsage>und
                }
            }
        """.trimIndent()

        val CONSTRUCTOR = """
            package sample.pattern.docs
            enum Choice { | Em<caret_emptyDeclaration>pty | Present(Int64) }
            func emptyChoice(): Choice { return Em<caret_emptyUsage>pty }
            func classify(value: Choice): Int64 {
                return match (value) {
                    case Em<caret_emptyPattern>pty => 0
                    case Present(_) => 1
                }
            }
        """.trimIndent()

        val WILDCARDS = """
            package sample.pattern.docs
            let (kept, <caret_tupleWildcard>_) = (Int64(1), "discarded")
            func classify(value: Any): Int64 {
                return match (value) {
                    case <caret_typedWildcard>_: String => kept
                    case <caret_caseWildcard>_ => 0
                }
            }
        """.trimIndent()

        val MEMBERS = """
            package sample.pattern.docs
            class Holder {
                public var fi<caret_fieldDeclaration>eld: Int64 = 1
                public static var to<caret_totalDeclaration>tal: Int64 = 2
                public prop va<caret_valueDeclaration>lue: Int64 { get() { field } }
                public static prop maxi<caret_maximumDeclaration>mum: Int64 { get() { total } }
            }
            func readField(holder: Holder): Int64 { return holder.fi<caret_fieldUsage>eld }
            func readTotal(): Int64 { return Holder.to<caret_totalUsage>tal }
            func readValue(holder: Holder): Int64 { return holder.va<caret_valueUsage>lue }
            func readMaximum(): Int64 { return Holder.maxi<caret_maximumUsage>mum }
        """.trimIndent()
    }
}
