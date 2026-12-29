package org.cangnova.cangjie.ide.quickfix

import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.application.ReadAction
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.codeInsight.daemon.impl.HighlightInfo
import org.cangnova.cangjie.ide.references.awaitMacroSnapshotRefresh
import org.cangnova.cangjie.analysis.api.analyze
import org.cangnova.cangjie.analysis.api.components.CaDiagnosticCheckerFilter
import org.cangnova.cangjie.analysis.api.projectStructure.CaModuleProvider
import org.cangnova.cangjie.analysis.api.types.CaPrimitiveType
import org.cangnova.cangjie.cfir.types.PrimitiveTypeKind
import org.cangnova.cangjie.analysis.api.symbols.name
import org.cangnova.cangjie.codeinsight.api.applicators.fixes.CangJieQuickFixService
import org.cangnova.cangjie.codeinsight.api.applicators.fixes.CangJieQuickFixRegistrar
import org.cangnova.cangjie.ide.core.overrideImplement.CangJieOverrideImplementBundle
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjNamedFunction
import org.cangnova.cangjie.psi.CjPsiFactory
import org.cangnova.cangjie.test.CangJieLightCodeInsightFixtureTestCase
import org.cangnova.cangjie.test.CangJieStdlibLightProjectDescriptor
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue
import java.util.concurrent.Callable
import java.util.concurrent.TimeUnit

/**
 * 锁定产品插件中的 quick-fix 装配主链。
 *
 * 这里必须跑在 `product/idea-plugin`：
 * - `CangJieK2QuickFixRegistrar` 通过 plugin xml 扩展点装配；
 * - `CangJieDiagnosticHighlightVisitor` 通过 shipped descriptor 消费 `CangJieQuickFixService`；
 * - 只有产品插件级 light fixture 才能同时覆盖这两条链路。
 */
class CangJieQuickFixRegistrationTest : CangJieLightCodeInsightFixtureTestCase() {
    override fun getProjectDescriptor(): LightProjectDescriptor = CangJieStdlibLightProjectDescriptor.INSTANCE

    /** 类型修复创建的同名表达式片段必须独立解析，且不能使原源码 Analysis token 失效。 */
    @OptIn(org.cangnova.cangjie.analysis.api.CaPlatformInterface::class)
    fun testSameNamedExpressionFragmentsPreserveSourceSessionAndTheirOwnTypes() {
        val file = myFixture.configureByText(
            "fragmentContext.cj",
            "package sample.quickfix\nfunc value(flag: Bool): Int64 { return 42 }",
        ) as CjFile
        awaitMacroSnapshotRefresh(file)
        val future = ApplicationManager.getApplication().executeOnPooledThread(Callable {
            ReadAction.compute<Unit, RuntimeException> {
                analyze(file) {
                    val function = file.declarations.filterIsInstance<CjNamedFunction>().single()
                    val context = requireNotNull(function.bodyBlockExpression).statements.single()
                    val factory = CjPsiFactory(project, markGenerated = false)
                    val booleanFragment = factory.createExpressionCodeFragment("flag", context)
                    val integerFragment = factory.createExpressionCodeFragment("42", context)
                    assertEquals(booleanFragment.name, integerFragment.name)
                    val booleanModule = CaModuleProvider.getModule(project, booleanFragment, useSiteModule = null)
                    val integerModule = CaModuleProvider.getModule(project, integerFragment, useSiteModule = null)
                    assertNotSame(booleanModule, integerModule)
                    assertSame(booleanModule, CaModuleProvider.getModule(project, booleanFragment, useSiteModule = null))
                    assertTrue(token.isValid(), "片段注册不能使原源码会话失效")
                    val booleanKind = analyze(booleanFragment) {
                        (requireNotNull(booleanFragment.getContentElement()).expressionType as CaPrimitiveType).kind
                    }
                    val integerKind = analyze(integerFragment) {
                        (requireNotNull(integerFragment.getContentElement()).expressionType as CaPrimitiveType).kind
                    }
                    assertEquals(PrimitiveTypeKind.BOOLEAN, booleanKind)
                    assertEquals(PrimitiveTypeKind.INT64, integerKind)
                    assertTrue(token.isValid(), "两次片段分析后原源码会话必须仍有效")
                }
            }
        })
        PlatformTestUtil.waitForFuture(future, TimeUnit.SECONDS.toMillis(30))
    }

    /** 未解析赋值的 Alt+Enter 修复必须保留整个写位置，只提供可写局部变量。 */
    fun testUnresolvedAssignmentRenameOffersAndAppliesWritableVariable() {
        myFixture.configureByText(
            "assignmentRenameQuickFix.cj",
            """
            package sample.quickfix

            func mutate(): Unit {
                let marker: Int64 = 0
                var writable: Int64 = 0
                <caret>missing = 1
                let _ = marker
                let _ = writable
            }
            """.trimIndent(),
        )
        assertTrue(highlightErrors().isNotEmpty(), "未解析赋值必须先实际高亮")
        val intentions = myFixture.availableIntentions
        val texts = intentions.map { it.text }
        assertFalse("Rename reference to 'marker'" in texts, "不可变 let 不能作为写位置修复，actual=$texts")
        val actions = intentions.filter { it.text == "Rename reference to 'writable'" }
        assertEquals(1, actions.size, "赋值必须提供合法 var 修复，actual=$texts")
        myFixture.launchAction(actions.single())
        assertTrue(myFixture.file.text.contains("writable = 1"), "修复必须保留完整赋值，actual=${myFixture.file.text}")
        val errors = highlightErrors()
        assertTrue(errors.isEmpty(), "写位置修复后不得遗留错误，actual=${errors.map { it.description }}")
    }

    /** 实际源码索引中的顶层同名变量不能通过 import 修复 obj.missing 的成员访问。 */
    fun testNonCalleeMemberReferenceDoesNotOfferTopLevelImport() {
        myFixture.addFileToProject(
            "lib/missing.cj",
            """
            package lib

            public let missing: Int64 = 42
            """.trimIndent(),
        )
        myFixture.configureByText(
            "memberImportQuickFix.cj",
            """
            package sample.quickfix

            class Box {
                public let marker: Int64 = 42
            }

            func value(box: Box): Int64 {
                return box.<caret>missing
            }
            """.trimIndent(),
        )
        val cjFile = myFixture.file as CjFile
        IndexingTestUtil.waitUntilIndexesAreReady(project)
        val indexed = ApplicationManager.getApplication().executeOnPooledThread<Boolean> {
            runReadAction {
                analyze(cjFile) { getDeclarationsByNamePrefix("missing").any { it.name?.asString() == "missing" } }
            }
        }.get()
        assertTrue(indexed, "测试必须先证明顶层 missing 已进入真实源码索引")
        assertTrue(highlightErrors().isNotEmpty(), "未解析成员必须先实际高亮")
        val texts = myFixture.availableIntentions.map { it.text }
        assertFalse("Add import 'lib.missing'" in texts, "顶层 import 不能修复接收者成员访问，actual=$texts")
    }

    /** 当前调用实参与期望类型约束 Alt+Enter 候选，实际选择泛型 id 后必须通过语义分析。 */
    fun testUnresolvedCallRenameChecksArgumentsAndAppliesGenericFunction() {
        myFixture.configureByText(
            "callRenameQuickFix.cj",
            """
            package sample.quickfix

            func foo(flag: Bool): Int64 { return 0 }
            func foo(): Int64 { return 0 }
            func takeInt(value: Int64): Int64 { return value }
            func id<T>(value: T): T { return value }

            func value(): Int64 {
                return <caret>missing(1)
            }
            """.trimIndent(),
        )
        assertTrue(highlightErrors().isNotEmpty(), "未解析调用必须先实际高亮")
        val intentions = myFixture.availableIntentions
        val texts = intentions.map { it.text }
        assertTrue("Rename reference to 'takeInt'" in texts, "Int64 形参候选必须实际可用，actual=$texts")
        assertFalse("Rename reference to 'foo'" in texts, "Bool 形参或零形参重载都不能接收当前实参，actual=$texts")
        val actions = intentions.filter { it.text == "Rename reference to 'id'" }
        assertEquals(1, actions.size, "当前实参必须使泛型 id 成为合法修复，actual=$texts")
        myFixture.launchAction(actions.single())
        assertTrue(myFixture.file.text.contains("return id(1)"), "必须实际改为泛型函数调用，actual=${myFixture.file.text}")
        val errors = highlightErrors()
        assertTrue(errors.isEmpty(), "泛型 rename 执行后实参与返回类型必须合法，actual=${errors.map { it.description }}")
    }

    /** Type.missing 的修复只提供真实静态成员，选中后保持类型接收者并消除错误。 */
    fun testTypeReceiverRenameOffersAndAppliesOnlyStaticMember() {
        myFixture.configureByText(
            "staticRenameQuickFix.cj",
            """
            package sample.quickfix

            class Box {
                public static var staticValue: Int64 = 42
                public var instanceValue: Int64 = 7
            }

            func value(): Int64 {
                return Box.<caret>noMarker
            }
            """.trimIndent(),
        )
        assertTrue(highlightErrors().isNotEmpty(), "未解析静态成员必须先实际高亮")
        val intentions = myFixture.availableIntentions
        val texts = intentions.map { it.text }
        assertFalse("Rename reference to 'instanceValue'" in texts, "类型接收者不能提供实例字段，actual=$texts")
        val actions = intentions.filter { it.text == "Rename reference to 'staticValue'" }
        assertEquals(1, actions.size, "类型接收者必须提供真实静态字段，actual=$texts")
        myFixture.launchAction(actions.single())
        assertTrue(myFixture.file.text.contains("return Box.staticValue"), "修复必须保留类型接收者，actual=${myFixture.file.text}")
        val errors = highlightErrors()
        assertTrue(errors.isEmpty(), "静态 rename 执行后不得遗留错误，actual=${errors.map { it.description }}")
    }

    /** Alt+Enter 的 rename 候选必须满足真实期望类型，执行后消除未解析引用。 */
    fun testUnresolvedReferenceOffersAndAppliesCompatibleLocalRename() {
        myFixture.configureByText(
            "renameReferenceQuickFix.cj",
            """
            package sample.quickfix

            func value(): Int64 {
                let marker: Int64 = 42
                let wrongType: Bool = false
                return <caret>noMarker
            }
            """.trimIndent(),
        )
        assertTrue(highlightErrors().isNotEmpty(), "未解析引用必须先实际高亮")
        val intentions = myFixture.availableIntentions
        val texts = intentions.map { it.text }
        assertFalse("Rename reference to 'wrongType'" in texts, "Bool 变量不能修复 Int64 返回位置，actual=$texts")
        val actions = intentions.filter { it.text == "Rename reference to 'marker'" }
        assertEquals(1, actions.size, "真实局部变量必须提供 rename 意图，actual=$texts")
        myFixture.launchAction(actions.single())
        assertTrue(myFixture.file.text.contains("return marker"), "rename 必须实际替换引用，actual=${myFixture.file.text}")
        val errors = highlightErrors()
        assertTrue(errors.isEmpty(), "rename 执行后不得遗留或新增错误，actual=${errors.map { it.description }}")
    }

    /** 未导入公开函数通过真实源码索引进入 Alt+Enter，动作写入 import 并使调用可解析。 */
    fun testUnresolvedReferenceOffersAndAppliesIndexedFunctionImport() {
        myFixture.addFileToProject(
            "lib/helper.cj",
            """
            package lib

            public func helper(): Int64 {
                return 42
            }
            """.trimIndent(),
        )
        myFixture.configureByText(
            "functionImportQuickFix.cj",
            """
            package sample.quickfix

            func value(): Int64 {
                return <caret>helper()
            }
            """.trimIndent(),
        )
        assertTrue(highlightErrors().isNotEmpty(), "未导入函数必须先实际高亮")
        val intentions = myFixture.availableIntentions
        val actions = intentions.filter { it.text == "Add import 'lib.helper'" }
        assertEquals(1, actions.size, "真实索引必须为公开 helper 函数提供导入意图，actual=${intentions.map { it.text }}")
        myFixture.launchAction(actions.single())
        assertTrue(myFixture.file.text.contains("import lib.helper"), "导入动作必须实际写入文件，actual=${myFixture.file.text}")
        val errors = highlightErrors()
        assertTrue(errors.isEmpty(), "添加真实 import 后调用必须正常解析，actual=${errors.map { it.description }}")
    }

    /** 仓颉无 return 关键字的尾值诊断也必须经 Alt+Enter 修改真正的函数返回类型。 */
    fun testImplicitTailOffersAndAppliesFunctionReturnTypeFix() {
        myFixture.configureByText(
            "implicitTailTypeQuickFix.cj",
            """
            package sample.quickfix

            func value(): Int64 {
                <caret>false
            }
            """.trimIndent(),
        )
        val errors = highlightErrors()
        assertTrue(errors.isNotEmpty(), "不兼容的真实尾值必须产生类型诊断")
        val intentions = myFixture.availableIntentions
        val actions = intentions.filter { it.text == "Change return type to 'Bool'" }
        assertEquals(1, actions.size, "Alt+Enter 必须识别隐式返回目标，actual=${intentions.map { it.text }}")
        myFixture.launchAction(actions.single())
        assertTrue(myFixture.file.text.contains("func value(): Bool"), "必须修改实际函数返回类型，actual=${myFixture.file.text}")
        val remainingErrors = highlightErrors()
        assertTrue(remainingErrors.isEmpty(), "执行尾值类型修复后必须移除错误，actual=${remainingErrors.map { it.description }}")
    }

    /** Alt+Enter 的普通高亮修复必须实际修改普通函数返回类型，并清除原始类型错误。 */
    fun testCannotConvertLiteralOffersAndAppliesFunctionReturnTypeFix() {
        assertRegisteredTypeFix(
            """
            package sample.quickfix

            func value(): Int64 {
                return <caret>false
            }
            """.trimIndent(),
            "Change return type to 'Bool'",
            "func value(): Bool",
        )
    }

    /** 单名局部变量的字面量转换失败必须由实际可用意图修改声明类型。 */
    fun testCannotConvertLiteralOffersAndAppliesVariableTypeFix() {
        assertRegisteredTypeFix(
            """
            package sample.quickfix

            func use(): Unit {
                let value: Int64 = <caret>false
                let _ = value
            }
            """.trimIndent(),
            "Change type to 'Bool'",
            "let value: Bool = false",
        )
    }

    /** 多个 return 的共同真实类型仍可通过 Alt+Enter 修复，不能只修当前字面量。 */
    fun testFunctionReturnTypeFixSatisfiesEveryReturn() {
        assertRegisteredTypeFix(
            """
            package sample.quickfix

            func value(flag: Bool): Int64 {
                if (flag) {
                    return <caret>false
                }
                return true
            }
            """.trimIndent(),
            "Change return type to 'Bool'",
            "func value(flag: Bool): Bool",
        )
    }

    /** 入口函数只允许整数或 Unit 返回类型，不能在 Alt+Enter 中提供非法 Bool 签名。 */
    fun testMainReturnTypeErrorDoesNotOfferInvalidBoolTypeFix() {
        myFixture.configureByText(
            "mainTypeQuickFix.cj",
            """
            package sample.quickfix

            main(): Int64 {
                return <caret>false
            }
            """.trimIndent(),
        )
        assertTrue(highlightErrors().isNotEmpty(), "main 返回 Bool 必须实际诊断")
        val texts = myFixture.availableIntentions.map { it.text }
        assertFalse(texts.any { it.startsWith("Change return type") }, "main 不能提供改为 Bool 的签名修复，actual=$texts")
    }

    /** 同一函数还有 Int64 return 时，改为 Bool 会制造新错误，普通意图列表必须排除此动作。 */
    fun testMixedReturnsDoNotOfferInvalidFunctionTypeFix() {
        myFixture.configureByText(
            "mixedReturnTypeQuickFix.cj",
            """
            package sample.quickfix

            func value(flag: Bool): Int64 {
                if (flag) {
                    return <caret>false
                }
                return 42
            }
            """.trimIndent(),
        )
        assertTrue(highlightErrors().isNotEmpty(), "混合返回类型必须实际诊断")
        val texts = myFixture.availableIntentions.map { it.text }
        assertFalse(texts.any { it.startsWith("Change return type") }, "不能用当前 return 的类型替代整函数义务，actual=$texts")
    }

    /** 等待真实宏构造和刷新完成，再运行保持 dirty scope 不变的 fixture 高亮断言。 */
    private fun highlightErrors(): List<HighlightInfo> {
        awaitMacroSnapshotRefresh(myFixture.file as CjFile)
        return myFixture.doHighlighting(HighlightSeverity.ERROR)
    }

    /** 验证产品描述符、高亮注册、普通意图呈现和 ModCommand 执行的完整通道。 */
    private fun assertRegisteredTypeFix(source: String, expectedAction: String, expectedDeclaration: String) {
        myFixture.configureByText("typeQuickFix.cj", source)
        val errors = highlightErrors()
        assertTrue(
            errors.any { it.description?.contains("CANNOT_CONVERT_LITERAL") == true },
            "必须先产生真实字面量转换诊断，actual=${errors.map { it.description }}",
        )
        val intentions = myFixture.availableIntentions
        val actions = intentions.filter { it.text == expectedAction }
        assertEquals(1, actions.size, "Alt+Enter 必须呈现恰好一个目标修复，actual=${intentions.map { it.text }}")
        myFixture.launchAction(actions.single())
        assertTrue(myFixture.file.text.contains(expectedDeclaration), "修复必须实际修改目标声明，actual=${myFixture.file.text}")
        val remainingErrors = highlightErrors()
        assertTrue(remainingErrors.isEmpty(), "执行类型修复后不得遗留或新增错误，actual=${remainingErrors.map { it.description }}")
    }

    fun testAbstractMemberNotImplementedRegistersImplementMembersQuickFix() {
        myFixture.configureByText(
            "implementMembersQuickFix.cj",
            """
            package sample.quickfix

            interface Worker {
                func work(): Int64
            }

            class <caret>WorkerImpl <: Worker {
            }
            """.trimIndent(),
        )

        assertTrue(
            CangJieQuickFixRegistrar.allQuickFixesList().isNotEmpty(),
            "产品插件环境必须加载 codeinsight.quickfix.registrar 扩展。",
        )

        val errors = highlightErrors()
        assertTrue(
            errors.any { highlight -> highlight.description?.contains("ABSTRACT_MEMBER_NOT_IMPLEMENTED") == true },
            "抽象成员未实现时必须先产出 ABSTRACT_MEMBER_NOT_IMPLEMENTED 诊断，quick-fix 才有注册入口。",
        )

        val quickFixText = CangJieOverrideImplementBundle.message("implement.members.handler.family")
        val cjFile = myFixture.file as CjFile
        // Implement Members 已迁到 lazy 通道（重修复延迟计算，避免拖慢高亮），
        // 这里必须断言 lazy 入口而不是 getQuickFixesFor / availableIntentions。
        val directQuickFixTexts = ApplicationManager.getApplication().executeOnPooledThread<List<String>> {
            runReadAction {
                analyze(cjFile) {
                    val abstractMemberNotImplemented = cjFile
                        .collectDiagnostics(CaDiagnosticCheckerFilter.ONLY_COMMON_CHECKERS)
                        .single { it.factoryName == "ABSTRACT_MEMBER_NOT_IMPLEMENTED" }
                    with(CangJieQuickFixService.getInstance()) {
                        getLazyQuickFixesFor(abstractMemberNotImplemented)
                            .onEach { action ->
                                assertTrue(
                                    action.isAvailable(project, myFixture.editor, cjFile),
                                    "延迟 ModCommand 修复必须在真实编辑器上下文中可用",
                                )
                            }
                            .map { it.text }
                    }
                }
            }
        }.get()
        assertTrue(
            quickFixText in directQuickFixTexts,
            "CangJieQuickFixService 必须在 lazy 通道为 ABSTRACT_MEMBER_NOT_IMPLEMENTED 产出 Implement Members，actual=$directQuickFixTexts",
        )

        // lazy 修复不进入 availableIntentions（普通通道）；通过平台公开的 lazy 注册标志验证接线。
        val highlightWithLazyFix = highlightErrors().singleOrNull { highlight ->
            highlight.description?.contains("ABSTRACT_MEMBER_NOT_IMPLEMENTED") == true
        }
        assertNotNull(highlightWithLazyFix, "高亮必须包含 ABSTRACT_MEMBER_NOT_IMPLEMENTED 条目")
        assertTrue(
            highlightWithLazyFix!!.hasLazyQuickFixes(),
            "ABSTRACT_MEMBER_NOT_IMPLEMENTED 高亮必须挂上 lazy quick-fix 注册",
        )
    }
}
