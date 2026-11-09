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

package org.cangnova.cangjie.ide.hints

import com.intellij.codeInsight.hints.declarative.CollapseState
import com.intellij.codeInsight.hints.declarative.CollapsiblePresentationTreeBuilder
import com.intellij.codeInsight.hints.declarative.HintFormat
import com.intellij.codeInsight.hints.declarative.InlayActionData
import com.intellij.codeInsight.hints.declarative.InlayPayload
import com.intellij.codeInsight.hints.declarative.InlayPosition
import com.intellij.codeInsight.hints.declarative.InlayTreeSink
import com.intellij.codeInsight.hints.declarative.InlineInlayPosition
import com.intellij.codeInsight.hints.declarative.PresentationTreeBuilder
import com.intellij.codeInsight.hints.declarative.InlayHintsProviderExtensionBean
import com.intellij.codeInsight.hints.declarative.SharedBypassCollector
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.extensions.ExtensionPointName
import org.cangnova.cangjie.messages.CangJieBundle
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.test.CangJieLightPlatformCodeInsightFixtureTestCase
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 验证 IDE 侧 provider 把共享收集器的结果正确转成声明式 presentation。
 *
 * 这里不跑完整的 declarative 渲染管线，而是直接喂一个记录型 [InlayTreeSink]：
 * 断言的是「桥接是否把 offset 与文本原样递出去」。提示内容本身由 `code-insight:hints`
 * 与 `:lsp` 两侧的测试负责，IDE 侧只保证同一份共享结果能落到编辑器。
 *
 * 收集必须在**后台线程的读动作内**执行：Analysis API 禁止在 EDT 上开 session
 * （`ProhibitedAnalysisException`），而生产路径里 declarative pass 本身就跑在后台读动作中。
 */
class CangJieInlayHintsProviderTest : CangJieLightPlatformCodeInsightFixtureTestCase() {
    /**
     * 类型 provider 对无类型标注的局部变量产出 `: Int64`，且位置在变量名之后。
     */
    fun testTypeProviderReportsLocalVariableType() {
        val source = """
            func demo(): Int64 {
                let answer = 42
                return answer
            }
        """.trimIndent()
        configureCangJieByText(source)

        val hint = collectWith(CangJieTypeInlayHintsProvider()).entries.singleHintOrFail(": Int64")

        assertEquals(source.indexOf("answer") + "answer".length, hint.offset)
        // 注意：测试基类是 JUnit3，`assertEquals(message, expected, actual)` 重载优先，
        // 因此带说明的断言一律写成「两参 + assertTrue」，避免 message 被当成 expected。
        assertEquals("hints.type.local.variable", hint.optionId)
    }

    /**
     * 类型 provider 声明的逐项开关必须与实现里的映射、以及 bundle key 三处一致。
     */
    fun testTypeProviderDeclaresPerKindOptions() {
        val bean = ExtensionPointName
            .create<InlayHintsProviderExtensionBean>("com.intellij.codeInsight.declarativeInlayProvider")
            .extensionList
            .single { it.requiredProviderId() == "cangjie.references.types.hints" }

        assertEquals(
            setOf(
                "hints.type.local.variable",
                "hints.type.variable",
                "hints.type.property",
                "hints.type.function.return",
            ),
            bean.options.mapNotNull { it.optionId }.toSet(),
        )
    }

    /**
     * 显式标注类型的声明不产出提示。
     */
    fun testTypeProviderSkipsAnnotatedDeclaration() {
        val source = """
            func demo(): Int64 {
                let answer: Int64 = 42
                return answer
            }
        """.trimIndent()
        configureCangJieByText(source)

        assertTrue(collectWith(CangJieTypeInlayHintsProvider()).entries.isEmpty())
    }

    /**
     * 参数名 provider 只为位置实参产出 `name: ` 前缀，不越界产出类型提示。
     */
    fun testParameterNameProviderReportsArgumentNamesOnly() {
        val source = """
            func greet(value: Int64, times: Int64): Int64 {
                return value * times
            }

            func use(): Int64 {
                return greet(1, 2)
            }
        """.trimIndent()
        configureCangJieByText(source)

        val texts = collectWith(CangJieParameterNameInlayHintsProvider()).entries.map { it.text }
        assertTrue("value: " in texts, "缺少 value 参数名提示，实际 $texts")
        assertTrue("times: " in texts, "缺少 times 参数名提示，实际 $texts")
        assertTrue(texts.none { it.startsWith(": ") }, "参数名 provider 不得产出类型提示，实际 $texts")
    }

    /**
     * 同一 collector 实例被平台对多个元素回调时，整文件收集只跑一趟。
     */
    fun testCollectorCollectsOncePerFile() {
        val source = """
            func demo(): Int64 {
                let answer = 42
                return answer
            }
        """.trimIndent()
        configureCangJieByText(source)

        val file = myFixture.file as CjFile
        val editor = myFixture.editor
        val counts = inBackgroundReadAction {
            val collector = CangJieTypeInlayHintsProvider().createCollector(file, editor) as SharedBypassCollector
            val sink = RecordingInlaySink()
            collector.collectFromElement(file, sink)
            val afterFirst = sink.entries.size
            collector.collectFromElement(file, sink)
            afterFirst to sink.entries.size
        }

        assertTrue(counts.first > 0, "首次收集必须产出提示")
        assertEquals(counts.first, counts.second, "重复回调不得重复收集")
    }

    /**
     * 非仓颉文件不接管。
     */
    fun testNonCangJieFileProducesNoCollector() {
        myFixture.configureByText("plain.txt", "let answer = 42")

        assertEquals(null, CangJieTypeInlayHintsProvider().createCollector(myFixture.file, myFixture.editor))
    }

    /**
     * 值 provider 只为范围端点产出关系符，并挂在 `cangjie.values.ranges` 开关上。
     */
    fun testValueProviderReportsRangeMarkersOnly() {
        val source = """
            func demo(): Int64 {
                var total = 0
                for (i in 0..10) {
                    total += i
                }
                return total
            }
        """.trimIndent()
        configureCangJieByText(source)

        val hints = collectWith(CangJieValueInlayHintsProvider()).entries
        val texts = hints.map { it.text }

        assertTrue(" ≤ " in texts, "缺少起点关系符，实际 $texts")
        assertTrue(" < " in texts, "半开区间终点应为 `<`，实际 $texts")
        assertTrue(
            hints.all { it.optionId == "cangjie.values.ranges" },
            "区间提示必须挂在 cangjie.values.ranges 上，实际 ${hints.map { it.optionId }}",
        )
        assertTrue(texts.none { it.startsWith(": ") }, "值 provider 不得产出类型提示，实际 $texts")
    }

    /**
     * 值 provider 声明的逐项开关必须与实现映射、bundle key 三处一致。
     */
    fun testValueProviderDeclaresRangeOption() {
        val bean = ExtensionPointName
            .create<InlayHintsProviderExtensionBean>("com.intellij.codeInsight.declarativeInlayProvider")
            .extensionList
            .single { it.requiredProviderId() == "cangjie.values.hints" }

        assertEquals(setOf("cangjie.values.ranges"), bean.options.mapNotNull { it.optionId }.toSet())
    }

    /**
     * lambda provider 对隐式返回值产出 `: Int64`，且位置在末表达式之后。
     */
    fun testLambdaProviderReportsImplicitReturnType() {
        val source = """
            func demo() {
                let f = { i: Int64 =>
                    i + 1
                }
            }
        """.trimIndent()
        configureCangJieByText(source)

        val hints = collectWith(CangJieLambdaInlayHintsProvider()).entries

        assertEquals(
            source.indexOf("i + 1") + "i + 1".length,
            hints.singleHintOrFail(": Int64").offset,
        )
        assertTrue(
            hints.all { it.optionId == "hints.lambda.return" },
            "lambda 提示必须挂在 hints.lambda.return 上，实际 ${hints.map { it.optionId }}",
        )
        assertTrue(
            hints.none { it.text == " ≤ " || it.text == " < " },
            "lambda provider 不得产出区间提示，实际 ${hints.map { it.text }}",
        )
    }

    /**
     * lambda provider 声明的逐项开关必须与实现映射、bundle key 三处一致。
     */
    fun testLambdaProviderDeclaresReturnOption() {
        val bean = ExtensionPointName
            .create<InlayHintsProviderExtensionBean>("com.intellij.codeInsight.declarativeInlayProvider")
            .extensionList
            .single { it.requiredProviderId() == "cangjie.lambdas.hints" }

        assertEquals(setOf("hints.lambda.return"), bean.options.mapNotNull { it.optionId }.toSet())
    }

    /**
     * 链式调用 provider 只标多行链上的调用环节，且没有逐项开关（optionId 为 null）。
     */
    fun testCallChainProviderReportsLinkTypes() {
        val source = """
            class Box {
                func first(): Box {
                    return this
                }

                func second(): Box {
                    return this
                }
            }

            func demo(box: Box) {
                box
                    .first()
                    .second()
            }
        """.trimIndent()
        configureCangJieByText(source)

        val hints = collectWith(CangJieCallChainInlayHintsProvider()).entries

        assertEquals(2, hints.size)
        assertEquals(
            listOf(
                source.indexOf(".first()") + ".first()".length,
                source.indexOf(".second()") + ".second()".length,
            ),
            hints.map { it.offset },
        )
        assertTrue(
            hints.all { it.text == ": Box" },
            "链式调用提示应为 `: Box`，实际 ${hints.map { it.text }}",
        )
        assertTrue(
            hints.all { it.optionId == null },
            "链式调用提示没有逐项开关，实际 ${hints.map { it.optionId }}",
        )
    }

    /**
     * 注解 provider 给位置实参补形参名，命名实参不补。
     */
    fun testAnnotationProviderReportsArgumentNames() {
        val source = """
            class Ann {
                Ann(x: Int64, y: Int64) {}
            }

            @Ann(1, 2)
            func demo() {}
        """.trimIndent()
        configureCangJieByText(source)

        val hints = collectWith(CangJieAnnotationInlayHintsProvider()).entries

        assertEquals(listOf("x: ", "y: "), hints.map { it.text })
        assertEquals(
            listOf(source.indexOf("1"), source.indexOf("2")),
            hints.map { it.offset },
        )
        assertTrue(
            hints.all { it.optionId == "hints.annotation.parameter.name" },
            "注解提示必须挂在 hints.annotation.parameter.name 上，实际 ${hints.map { it.optionId }}",
        )
    }

    /**
     * 注解 provider 声明的逐项开关必须与实现映射、bundle key 三处一致。
     */
    fun testAnnotationProviderDeclaresParameterNameOption() {
        val bean = ExtensionPointName
            .create<InlayHintsProviderExtensionBean>("com.intellij.codeInsight.declarativeInlayProvider")
            .extensionList
            .single { it.requiredProviderId() == "cangjie.annotations.hints" }

        assertEquals(
            setOf("hints.annotation.parameter.name"),
            bean.options.mapNotNull { it.optionId }.toSet(),
        )
    }

    /**
     * 三个 provider 必须注册在**声明式** EP 上，且 bean 能实例化出对应实现。
     *
     * 这是一条防回归断言：注册到旧 EP（`codeInsight.inlayProvider`）时，EP 解析与实例化都"成功"，
     * 直到 daemon 创建 inlay hint pass 才抛 `ClassCastException`——编译期和单测都拦不住。
     */
    fun testProvidersRegisteredInDeclarativeEp() {
        val beans = ExtensionPointName
            .create<InlayHintsProviderExtensionBean>("com.intellij.codeInsight.declarativeInlayProvider")
            .extensionList
            .filter { bean -> bean.requiredProviderId().startsWith("cangjie.") }

        assertEquals(
            setOf(
                "cangjie.references.types.hints",
                "cangjie.parameters.hints",
                "cangjie.values.hints",
                "cangjie.lambdas.hints",
                "cangjie.call.chains.hints",
                "cangjie.annotations.hints",
            ),
            beans.map { it.requiredProviderId() }.toSet(),
        )
        assertTrue(
            beans.single { it.requiredProviderId() == "cangjie.references.types.hints" }.instance
                is CangJieTypeInlayHintsProvider,
        )
        assertTrue(
            beans.single { it.requiredProviderId() == "cangjie.parameters.hints" }.instance
                is CangJieParameterNameInlayHintsProvider,
        )
        assertTrue(
            beans.single { it.requiredProviderId() == "cangjie.values.hints" }.instance
                is CangJieValueInlayHintsProvider,
        )
        assertTrue(
            beans.single { it.requiredProviderId() == "cangjie.lambdas.hints" }.instance
                is CangJieLambdaInlayHintsProvider,
        )
        assertTrue(
            beans.single { it.requiredProviderId() == "cangjie.call.chains.hints" }.instance
                is CangJieCallChainInlayHintsProvider,
        )
        assertTrue(
            beans.single { it.requiredProviderId() == "cangjie.annotations.hints" }.instance
                is CangJieAnnotationInlayHintsProvider,
        )
    }

    /**
     * 每个已声明的 provider / option 都必须在 bundle 与预览资源里各有一份。
     *
     * 三处（`<codeInsight.declarativeInlayProvider>` 的 nameKey、`CangJieBundle` 的 key、
     * `inlayProviders/<providerId>/<optionId>.cj`）任何一处缺失，设置页会退化成显示 key 本身
     * 或者预览空白，而 EP 解析、单测都不会报错——只能靠这条断言守。
     */
    fun testProviderResourcesAreConsistent() {
        val beans = ExtensionPointName
            .create<InlayHintsProviderExtensionBean>("com.intellij.codeInsight.declarativeInlayProvider")
            .extensionList
            .filter { bean -> bean.requiredProviderId().startsWith("cangjie.") }

        assertTrue(beans.isNotEmpty(), "至少要有一个仓颉声明式 provider")

        // 一次收全部缺失项：逐个 assert 时修一个才能看到下一个，排查一轮要跑三次。
        val problems = ArrayList<String>()
        for (bean in beans) {
            val providerId = bean.requiredProviderId()
            if (!hasBundleMessage("inlay.$providerId")) {
                problems += "$providerId 缺少 bundle key `inlay.$providerId`"
            }
            if (!resourceExists("inlayProviders/$providerId/preview.cj")) {
                problems += "$providerId 缺少整体预览 inlayProviders/$providerId/preview.cj"
            }
            for (optionId in bean.options.mapNotNull { it.optionId }) {
                if (!hasBundleMessage("inlay.$providerId.$optionId")) {
                    problems += "$providerId 的 $optionId 缺少 bundle key `inlay.$providerId.$optionId`"
                }
                if (!resourceExists("inlayProviders/$providerId/$optionId.cj")) {
                    problems += "$providerId 的 $optionId 缺少逐项预览 inlayProviders/$providerId/$optionId.cj"
                }
            }
        }

        assertTrue(problems.isEmpty(), "资源不一致：\n" + problems.joinToString(separator = "\n"))
    }

    /**
     * bundle 里是否存在该 key（`AbstractBundle` 缺 key 时返回 `!key!`）。
     */
    private fun hasBundleMessage(key: String): Boolean = !CangJieBundle.message(key).startsWith("!")

    /**
     * 资源目录里是否存在该文件。
     */
    private fun resourceExists(path: String): Boolean =
        CangJieBundle::class.java.classLoader.getResource(path) != null

    /**
     * 用给定 provider 收集当前文件的所有提示。
     */
    private fun collectWith(provider: CangJieSharedInlayHintsProvider): RecordingInlaySink {
        val file = myFixture.file as CjFile
        val editor = myFixture.editor
        return inBackgroundReadAction {
            val collector = provider.createCollector(file, editor) as SharedBypassCollector
            val sink = RecordingInlaySink()
            collector.collectFromElement(file, sink)
            sink
        }
    }

    /**
     * 在后台线程的读动作内执行：Analysis API 不允许在 EDT 上开 session。
     */
    private fun <T> inBackgroundReadAction(action: () -> T): T =
        ApplicationManager.getApplication()
            .executeOnPooledThread<T> { ReadAction.compute<T, RuntimeException>(action) }
            .get()

    /**
     * 取出唯一匹配的提示，缺失时带上下文失败。
     */
    private fun List<RecordedHint>.singleHintOrFail(text: String): RecordedHint =
        singleOrNull { it.text == text } ?: error("预期一条 `$text` 提示，实际 $this")
}

/**
 * 记录型 sink：把每条 presentation 的 offset 与文本收集成纯数据，便于断言。
 */
private class RecordingInlaySink : InlayTreeSink {
    /**
     * 已记录的提示。
     */
    val entries: MutableList<RecordedHint> = mutableListOf()

    /**
     * 当前正在其 `whenOptionEnabled` 作用域内产出的 optionId。
     */
    private var activeOptionId: String? = null

    override fun addPresentation(
        position: InlayPosition,
        payloads: List<InlayPayload>?,
        tooltip: String?,
        hintFormat: HintFormat,
        builder: PresentationTreeBuilder.() -> Unit,
    ) {
        val recording = RecordingBuilder()
        recording.builder()
        entries.add(
            RecordedHint(
                offset = (position as InlineInlayPosition).offset,
                text = recording.texts.joinToString(separator = ""),
                optionId = activeOptionId,
            ),
        )
    }

    override fun whenOptionEnabled(optionId: String, block: () -> Unit) {
        val previous = activeOptionId
        activeOptionId = optionId
        try {
            block()
        } finally {
            activeOptionId = previous
        }
    }
}

/**
 * 一条被记录下来的提示。
 */
private data class RecordedHint(
    /** 提示位置。 */
    val offset: Int,
    /** 提示文本。 */
    val text: String,
    /** 产出该提示时所在的逐项开关；没有逐项开关时为 `null`。 */
    val optionId: String?,
)

/**
 * 只记录文本片段的 presentation builder。
 *
 * 声明式 presentation 支持列表/折叠列表/点击作用域等结构，本测试只关心最终文本，
 * 因此所有结构回调都直接下钻，把片段按出现顺序摊平。
 */
private class RecordingBuilder : CollapsiblePresentationTreeBuilder {
    /**
     * 按出现顺序记录的文本片段。
     */
    val texts: MutableList<String> = mutableListOf()

    override fun text(text: String, actionData: InlayActionData?) {
        texts.add(text)
    }

    override fun list(presentation: PresentationTreeBuilder.() -> Unit) {
        presentation()
    }

    override fun clickHandlerScope(actionData: InlayActionData, presentation: PresentationTreeBuilder.() -> Unit) {
        presentation()
    }

    override fun collapsibleList(
        collapseState: CollapseState,
        collapsed: CollapsiblePresentationTreeBuilder.() -> Unit,
        expanded: CollapsiblePresentationTreeBuilder.() -> Unit,
    ) {
        // 测试不关心折叠形态，取展开态作为文本来源。
        expanded()
    }

    override fun toggleButton(presentation: PresentationTreeBuilder.() -> Unit) {
        presentation()
    }
}
