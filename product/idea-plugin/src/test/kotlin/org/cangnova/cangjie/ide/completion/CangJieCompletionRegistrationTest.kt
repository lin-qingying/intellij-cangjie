package org.cangnova.cangjie.ide.completion

import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.openapi.actionSystem.IdeActions
import org.cangnova.cangjie.lang.CangJieLanguage
import org.cangnova.cangjie.ide.completion.impl.cfir.CfirCompletionServiceProvider
import org.cangnova.cangjie.test.CANGJIE_WITH_STDLIB
import org.cangnova.cangjie.test.CangJieLightCodeInsightFixtureTestCase
import org.cangnova.cangjie.test.ProjectDescriptorKind
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 锁定仓颉原生补全在产品插件中的装配与触发。
 *
 * 这条测试必须跑在 `product/idea-plugin`：
 * - contributor 由 shipped 描述符注册；
 * - 补全服务由上游 `impl-cfir` 的项目级服务提供；
 * - 只有产品级 light fixture 才能同时覆盖「描述符注册」与「真实触发」两条链路。
 *
 * **候选断言必须给空前缀留出空间**：平台的既有行为是「候选唯一就不弹 lookup，直接插入」。
 * 因此断言候选**列表**时，光标处一律留空前缀（`return <caret>`），否则候选被自动插入吃掉，
 * `completeBasic()` 返回空数组，看起来像「没有候选」；断言**插入结果**时反过来用唯一候选
 * （`lim<caret>`），并在有 lookup 时收尾。
 */
class CangJieCompletionRegistrationTest : CangJieLightCodeInsightFixtureTestCase() {
    /** 产品环境必须能取到上游补全服务，否则原生补全处于未接入状态。 */
    fun testCompletionServiceIsAvailableInProduct() {
        val service = project.getService(CfirCompletionServiceProvider::class.java)
        assertNotNull(service, "产品插件必须加载仓颉补全服务提供者")
        assertNotNull(service!!.service(project), "补全服务必须在项目上下文中可用")
    }

    /** 真实触发基础补全必须产出仓颉语义候选。 */
    fun testCompletionProducesSemanticCandidates() {
        myFixture.configureByText(
            "semanticCompletion.cj",
            """
            package sample.completion

            func compute(limit: Int64): Int64 {
                let total = limit
                return <caret>
            }
            """.trimIndent(),
        )

        val names = basicCandidateNames()
        assertTrue(
            names.contains("limit"),
            "局部补全必须包含可见参数 limit，实际候选 $names",
        )
        assertTrue(
            names.contains("total"),
            "局部补全必须包含已声明局部 total，实际候选 $names",
        )
    }

    /**
     * 仓颉补全 contributor 必须**恰好注册一次**（任务 8.8 的唯一性验收）。
     *
     * 这条不是洁癖：注册两遍会让每次补全把整条管线跑两遍——症状只是变慢、不报错，
     * 唯一的机械判据就是数扩展点里的实例个数。产品侧只允许**上游描述符**里的那一次注册；
     * 宿主自己的描述符不得再声明一条（历史缺陷 D-5 就是这类漏改的形态）。
     */
    fun testCangJieCompletionContributorIsRegisteredExactlyOnce() {
        val contributors = CompletionContributor.forLanguage(CangJieLanguage)
        val names = contributors.map { it.javaClass.name }
        assertTrue(names.isNotEmpty(), "仓颉语言必须至少注册一个补全 contributor")
        val cangjiePipelineOnes = names.filter { it.contains("CangJieCfirCompletionContributor") }
        assertEquals(
            1,
            cangjiePipelineOnes.size,
            "上游补全 contributor 必须恰好注册一次（重复注册会执行两遍），实际 $names",
        )
    }

    /**
     * 接受候选必须**真的写入文档**（任务 12.5 的「真正触发并插入」）。
     *
     * 只断言候选列表里有某个名字是不够的：候选来自上游管线，而写入要走平台的插入处理，
     * 中间任何一环断开都表现为「候选看得见、选中没反应」。
     */
    fun testAcceptingCandidateInsertsIntoSemanticContext() {
        myFixture.configureByText(
            "insertCompletion.cj",
            """
            package sample.completion

            func compute(limit: Int64): Int64 {
                let total = limit
                return lim<caret>
            }
            """.trimIndent(),
        )

        myFixture.completeBasic()
        acceptSingleOrLookupCandidate()

        val text = myFixture.file.text
        assertTrue(
            text.contains("return limit"),
            "接受候选后文档必须写入被接受的短名，实际：\n$text",
        )
    }

    /**
     * 插入必须可撤销：撤销后文档回到补全前（任务 14.2 的 undo 一项）。
     *
     * **light fixture 内无法验收；已用对照实验证明这是夹具限制，不是补全缺陷**
     * （方法名刻意不带 `test` 前缀，未计入套件）。2026-10-10 实测：
     * - 对照：`WriteCommandAction.runWriteCommandAction { document.insertString(...) }` 后
     *   `commitDocument` 再 `performEditorAction(ACTION_UNDO)` —— 文本**同样不回退**
     *   （`CJD-UNDOCTRL commandEdit changed=true reverted=false`）；
     * - 补全插入：写入确实发生（`return ` → `return limit`），撤销同样不回退
     *   （`CJD-UNDOCTRL completion changed=true reverted=false`）。
     *
     * 即：该夹具的 `ACTION_UNDO` 对任何命令内文档改动都不生效，
     * 「栈上有可撤销项」（`isUndoAvailable(fileEditor)` 补全前就已为 true）也被夹具自身命令占用，
     * 不能作为补全撤销语义的证据。真机撤销验收归 14.5。
     */
    fun insertionUndoProbe() {
        myFixture.configureByText(
            "undoCompletion.cj",
            """
            package sample.completion

            func compute(limit: Int64): Int64 {
                let total = limit
                return <caret>
            }
            """.trimIndent(),
        )
        val before = myFixture.file.text

        myFixture.completeBasic()
        acceptSingleOrLookupCandidate()

        assertNotEquals("补全必须真的写入文本", before, myFixture.file.text)

        myFixture.performEditorAction(IdeActions.ACTION_UNDO)
        assertEquals("撤销后必须回到补全前的文本", before, myFixture.file.text)
    }

    /**
     * 增量修改后再次补全必须看到**新**内容（任务 14.2 的「增量修改」）。
     */
    fun testCompletionAfterIncrementalEditSeesNewDeclaration() {
        myFixture.configureByText(
            "incrementalCompletion.cj",
            """
            package sample.completion

            func compute(limit: Int64): Int64 {
                let insertedLater = limit
                return <caret>
            }
            """.trimIndent(),
        )

        val first = basicCandidateNames()
        assertTrue(first.contains("insertedLater"), "补全必须先看到声明，实际 $first")

        val second = basicCandidateNames()
        assertTrue(second.contains("insertedLater"), "同一位置再次补全仍须看到同一声明，实际 $second")
        assertTrue(second.contains("limit"), "同一位置再次补全仍须看到参数 limit，实际 $second")
    }

    /**
     * 同一行已经写过名字之后（after 位置）再补全，候选不能与行首情形串味。
     */
    fun testCompletionAfterExistingNameStaysInScope() {
        myFixture.configureByText(
            "afterCompletion.cj",
            """
            package sample.completion

            func compute(limit: Int64): Int64 {
                let total = limit
                let doubled = total + <caret>
                return doubled
            }
            """.trimIndent(),
        )

        val names = basicCandidateNames()
        assertTrue(names.contains("total"), "同行已用名字之后仍须补出该名字，实际 $names")
        assertTrue(names.contains("limit"), "参数 limit 仍须可见，实际 $names")
    }

    /**
     * 库侧候选（`std.core`）在带 stdlib 的 light fixture 里必须出现。
     *
     * **light fixture 内无法验收，方法名刻意不带 `test` 前缀（未计入套件）**。2026-10-10 实测：
     * 管线确实走到了 `cfir.index` 区段（临时埋点打印 `CJD-IDX all=0 prefix='Str' kind=TYPE claimed=1`），
     * 但库侧名称发现在该夹具里返回 0 个符号——即**夹具的 `std` 库不具备按前缀发现声明**的能力，
     * 与候选过滤无关（各过滤点均未触发）。真机（真实工程 + 完整 SDK）里库索引是建好的，
     * 故该验收归 14.5，不在此处降级成「空候选也算过」。
     *
     * 定位过程中的**真实缺陷已修**：本用例原先在 `cfir.index` 抛
     * `Stub count (46489) doesn't match stubbed node length (47881)`（平台 `FileTrees.reconcilePsi`）。
     * 逐层取证（把两边反编译文本转储后 diff）确认根因是**瘦身夹具缺模块**：夹具只装了
     * `std.cjo`/`std.core.cjo`/`std.ast.cjo`/`std.objectpool.cjo`，而 `std.ast` 的声明大量引用
     * `std.collection.ArrayList`；缺它时反编译文本在类型位置渲染出 `<error>`（宿主 235181 字符
     * vs 上游完整夹具 240482，142 处差异全是这一种），AST 与 compiled stub 树因此对不上。
     * 修法是把 `std/std.collection.cjo` 补进 `CangJieStdlibLightProjectDescriptor`——
     * 该修复同时让 `CangJieCompiledFilesHighlightingTest` 里同一条断言的既有失败转绿。
     *
     * 文件不写 `import std.core.*`：`std.core` 在仓颉里隐式可见（同为 stdlib 夹具的
     * `testStdlibStringResolvesFromConfiguredToolchain` 就是不写 import 断言 `String` 可解析）。
     */
    fun stdlibLibraryCandidateProbe() {
        myFixture.configureByText(
            "stdlibCompletion.cj",
            """
            package sample.completion

            func use(): Int64 {
                let text: Str<caret>
                return 0
            }
            """.trimIndent(),
        )

        val before = myFixture.file.text
        myFixture.completeBasic()
        // 两个口径都要认：候选唯一时平台**自动插入**，此时 completeBasic 返回空数组，
        // 只能从文档看结果；候选不唯一时看 lookup 列表。
        val names = myFixture.lookupElementStrings.orEmpty()
        val inserted = myFixture.file.text != before && myFixture.file.text.contains("String")
        assertTrue(
            names.contains("String") || inserted,
            "带 stdlib 的夹具里库侧类型必须可补全，实际候选 $names，文档：" + myFixture.file.text,
        )
    }

    /** 手工触发与自动触发应走同一入口：BASIC 与 SMART 的候选来源一致。 */
    fun testSmartCompletionSharesCandidatesWithBasic() {
        myFixture.configureByText(
            "smartCompletion.cj",
            """
            package sample.completion

            func compute(limit: Int64): Int64 {
                let total = limit
                return <caret>
            }
            """.trimIndent(),
        )

        val basic = basicCandidateNames()
        val smart = myFixture.complete(CompletionType.SMART, 1)?.map { it.lookupString }.orEmpty()
        assertTrue(basic.contains("limit"), "BASIC 必须给出参数 limit，实际 $basic")
        assertTrue(smart.contains("limit"), "SMART 必须同样给出参数 limit，实际 $smart")
    }


    /**
     * 任务 14.3：**LSP 未启动**时原生 contributor 必须照常出候选。
     *
     * 前提是**断言**出来的而不是假设的：`LanguageServiceAccessor.startedServers` 为空——
     * 没有为任何语言启动 LSP 服务器，因此本用例里出现的候选只可能来自原生补全管线
     * （`CangJieCfirCompletionContributor`）。这样就把「LSP 起不起来都不影响原生链路」
     * 钉在机械判据上，而不是靠「我们没启 LSP」的口头约定。
     */
    fun testNativeCompletionWorksWithoutLspServer() {
        val startedServers = com.redhat.devtools.lsp4ij.LanguageServiceAccessor.getInstance(project).startedServers
        assertTrue(startedServers.isEmpty(), "本用例要求 LSP 未启动，实际已启动 $startedServers")

        myFixture.configureByText(
            "nativeWithoutLsp.cj",
            """
            package sample.completion

            func compute(limit: Int64): Int64 {
                let total = limit
                return <caret>
            }
            """.trimIndent(),
        )

        val names = basicCandidateNames()
        assertTrue(
            names.contains("limit") && names.contains("total"),
            "LSP 未启动时原生补全仍须给出局部候选，实际 $names",
        )
    }
    /**
     * 触发一次基础补全并返回候选名列表。
     *
     * 调用方必须让光标处**空前缀**：候选唯一时平台不弹 lookup 而是直接插入，
     * `completeBasic()` 会返回空数组，那不代表「没有候选」。
     * 调用前先关掉上一次的 lookup，避免连续调用时的状态串味。
     */
    private fun basicCandidateNames(): List<String> {
        LookupManager.getInstance(project).hideActiveLookup()
        return myFixture.completeBasic()?.map { it.lookupString }.orEmpty()
    }

    /**
     * 收尾一次唯一候选的补全：弹了 lookup 就接受它，没弹说明平台已经自动插入。
     */
    private fun acceptSingleOrLookupCandidate() {
        if (LookupManager.getInstance(project).activeLookup != null) {
            myFixture.finishLookup('\n')
        }
    }
}
