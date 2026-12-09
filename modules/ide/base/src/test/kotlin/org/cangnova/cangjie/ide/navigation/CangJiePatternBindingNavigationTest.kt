@file:OptIn(
    org.cangnova.cangjie.analysis.api.CaAllowAnalysisOnEdt::class,
    org.cangnova.cangjie.psi.CjNonPublicApi::class,
    org.cangnova.cangjie.psi.CjImplementationDetail::class,
)

package org.cangnova.cangjie.ide.navigation

import org.cangnova.cangjie.AnalysisFlags
import org.cangnova.cangjie.LanguageFeature
import org.cangnova.cangjie.LanguageVersion
import org.cangnova.cangjie.LanguageVersionSettingsImpl
import org.cangnova.cangjie.ide.base.analysisApiPlatform.projectStructure.withLanguageVersionSettings
import org.cangnova.cangjie.psi.CjCatchParameter
import org.cangnova.cangjie.psi.CjCommandTypePattern
import org.cangnova.cangjie.psi.CjTryResource
import org.cangnova.cangjie.psi.CjClass
import org.cangnova.cangjie.analysis.api.projectStructure.CaLibraryModule
import org.cangnova.cangjie.analysis.api.projectStructure.CaBuiltinsModule
import org.cangnova.cangjie.analysis.api.symbols.CaSymbolOrigin
import org.cangnova.cangjie.analysis.api.analyze
import org.cangnova.cangjie.analysis.api.symbols.bindingSymbol
import org.cangnova.cangjie.analysis.api.symbols.CaLocalVariableSymbol
import org.cangnova.cangjie.analysis.api.symbols.CaSymbolLocation
import org.cangnova.cangjie.analysis.api.types.CaUsualClassType
import org.cangnova.cangjie.analysis.api.types.CaPrimitiveType
import org.cangnova.cangjie.cfir.types.StdlibClassIds
import org.cangnova.cangjie.cfir.types.PrimitiveTypeKind
import com.intellij.codeInsight.TargetElementEvaluatorEx
import com.intellij.codeInsight.TargetElementUtil
import com.intellij.codeInsight.TargetElementUtilBase
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.LightProjectDescriptor
import org.cangnova.cangjie.analysis.api.permissions.allowAnalysisOnEdt
import org.cangnova.cangjie.idea.search.ideaExtensions.CangJieTargetElementEvaluator
import org.cangnova.cangjie.psi.CjBindingPattern
import org.cangnova.cangjie.psi.CjEnumConstructor
import org.cangnova.cangjie.psi.CjFieldVariable
import org.cangnova.cangjie.psi.CjProperty
import org.cangnova.cangjie.psi.CjTypePattern
import org.cangnova.cangjie.psi.CjVarOrEnumPattern
import org.cangnova.cangjie.test.CangJieConfigLibraryUtil
import org.cangnova.cangjie.test.CangJieLightPlatformCodeInsightFixtureTestCase
import org.cangnova.cangjie.test.CangJieStdlibLightProjectDescriptor
import org.cangnova.cangjie.toolchain.api.CjProjectSdkConfig
import kotlin.test.assertEquals as checkAssertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotSame as checkAssertNotSame
import kotlin.test.assertNotNull as assertNavigationTargetPresent
import kotlin.test.assertSame as checkAssertSame

/**
 * 经平台 TargetElementUtil 验证声明名和使用处的实际导航目标，保留规范声明 PSI 身份。
 * 源码复用 cjc 已确认的 PatternBinding QuickDoc fixture 及 sessions/patternBindingDeclarationRestore.cj；
 * 平台入口参照 Kotlin AbstractInlineTest 的 ELEMENT_NAME_ACCEPTED / REFERENCED_ELEMENT_ACCEPTED。
 */
class CangJiePatternBindingNavigationTest : CangJieLightPlatformCodeInsightFixtureTestCase() {
    override fun getProjectDescriptor(): LightProjectDescriptor =
        // getTestName 会转成 snake_case；profile 按 JUnit 的原始方法名选择。
        if (name.startsWith("testCommandHost")) COMMAND_PROJECT_DESCRIPTOR
        else CangJieStdlibLightProjectDescriptor.INSTANCE

    private lateinit var libraryName: String

    /** 为含 String、Any 的模式源码装配真实标准库，导航与正式分析共享同一模块输入。 */
    override fun setUp() {
        super.setUp()
        libraryName = "stdlib-pattern-binding-navigation-${getTestName(true)}"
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

    fun testPlatformSelectsRegisteredCangJieTargetElementEvaluator() {
        configureSource(GLOBAL_VAR)
        val evaluator = assertNavigationTargetPresent(TargetElementUtilBase.getElementEvaluatorsEx2(myFixture.file.language))
        assertIs<CangJieTargetElementEvaluator>(evaluator)
        assertIs<TargetElementEvaluatorEx>(evaluator)
    }

    fun testGlobalVarDeclarationAndUsage() {
        assertDeclarationAndUsage<CjBindingPattern>(GLOBAL_VAR, "counter")
    }

    fun testGlobalLetDeclarationAndUsage() {
        assertDeclarationAndUsage<CjBindingPattern>(GLOBAL_LET, "greeting")
    }

    fun testGlobalConstDeclarationAndUsage() {
        assertDeclarationAndUsage<CjBindingPattern>(GLOBAL_CONST, "limit")
    }

    fun testNestedTupleLeavesNavigateToDistinctDeclarations() {
        assertDeclarationAndUsage<CjBindingPattern>(GLOBAL_TUPLE, "first", "label", "enabled")
    }

    fun testExecutableTupleLeavesNavigateToDistinctDeclarations() {
        assertDeclarationAndUsage<CjBindingPattern>(LOCAL_TUPLE, "left", "right")
    }

    fun testEnumPayloadLeavesNavigateToDistinctDeclarations() {
        assertDeclarationAndUsage<CjBindingPattern>(GLOBAL_ENUM, "serial", "caption")
    }

    fun testTypePatternNavigatesToEntireCanonicalBinder() {
        val declaration = assertDeclarationAndUsage<CjTypePattern>(TYPE_PATTERN, "text").single()
        checkAssertEquals("text: String", declaration.text)
    }

    fun testSemanticVarOrEnumNavigatesToCanonicalBinder() {
        assertDeclarationAndUsage<CjVarOrEnumPattern>(VAR_OR_ENUM, "bound")
    }

    fun testBareEnumPatternNavigatesToConstructorDeclaration() {
        val offsets = configureSource(CONSTRUCTOR)
        val constructor = declarationAt<CjEnumConstructor>(offsets.getValue("emptyDeclaration"))
        assertPositions(constructor, offsets, "emptyDeclaration", "emptyPattern", "emptyUsage")
    }

    fun testEnumPatternConstructorNavigatesToConstructorInsteadOfPayload() {
        val offsets = configureSource(GLOBAL_ENUM)
        val constructor = declarationAt<CjEnumConstructor>(offsets.getValue("packetDeclaration"))
        assertPositions(constructor, offsets, "packetDeclaration", "packetPattern", "packetUsage")
    }

    fun testWildcardAndTypedWildcardHaveNoDeclarationTarget() {
        val offsets = configureSource(WILDCARDS)
        for (position in listOf("tupleWildcard", "typedWildcard", "caseWildcard")) {
            myFixture.editor.caretModel.moveToOffset(offsets.getValue(position))
            allowAnalysisOnEdt {
                checkAssertEquals(null, TargetElementUtil.findTargetElement(myFixture.editor, NAVIGATION_FLAGS), position)
            }
        }
    }

    fun testInstanceFieldRetainsFieldDeclarationIdentity() {
        assertDeclarationAndUsage<CjFieldVariable>(MEMBERS, "field")
    }

    fun testStaticFieldRetainsFieldDeclarationIdentity() {
        assertDeclarationAndUsage<CjFieldVariable>(MEMBERS, "total")
    }

    fun testPropertyRetainsPropertyDeclarationIdentity() {
        assertDeclarationAndUsage<CjProperty>(MEMBERS, "value")
    }

    fun testStaticPropertyRetainsPropertyDeclarationIdentity() {
        assertDeclarationAndUsage<CjProperty>(MEMBERS, "maximum")
    }


    fun testCatchHostNameCaretDeclarationAndUseNavigateToHost() {
        assertDeclarationAndUsage<CjCatchParameter>(CATCH_HOST, "caught")
    }
    fun testResourceHostNameCaretDeclarationAndUseNavigateToHost() {
        assertDeclarationAndUsage<CjTryResource>(RESOURCE_HOST, "resource")
    }
    /** 两个资源独立拥有规范 PSI；显式类型不能把第一个资源变成普通形参。 */
    fun testResourceHostsKeepIndependentCanonicalDeclarations() {
        assertDeclarationAndUsage<CjTryResource>(MULTIPLE_RESOURCE_HOST, "first", "second")
    }

    /** 类型名走真实类型引用，资源名称仍走资源声明，不能扩大宿主名字范围。 */
    fun testResourceHostTypeCaretRetainsTypeDeclaration() {
        val offsets = configureSource(RESOURCE_TYPE_HOST)
        val type = declarationAt<CjClass>(offsets.getValue("typeDeclaration"))
        assertPositions(type, offsets, "typeDeclaration", "resourceType")
        val resource = declarationAt<CjTryResource>(offsets.getValue("resourceDeclaration"))
        assertPositions(resource, offsets, "resourceDeclaration", "resourceUsage")
    }

    fun testCommandHostNameCaretDeclarationAndUseNavigateToHost() {
        val module = ModuleManager.getInstance(project).modules.single()
        val settings = LanguageVersionSettingsImpl(LanguageVersion.CANGJIE_1_1_3,
            mapOf(AnalysisFlags.ideMode to true), mapOf(LanguageFeature.EffectHandlers to LanguageFeature.State.ENABLED))
        module.withLanguageVersionSettings(settings) {
            // 同一平台 target/helper 负责实际名称内部 caret；不直接给 bindingNode 作为 actual。
            val declarations = assertDeclarationAndUsage<CjCommandTypePattern>(COMMAND_HOST, "operation")
            allowAnalysisOnEdt {
                analyze(myFixture.file as org.cangnova.cangjie.psi.CjFile) {
                    val command = kotlin.test.assertNotNull(getClassSymbol(StdlibClassIds.Command),
                        "需要实际 stdx.effect 库，不能只靠错误恢复中可导航的名字通过。")
                    checkAssertEquals(CaSymbolOrigin.LIBRARY, command.origin)
                    val library = assertIs<CaLibraryModule>(command.containingModule)
                    val sdkString = assertNavigationTargetPresent(
                        getClassSymbol(org.cangnova.cangjie.name.ClassId.topLevel(org.cangnova.cangjie.name.FqName("std.core.String"))),
                        "stdx 导入必须复用实际 SDK 的 std.core。")
                    assertIs<CaBuiltinsModule>(sdkString.containingModule)
                    checkAssertNotSame(library, sdkString.containingModule)
                    val commandPsi = assertNavigationTargetPresent(command.psi, "Command 必须来自真实反编译 PSI。")
                    val binary = commandPsi.containingFile.virtualFile
                    checkAssertEquals("cjo", binary.extension)
                    kotlin.test.assertTrue(library.binaryRoots.any { root ->
                        root.virtualFile?.let { com.intellij.openapi.vfs.VfsUtilCore.isAncestor(it, binary, false) } == true
                    }, "实际 Command PSI 必须属于返回符号的真实 binary library owner。")
                    val symbol = assertIs<CaLocalVariableSymbol>(declarations.single().bindingSymbol)
                    checkAssertEquals(CaSymbolLocation.LOCAL, symbol.location)
                    val type = assertIs<CaUsualClassType>(symbol.returnType)
                    checkAssertEquals(StdlibClassIds.Command, type.classId)
                    checkAssertEquals(PrimitiveTypeKind.INT64, assertIs<CaPrimitiveType>(type.typeArguments.single()).kind)
                }
            }
        }
    }

    /** 从源码声明标记取得期望，平台独立查找声明名和使用处，禁止以 resolve 结果生成期望。 */
    private inline fun <reified T : PsiElement> assertDeclarationAndUsage(source: String, vararg names: String): List<T> {
        val offsets = configureSource(source)
        val declarations = names.map { name ->
            val declaration = declarationAt<T>(offsets.getValue("${name}Declaration"))
            assertPositions(declaration, offsets, "${name}Declaration", "${name}Usage")
            declaration
        }
        for (index in declarations.indices) {
            for (other in index + 1 until declarations.size) {
                checkAssertNotSame(declarations[index], declarations[other], "不同叶子必须保留各自的声明身份。")
            }
        }
        return declarations
    }

    private inline fun <reified T : PsiElement> declarationAt(offset: Int): T = assertNavigationTargetPresent(
        PsiTreeUtil.getParentOfType(myFixture.file.findElementAt(offset), T::class.java, false),
        "源码标记必须位于 ${T::class.simpleName} 声明中。",
    )

    private fun assertPositions(expected: PsiElement, offsets: Map<String, Int>, vararg positions: String) {
        for (position in positions) {
            myFixture.editor.caretModel.moveToOffset(offsets.getValue(position))
            allowAnalysisOnEdt {
                val actual = assertNavigationTargetPresent(TargetElementUtil.findTargetElement(myFixture.editor, NAVIGATION_FLAGS), position)
                checkAssertSame(expected, actual, "$position 应导航到源码的规范声明。")
                checkAssertSame(expected, actual.navigationElement, "$position 的导航锚点应保留规范声明身份。")
            }
        }
    }

    /** 一次配置全部位置，使同一 tuple 的多个导航结果可在同一份 PSI 中比较身份。 */
    private fun configureSource(source: String): Map<String, Int> {
        val offsets = mutableMapOf<String, Int>()
        var removedLength = 0
        for (marker in CARET_MARKER.findAll(source)) {
            val name = marker.groupValues[1]
            checkAssertEquals(null, offsets.put(name, marker.range.first - removedLength), "重复标记 $name")
            removedLength += marker.value.length
        }
        configureCangJieByText(source.replace(CARET_MARKER, ""))
        return offsets
    }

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

        val MULTIPLE_RESOURCE_HOST = """
            package sample.pattern.docs
            class ManagedResource <: Resource {
                public func isClosed(): Bool { true }
                public func close(): Unit {}
            }
            func resourceHosts(): Unit {
                try (fi<caret_firstDeclaration>rst: ManagedResource = ManagedResource(),
                     se<caret_secondDeclaration>cond = ManagedResource()) {
                    let firstAlias = fi<caret_firstUsage>rst
                    let secondAlias = se<caret_secondUsage>cond
                }
            }
        """.trimIndent()

        val RESOURCE_TYPE_HOST = """
            package sample.pattern.docs
            class Managed<caret_typeDeclaration>Resource <: Resource {
                public func isClosed(): Bool { true }
                public func close(): Unit {}
            }
            func resourceHost(): Unit {
                try (reso<caret_resourceDeclaration>urce: Managed<caret_resourceType>Resource = ManagedResource()) {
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

        const val NAVIGATION_FLAGS = TargetElementUtil.ELEMENT_NAME_ACCEPTED or TargetElementUtil.REFERENCED_ELEMENT_ACCEPTED
        val CARET_MARKER = Regex("<caret_(\\w+)>")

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

        val LOCAL_TUPLE = """
            package sample.sessions.patterns

            func consumePair(pair: (Int64, Int64)): Int64 {
                let (le<caret_leftDeclaration>ft, ri<caret_rightDeclaration>ght) = pair
                return le<caret_leftUsage>ft + ri<caret_rightUsage>ght
            }
        """.trimIndent()

        val GLOBAL_ENUM = """
            package sample.pattern.docs
            enum Parcel { | Pac<caret_packetDeclaration>ket(Int64, String) }
            var Pac<caret_packetPattern>ket(se<caret_serialDeclaration>rial, cap<caret_captionDeclaration>tion) = Pac<caret_packetUsage>ket(1, "two")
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
