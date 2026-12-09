package org.cangnova.cangjie.ide.documentation

import com.google.gson.Gson
import com.intellij.lang.documentation.DocumentationMarkup.DEFINITION_END
import com.intellij.lang.documentation.DocumentationMarkup.DEFINITION_START
import com.intellij.lang.documentation.ide.IdeDocumentationTargetProvider
import com.intellij.platform.backend.documentation.impl.computeDocumentationBlocking
import org.cangnova.cangjie.analysis.api.permissions.allowAnalysisOnEdt
import org.cangnova.cangjie.test.CangJieLightPlatformCodeInsightFixtureTestCase
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private data class IdeQuickDocExpectationFile(
    val cases: List<IdeQuickDocExpectation>,
)

private data class IdeQuickDocExpectation(
    val name: String,
    val sectionTypes: List<String>,
    val sectionTitles: List<String>,
    val subjects: List<String>,
    val definitionText: String,
    val summary: String?,
)

class CangJieQuickDocumentationExpectationsTest : CangJieLightPlatformCodeInsightFixtureTestCase() {
    private val expectations: Map<String, IdeQuickDocExpectation> by lazy {
        val input = requireNotNull(javaClass.getResourceAsStream("/documentation/expectations.json")) {
            "Missing shared Quick Doc expectations resource"
        }
        input.bufferedReader(Charsets.UTF_8).use { reader ->
            Gson().fromJson(reader, IdeQuickDocExpectationFile::class.java).cases.associateBy { it.name }
        }
    }

    fun testTopLevelQuickDocMatchesSharedExpectations() {
        val html = requireNotNull(
            configureAndRender(
                """
                    package sample.documentation

                    public class Payload {}

                    /**
                     * Converts a payload.
                     * @param payload source payload
                     * @return converted payload
                     */
                    public func convert(payload: Payload): Payload { return payload }

                    func use(payload: Payload): Payload { return con<caret>vert(payload) }
                """.trimIndent(),
            ),
        )
        assertMatches(html, expectations.getValue("topLevelFunction"))
    }

    fun testMemberQuickDocMatchesSharedExpectations() {
        val html = requireNotNull(
            configureAndRender(
                """
                    package sample.documentation

                    public class Failure {}

                    public class Service {
                        /**
                         * Runs the operation.
                         * @throws Failure when the operation fails
                         * @sample sample.documentation.example
                         */
                        public func run(): Unit {}
                    }

                    public func example(): Unit {}

                    func use(service: Service): Unit { service.ru<caret>n() }
                """.trimIndent(),
            ),
        )
        assertMatches(html, expectations.getValue("classMember"))
    }

    fun testUndocumentedQuickDocMatchesSharedExpectations() {
        val html = requireNotNull(
            configureAndRender(
                """
                    package sample.documentation

                    public func undocumented(): Int64 { return 0 }
                    func use(): Int64 { return undoc<caret>umented() }
                """.trimIndent(),
            ),
        )
        assertMatches(html, expectations.getValue("undocumentedDeclaration"))
    }

    fun testBasicTypeQuickDocMatchesSharedExpectations() {
        val html = requireNotNull(
            configureAndRender(
                """
                    package sample.documentation

                    func use(value: In<caret>t64): Unit {}
                """.trimIndent(),
            ),
        )
        assertMatches(html, expectations.getValue("basicTypeInt64"))
    }

    private fun configureAndRender(text: String): String? {
        configureCangJieByText(text)
        return allowAnalysisOnEdt {
            val target = IdeDocumentationTargetProvider.getInstance(project)
                .documentationTargets(myFixture.editor, myFixture.file, myFixture.editor.caretModel.offset)
                .firstOrNull()
                ?: return@allowAnalysisOnEdt null
            computeDocumentationBlocking(target.createPointer())?.html
        }
    }

    private fun assertMatches(html: String, expected: IdeQuickDocExpectation) {
        val text = html.plainText()
        assertContains(text, expected.definitionText, message = "IDE 定义头不符合 ${expected.name}")
        val definitionHtml = html.substringAfter(DEFINITION_START).substringBefore(DEFINITION_END)
        kotlin.test.assertEquals(
            expected.definitionText,
            definitionHtml.plainText(),
            message = "IDE 定义头必须与共享期望完全一致",
        )
        expected.summary?.let { summary -> assertContains(text, summary) }
        expected.subjects.forEach { subject ->
            assertContains(text, subject, message = "缺少 subject `$subject` in ${expected.name}")
        }

        val titles = Regex("<td[^>]*class='section'[^>]*>\\s*<p>([^<]+)</td>")
            .findAll(html)
            .map { it.groupValues[1].removeSuffix(":") }
            .toList()
        assertEquals(expected.sectionTitles, titles, "IDE 章节标题不符合 ${expected.name}")
        val sectionTypeByTitle = mapOf(
            "Params" to "ParametersSection",
            "Type parameters" to "TypeParametersSection",
            "Properties" to "PropertiesSection",
            "Throws" to "ThrowsSection",
            "Constructor" to "ConstructorSection",
            "Returns" to "ReturnsSection",
            "Since" to "SinceSection",
            "Suppress" to "SuppressSection",
            "Authors" to "AuthorsSection",
            "See Also" to "SeeAlsoSection",
            "Samples" to "SamplesSection",
        )
        assertEquals(expected.sectionTypes, titles.map { sectionTypeByTitle.getValue(it) })
        assertTrue(text.isNotBlank())
    }

    private fun String.plainText(): String = replace(Regex("<[^>]*>"), "")
        .replace("&nbsp;", " ")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace(Regex("\\s+"), " ")
}
