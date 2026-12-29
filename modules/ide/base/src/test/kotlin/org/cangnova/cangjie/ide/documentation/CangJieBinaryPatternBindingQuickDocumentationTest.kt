@file:OptIn(
    org.cangnova.cangjie.analysis.api.CaNonPublicApi::class,
    org.cangnova.cangjie.analysis.api.CaAllowAnalysisOnEdt::class,
    org.cangnova.cangjie.psi.CjNonPublicApi::class,
    org.cangnova.cangjie.psi.CjImplementationDetail::class,
)

package org.cangnova.cangjie.ide.documentation

import com.intellij.lang.documentation.DocumentationMarkup.DEFINITION_END
import com.intellij.lang.documentation.DocumentationMarkup.DEFINITION_START
import com.intellij.lang.documentation.ide.IdeDocumentationTargetProvider
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.platform.backend.documentation.impl.computeDocumentationBlocking
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.psi.util.PsiTreeUtil
import org.cangnova.cangjie.analysis.api.analyze
import org.cangnova.cangjie.analysis.api.permissions.allowAnalysisOnEdt
import org.cangnova.cangjie.analysis.api.symbols.CaCallableSymbol
import org.cangnova.cangjie.analysis.api.symbols.CaEnumConstructorSymbol
import org.cangnova.cangjie.analysis.api.symbols.CaFieldSymbol
import org.cangnova.cangjie.analysis.api.symbols.CaPatternBindingSymbol
import org.cangnova.cangjie.analysis.api.symbols.CaSymbolLocation
import org.cangnova.cangjie.analysis.api.symbols.CaSymbolOrigin
import org.cangnova.cangjie.analysis.api.symbols.CaSymbolVisibility
import org.cangnova.cangjie.analysis.api.symbols.bindingSymbol
import org.cangnova.cangjie.analysis.api.symbols.symbol
import org.cangnova.cangjie.analysis.decompiled.psi.file.CjDecompiledFile
import org.cangnova.cangjie.psi.CjDeclaration
import org.cangnova.cangjie.psi.CjElement
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjNamedPattern
import org.cangnova.cangjie.psi.CjBindingPattern
import org.cangnova.cangjie.psi.CjReferenceExpression
import org.cangnova.cangjie.test.CangJieConfigLibraryUtil
import org.cangnova.cangjie.test.CangJieLightPlatformCodeInsightFixtureTestCase
import org.cangnova.cangjie.test.CangJiePluginTestCaseBase
import org.cangnova.cangjie.test.CangJieStdlibLightProjectDescriptor
import java.nio.file.Files
import java.nio.file.Path
import java.util.Base64
import kotlin.test.assertContains
import kotlin.test.assertEquals as checkAssertEquals
import kotlin.test.assertFalse as checkAssertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull as assertDocumentationPresent
import kotlin.test.assertNotSame as checkAssertNotSame
import kotlin.test.assertSame as checkAssertSame
import kotlin.test.assertTrue as checkAssertTrue
import kotlin.test.fail

/**
 * 用官方 cjc 1.0.5 的 CJO 验证二进制模式绑定在真实平台光标入口上的 Quick Doc。
 * CJO 已将全局解构展开为独立 wire 声明；这里只断言签名与所属身份，不假定 CDoc 或初始化器源码。
 */
class CangJieBinaryPatternBindingQuickDocumentationTest : CangJieLightPlatformCodeInsightFixtureTestCase() {
    // 官方库的导入表包含 std.core，使用真实标准库装配；库本身仍只有 CJO 根。
    override fun getProjectDescriptor(): LightProjectDescriptor = CangJieStdlibLightProjectDescriptor.INSTANCE

    private var binaryLibraryName: String? = null
    private var binaryDirectory: Path? = null
    private lateinit var binaryFile: VirtualFile
    private lateinit var decompiledFile: CjDecompiledFile

    override fun setUp() {
        super.setUp()
        // 沿用测试支撑层的主仓定位约定，读取原 fixture；不复制或重新编译其仓颉源码。
        val fixture = CangJiePluginTestCaseBase.locateRepositoryRoot().resolve(
            "cfir/cfir-serialization/testResources/cjo-wire/$BINARY_FILE_NAME.b64",
        )
        val bytes = Base64.getDecoder().decode(Files.readString(fixture, Charsets.UTF_8).trim())
        val directory = Files.createTempDirectory("cangjie-binary-pattern-docs-")
        binaryDirectory = directory
        Files.write(directory.resolve(BINARY_FILE_NAME), bytes)
        VfsRootAccess.allowRootAccess(testRootDisposable, directory.toString())

        val root = assertDocumentationPresent(
            LocalFileSystem.getInstance().refreshAndFindFileByNioFile(directory),
        )
        binaryFile = assertDocumentationPresent(root.findChild(BINARY_FILE_NAME))
        val module = ModuleManager.getInstance(project).modules.single()
        val libraryName = "official-cjo-patterns-${getTestName(true)}"
        binaryLibraryName = libraryName
        val library = CangJieConfigLibraryUtil.addLibrary(module, libraryName, root)
        checkAssertEquals(listOf(root), library.getFiles(OrderRootType.CLASSES).toList())
        checkAssertTrue(library.getFiles(OrderRootType.SOURCES).isEmpty(), "只挂载 CJO，不提供源码孪生根。")

        // 实际 decompiler/view provider 生成 PSI；不能把反编译文本重新 configureByText。
        decompiledFile = assertIs<CjDecompiledFile>(PsiManager.getInstance(project).findFile(binaryFile))
        checkAssertTrue(decompiledFile.isCompiled)
        checkAssertEquals(PACKAGE, decompiledFile.packageFqName.asString())
    }

    override fun tearDown() {
        try {
            binaryLibraryName?.let { name ->
                CangJieConfigLibraryUtil.removeLibrary(ModuleManager.getInstance(project).modules.single(), name)
            }
        } finally {
            try {
                super.tearDown()
            } finally {
                binaryDirectory?.toFile()?.deleteRecursively()
            }
        }
    }

    fun testBinaryFirstGlobalUsage() {
        withSourceCarets(GLOBAL_USES) { offsets ->
            assertDocumentation(targetAt(offsets.getValue("first")), FIRST_GLOBAL)
        }
    }

    fun testBinarySecondGlobalUsage() {
        withSourceCarets(GLOBAL_USES) { offsets ->
            assertDocumentation(targetAt(offsets.getValue("second")), SECOND_GLOBAL)
        }
    }

    fun testBinaryGlobalConstUsage() {
        withSourceCarets(GLOBAL_USES) { offsets ->
            assertDocumentation(targetAt(offsets.getValue("limit")), GLOBAL_LIMIT)
        }
    }

    fun testTwoImportedAliasesRestoreTheSameBinaryLeaf() {
        withSourceCarets(ALIAS_USES) { offsets ->
            val first = assertDocumentation(targetAt(offsets.getValue("firstAlias")), FIRST_GLOBAL)
            val second = assertDocumentation(targetAt(offsets.getValue("secondAlias")), FIRST_GLOBAL)
            checkAssertSame(first, second, "不同导入别名必须恢复同一 CJO 声明叶子。")
            checkAssertSame(binaryGlobalLeaf(FIRST_GLOBAL.name), first)
        }
    }

    fun testCompiledGlobalBinderNamesHaveQuickDocumentation() {
        // 编辑器直接打开原 CJO；caret 必须命中 compiled PSI 中的 binder 名字。
        myFixture.openFileInEditor(binaryFile)
        checkAssertSame(decompiledFile, myFixture.file)
        allowAnalysisOnEdt {
            for (expected in listOf(FIRST_GLOBAL, SECOND_GLOBAL, GLOBAL_LIMIT)) {
                val leaf = binaryGlobalLeaf(expected.name)
                val identifier = assertDocumentationPresent(leaf.nameIdentifier)
                val target = targetAt(identifier.textRange.startOffset + identifier.textLength / 2)
                checkAssertSame(leaf, target.element)
                // 仓颉 CJO 保持静态二进制声明模型，直接打开库文件也不能改成源码来源。
                checkAssertSame(leaf, assertDocumentation(target, expected, CaSymbolOrigin.LIBRARY))
            }
        }
    }

    fun testBinaryGlobalsKeepDistinctCanonicalLeaves() {
        withSourceCarets(GLOBAL_USES) { offsets ->
            val leaves = listOf("first" to FIRST_GLOBAL, "second" to SECOND_GLOBAL, "limit" to GLOBAL_LIMIT)
                .map { (position, expected) ->
                    assertDocumentation(targetAt(offsets.getValue(position)), expected)
                }
            for (first in leaves.indices) {
                for (second in first + 1 until leaves.size) {
                    checkAssertNotSame(leaves[first], leaves[second], "不同 wire global 不得归并为同一绑定。")
                    checkAssertFalse(leaves[first].textRange.intersects(leaves[second].textRange))
                }
            }
        }
    }

    fun testBinaryInstanceFieldRetainsFieldOwnership() {
        withSourceCarets(MEMBER_USES) { offsets ->
            assertDocumentation(targetAt(offsets.getValue("member")), MEMBER_VALUE)
        }
    }

    fun testBinaryStaticFieldRetainsFieldOwnership() {
        withSourceCarets(MEMBER_USES) { offsets ->
            assertDocumentation(targetAt(offsets.getValue("shared")), SHARED_VALUE)
        }
    }

    fun testBinaryEnumConstructorRetainsEnumOwnership() {
        withSourceCarets(MEMBER_USES) { offsets ->
            assertDocumentation(targetAt(offsets.getValue("ready")), READY)
        }
    }

    /** HINT/FULL 与两种 pointer 都消费平台实际返回的 target。 */
    private fun assertDocumentation(
        target: CangJieDocumentationTarget,
        expected: Expected,
        expectedOrigin: CaSymbolOrigin = CaSymbolOrigin.LIBRARY,
    ): PsiElement {
        val file = assertIs<CjFile>(myFixture.file)
        val targetPointer = target.createPointer()
        val restoredTarget = assertIs<CangJieDocumentationTarget>(assertDocumentationPresent(targetPointer.dereference()))
        checkAssertSame(target.element, restoredTarget.element)

        val (symbolPointer, canonicalPsi) = analyze(file) {
            val element = assertIs<CjElement>(target.element)
            val symbol = when (element) {
                is CjNamedPattern -> element.bindingSymbol
                is CjReferenceExpression -> element.resolveToSymbol()
                is CjDeclaration -> element.symbol
                else -> fail("Unexpected caret target: ${element::class.qualifiedName}")
            }
            val callable = assertIs<CaCallableSymbol>(symbol)
            checkAssertEquals(expectedOrigin, callable.origin)
            checkAssertEquals(CaSymbolVisibility.PUBLIC, callable.visibility)
            val id = assertDocumentationPresent(callable.callableId)
            checkAssertEquals(PACKAGE, id.packageName.asString())
            checkAssertEquals(expected.name, id.callableName.asString())
            checkAssertEquals(expected.owner, id.className?.asString())
            when (expected.family) {
                Family.BINDING -> {
                    val binding = assertIs<CaPatternBindingSymbol>(callable)
                    checkAssertEquals(CaSymbolLocation.TOP_LEVEL, binding.location)
                    checkAssertEquals(expected.isConst, binding.isConst)
                    if (!expected.isConst) checkAssertFalse(binding.isLet)
                }
                Family.FIELD -> {
                    val field = assertIs<CaFieldSymbol>(callable)
                    checkAssertEquals(CaSymbolLocation.CLASS, field.location)
                    checkAssertEquals(expected.isStatic, field.isStatic)
                    checkAssertFalse(field.isConst)
                    checkAssertFalse(field.isLet)
                }
                Family.CONSTRUCTOR -> {
                    val constructor = assertIs<CaEnumConstructorSymbol>(callable)
                    checkAssertEquals("$PACKAGE.State", constructor.containingEnumClassId?.asSingleFqName()?.asString())
                    checkAssertTrue(constructor.payloadTypes.isEmpty())
                }
            }
            val psi = assertDocumentationPresent(callable.psi)
            checkAssertSame(decompiledFile, assertIs<CjDecompiledFile>(psi.containingFile))
            if (expected.family == Family.BINDING) {
                checkAssertSame(binaryGlobalLeaf(expected.name), assertIs<CjNamedPattern>(psi))
            }
            callable.createPointer() to psi
        }

        // 进入新的 Analysis API 生命周期，确保符号 pointer 仍恢复到同一反编译规范叶子。
        analyze(file) {
            val restoredSymbol = assertDocumentationPresent(symbolPointer.restoreSymbol(this))
            checkAssertSame(canonicalPsi, restoredSymbol.psi)
        }
        val hint = assertDocumentationPresent(restoredTarget.computeDocumentationHint(), "${expected.name} HINT")
        val full = assertDocumentationPresent(
            computeDocumentationBlocking(targetPointer)?.html, "${expected.name} FULL",
        )
        for (html in listOf(hint, full)) {
            val definition = html.definition()
            assertContains(definition, expected.signature)
            assertContains(html.plainText(), expected.owner?.let { "$PACKAGE.$it" } ?: PACKAGE)
            checkAssertFalse(Regex("\\blocal\\b").containsMatchIn(definition), definition)
            checkAssertEquals(expected.isStatic, Regex("\\bstatic\\b").containsMatchIn(definition), definition)
            if (expected.family == Family.CONSTRUCTOR) {
                checkAssertFalse(Regex("\\b(?:let|var|const|prop)\\s+Ready\\b").containsMatchIn(definition), definition)
            }
        }
        checkAssertEquals(hint.definition(), full.definition(), expected.name)
        return canonicalPsi
    }

    /** 使用真实 editor caret；禁止直接构造文档 target 绕过平台提取。 */
    private fun targetAt(offset: Int): CangJieDocumentationTarget {
        myFixture.editor.caretModel.moveToOffset(offset)
        val targets = IdeDocumentationTargetProvider.getInstance(project)
            .documentationTargets(myFixture.editor, myFixture.file, myFixture.editor.caretModel.offset)
        checkAssertEquals(1, targets.size, "caret=$offset")
        return assertIs<CangJieDocumentationTarget>(targets.single())
    }

    private fun binaryGlobalLeaf(name: String): CjBindingPattern =
        PsiTreeUtil.findChildrenOfType(decompiledFile, CjBindingPattern::class.java).single { it.name == name }

    /** 同一源文件内移动多个 caret，避免重配置文件使别名 pointer 提前失效。 */
    private fun withSourceCarets(source: String, assertions: (Map<String, Int>) -> Unit) {
        val offsets = linkedMapOf<String, Int>()
        val cleanSource = buildString {
            var previousEnd = 0
            for (marker in CARET_MARKER.findAll(source)) {
                append(source, previousEnd, marker.range.first)
                val name = marker.groupValues[1]
                checkAssertFalse(offsets.containsKey(name), "Repeated caret: $name")
                offsets[name] = length
                previousEnd = marker.range.last + 1
            }
            append(source, previousEnd, source.length)
        }
        configureCangJieByText(cleanSource)
        allowAnalysisOnEdt { assertions(offsets) }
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

    private enum class Family { BINDING, FIELD, CONSTRUCTOR }

    private data class Expected(
        val name: String,
        val signature: String,
        val family: Family = Family.BINDING,
        val owner: String? = null,
        val isStatic: Boolean = false,
        val isConst: Boolean = false,
    )

    private companion object {
        const val PACKAGE = "goal.patterns.library"
        const val BINARY_FILE_NAME = "$PACKAGE.cjo"
        val CARET_MARKER = Regex("<caret_(\\w+)>")
        val FIRST_GLOBAL = Expected("firstGlobal", "var firstGlobal: Int64")
        val SECOND_GLOBAL = Expected("secondGlobal", "var secondGlobal: Bool")
        val GLOBAL_LIMIT = Expected("globalLimit", "const globalLimit: Int64", isConst = true)
        val MEMBER_VALUE = Expected("memberValue", "var memberValue: Int64", Family.FIELD, owner = "Holder")
        val SHARED_VALUE = Expected(
            "sharedValue", "var sharedValue: Int64", Family.FIELD, owner = "Holder", isStatic = true,
        )
        val READY = Expected("Ready", "Ready", Family.CONSTRUCTOR, owner = "State")

        val GLOBAL_USES = """
            package sample.binary.pattern.docs
            import goal.patterns.library.firstGlobal
            import goal.patterns.library.secondGlobal
            import goal.patterns.library.globalLimit
            func readFirst(): Int64 { return fir<caret_first>stGlobal }
            func readSecond(): Bool { return sec<caret_second>ondGlobal }
            func readLimit(): Int64 { return glo<caret_limit>balLimit }
        """.trimIndent()

        val ALIAS_USES = """
            package sample.binary.pattern.docs
            import goal.patterns.library.firstGlobal as firstAlias
            import goal.patterns.library.firstGlobal as secondAlias
            func readFirstAlias(): Int64 { return fir<caret_firstAlias>stAlias }
            func readSecondAlias(): Int64 { return sec<caret_secondAlias>ondAlias }
        """.trimIndent()

        val MEMBER_USES = """
            package sample.binary.pattern.docs
            import goal.patterns.library.Holder
            import goal.patterns.library.State
            func readMember(holder: Holder): Int64 { return holder.mem<caret_member>berValue }
            func readShared(): Int64 { return Holder.sha<caret_shared>redValue }
            func ready(): State { return State.Re<caret_ready>ady }
        """.trimIndent()
    }
}
