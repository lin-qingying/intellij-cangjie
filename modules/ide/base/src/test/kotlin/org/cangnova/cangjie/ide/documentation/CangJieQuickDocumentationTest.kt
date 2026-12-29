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
 *
 * The use of this source code is governed by the Apache License 2.0,
 * which allows users to freely use, modify, and distribute the code,
 * provided they adhere to the terms of the license.
 *
 * The software is provided "as-is", and the authors are not responsible for
 * any damages or issues arising from its use.
 *
 */

package org.cangnova.cangjie.ide.documentation

import com.intellij.lang.documentation.ide.IdeDocumentationTargetProvider
import com.intellij.platform.backend.documentation.impl.computeDocumentationBlocking
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import org.cangnova.cangjie.analysis.api.permissions.allowAnalysisOnEdt
import org.cangnova.cangjie.test.CangJieLightPlatformCodeInsightFixtureTestCase
import org.cangnova.cangjie.lang.declarations.CangJieDeclarationFileType
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class CangJieQuickDocumentationTest : CangJieLightPlatformCodeInsightFixtureTestCase() {


    fun testTopLevelFunctionDocumentation() {
        val html = configureAndRender(
            """
            package sample.docs

            /**
             * Returns greeting.
             * @return greeting text
             */
            func gre<caret>et(): String {
                return "hello"
            }
            """.trimIndent(),
        )

        assertNotNull(html)
        assertContains(html.plainText(), "func greet(): String")
        assertContains(html, "Returns greeting.")
        assertContains(html, "Returns:")
        assertContains(html, "greeting text")
    }

    fun testClassDocumentation() {
        val html = configureAndRender(
            """
            package sample.docs

            /**
             * Greeter class doc.
             */
            class Gre<caret>eter {
            }
            """.trimIndent(),
        )

        assertNotNull(html)
        assertContains(html.plainText(), "class Greeter")
        assertContains(html, "Greeter class doc.")
    }

    fun testStructDocumentation() {
        val html = configureAndRender(
            """
            package sample.docs

            /**
             * Config struct doc.
             */
            struct Con<caret>fig {
            }
            """.trimIndent(),
        )

        assertNotNull(html)
        assertContains(html.plainText(), "struct Config")
        assertContains(html, "Config struct doc.")
    }

    fun testMemberFunctionDocumentationFromReference() {
        val html = configureAndRender(
            """
            package sample.docs

            class Greeter {
                /**
                 * Returns greeting.
                 */
                func greet(): String {
                    return "hello"
                }
            }

            func useGreeter(greeter: Greeter): String {
                return greeter.gre<caret>et()
            }
            """.trimIndent(),
        )

        assertNotNull(html)
        assertContains(html.plainText(), "func greet(): String")
        assertContains(html, "Returns greeting.")
    }

    fun testSignatureStillShownWithoutDocComment() {
        val html = configureAndRender(
            """
            package sample.docs

            func pl<caret>ain(): Int64 {
                return 1
            }
            """.trimIndent(),
        )

        assertNotNull(html)
        assertContains(html.plainText(), "func plain(): Int64")
    }

    fun testAbstractClassMemberQuickDocUsesEffectiveModalityAndFullSignature() {
        val signature = configureAndRender(
            """
            package sample.docs

            abstract class NumberOps {
                protected func shift<caret>Left(numDigits: Int32): Unit
            }
            """.trimIndent(),
        ).plainText()

        assertContains(signature, "protected open func shiftLeft(numDigits: Int32): Unit")
        assertFalse(Regex("\\b(?:abstract|final)\\s+func shiftLeft").containsMatchIn(signature))
    }

    fun testInterfaceDefaultImplementationQuickDocShowsOpen() {
        val signature = configureAndRender(
            """
            package sample.docs

            interface DefaultTransform {
                func trans<caret>form(value: Int32): Int32 {
                    return value
                }
            }
            """.trimIndent(),
        ).plainText()

        assertContains(signature, "open func transform(value: Int32): Int32")
    }

    fun testDeclarationFileInterfaceBodylessFunctionQuickDocShowsOpen() {
        val signature = configureAndRender(
            """
            package sample.docs

            public interface TransformContract {
                func trans<caret>form(value: Int32): Int32
            }
            """.trimIndent(),
            isDeclarationFile = true,
        ).plainText()

        assertContains(signature, "open func transform(value: Int32): Int32")
    }

    fun testInterfaceOverrideOfAbstractMemberQuickDocShowsOpenOverride() {
        val signature = configureAndRender(
            """
            package sample.docs

            interface ParentTransform {
                func transform(value: Int32): Int32
            }

            interface ChildTransform <: ParentTransform {
                override func trans<caret>form(value: Int32): Int32
            }
            """.trimIndent(),
        ).plainText()

        assertContains(signature, "open override func transform(value: Int32): Int32")
        assertFalse(Regex("\\babstract\\s+override\\s+func transform").containsMatchIn(signature))
    }

    fun testInterfaceOverrideOfDefaultImplementationQuickDocShowsOpenOverride() {
        val signature = configureAndRender(
            """
            package sample.docs

            interface ParentTransform {
                func transform(value: Int32): Int32 {
                    return value
                }
            }

            interface ChildTransform <: ParentTransform {
                override func trans<caret>form(value: Int32): Int32 {
                    return value + 1
                }
            }
            """.trimIndent(),
        ).plainText()

        assertContains(signature, "open override func transform(value: Int32): Int32")
    }

    fun testDeclarationFileInterfaceOverrideOfAbstractMemberQuickDocShowsOpenOverride() {
        val signature = configureAndRender(
            """
            package sample.docs

            public interface ParentTransform {
                func transform(value: Int32): Int32
            }

            public interface ChildTransform <: ParentTransform {
                override func trans<caret>form(value: Int32): Int32
            }
            """.trimIndent(),
            isDeclarationFile = true,
        ).plainText()

        assertContains(signature, "open override func transform(value: Int32): Int32")
    }

    fun testOverridePropertyKeepsExplicitOpenModifier() {
        val signature = configureAndRender(
            """
            package sample.docs

            open class BaseValue {
                public open prop value: Int32 {
                    get() {
                        return 1
                    }
                }
            }

            open class DerivedValue <: BaseValue {
                public open override prop val<caret>ue: Int32 {
                    get() {
                        return 2
                    }
                }
            }
            """.trimIndent(),
        ).plainText()

        assertContains(signature, "public open override prop value: Int32")
    }

    fun testTopLevelFunctionDocumentationWithoutDeclaredReturnTypeUsesPsiContainerInfo() {
        val html = configureAndRender(
            """
            package sample.docs

            func gre<caret>et() {
            }
            """.trimIndent(),
        )

        assertNotNull(html)
        assertContains(html.plainText(), "func greet()")
        assertContains(html, "sample.docs")
    }

    fun testInlineDocumentationUsesSameBody() {
        val file = configureCangJieByText(
            """
            package sample.docs

            /**
             * Inline greeting docs.
             * @return inline greeting text
             */
            func greet(): String {
                return "hello"
            }
            """.trimIndent(),
        )

        val provider = CangJieInlineDocumentationProvider()
        val items = provider.inlineDocumentationItems(file)
        assertEquals(1, items.size)

        val item = items.single()
        val text = item.renderText()
        assertNotNull(text)
        assertContains(text!!, "Inline greeting docs.")
        assertContains(text, "Returns:")
        assertContains(text, "inline greeting text")
    }

    fun testLocalVariableQuickDocKeepsLocalModifierColored() {
        val html = configureAndRender(
            """
            func localDemo(): Int64 {
                let localValue = 1
                return local<caret>Value
            }
            """.trimIndent(),
        )

        assertNotNull(html)
        assertContains(html!!, "localValue")
        // `local` 前缀必须带语义标注（span），不能是裸文本。
        assertContains(html, "local</span>")
    }

    fun testConstructorCallQuickDocShowsOwnerClassLinksAndCrossPackageCDocLink() {
        myFixture.addFileToProject(
            "model/model.cj",
            """
            package sample.model

            public open class Holder<T> {
                public let value: T
                public init(seed: T) {
                    value = seed
                }
            }

            /** 测量值，参见 [Holder]。 */
            public class Meter <: Holder<Int64> {
                public init(seed: Int64) {
                    super(seed)
                }
            }
            """.trimIndent(),
        )

        val html = configureAndRender(
            """
            package sample.app

            import sample.model.Meter

            func use(): Unit {
                let item = Me<caret>ter(42)
            }
            """.trimIndent(),
        )

        assertNotNull(html)
        val plain = html.plainText()
        assertContains(plain, "public init Meter(seed: Int64)")
        assertFalse("local seed" in plain, "形参不应包含 local 前缀: $plain")
        assertContains(html!!, "psi_element://Int64")
        assertContains(html, "psi_element://sample.model.Holder")

        // 验证跨包点击 [Holder] 链接可以从调用处正确跳转到 Holder 文档。
        val resolvedLink = allowAnalysisOnEdt {
            val target = IdeDocumentationTargetProvider.getInstance(project)
                .documentationTargets(myFixture.editor, myFixture.file, myFixture.editor.caretModel.offset)
                .first()
            CangJieDocumentationLinkHandler().resolveLink(target, "psi_element://sample.model.Holder")
        }
        assertNotNull(resolvedLink)
    }

    fun testImportPackageQuickDocForNormalAndMacroPackage() {
        myFixture.addFileToProject(
            "macros/emit.cj",
            """
            /** 宏包文档说明。 */
            macro package sample.macros

            public func helper(): Int64 { return 1 }
            """.trimIndent(),
        )

        val htmlOnPackage = configureAndRender(
            """
            package sample.app

            import sample.mac<caret>ros.*

            func use(): Int64 { return helper() }
            """.trimIndent(),
        )
        assertNotNull(htmlOnPackage)
        assertContains(htmlOnPackage.plainText(), "macro package sample.macros")
        assertContains(htmlOnPackage!!, "宏包文档说明。")

        val htmlOnStar = configureAndRender(
            """
            package sample.app

            import sample.macros.<caret>*

            func use(): Int64 { return helper() }
            """.trimIndent(),
        )
        assertNotNull(htmlOnStar)
        assertContains(htmlOnStar.plainText(), "macro package sample.macros")
    }

    fun testOperatorFunctionQuickDocRendersSourceOperatorName() {
        val html = configureAndRender(
            """
            package sample.ops

            public class Bag {
                public operator func <caret>[](index: Int64): Int64 {
                    return index
                }
            }
            """.trimIndent(),
        )
        assertNotNull(html)
        val plain = html.plainText()
        assertContains(plain, "public operator func [](index: Int64): Int64")
        assertFalse(plain.contains("*operator_"), "快速文档不应泄漏内部操作符名：$plain")
    }

    private fun configureAndRender(text: String, isDeclarationFile: Boolean = false): String? {
        if (isDeclarationFile) {
            myFixture.configureByText(CangJieDeclarationFileType, text)
        } else {
            configureCangJieByText(text)
        }
        return renderDocumentation(myFixture)
    }

    private fun String?.plainText(): String {
        assertNotNull(this)
        return requireNotNull(this)
            .replace(Regex("<[^>]*>"), "")
            .replace("&nbsp;", " ")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&amp;", "&")
            .replace(Regex("\\s+"), " ")
    }

    private fun renderDocumentation(fixture: CodeInsightTestFixture): String? = allowAnalysisOnEdt {
        val target = IdeDocumentationTargetProvider.getInstance(project)
            .documentationTargets(fixture.editor, fixture.file, fixture.editor.caretModel.offset)
            .firstOrNull()
            ?: return@allowAnalysisOnEdt null

        computeDocumentationBlocking(target.createPointer())?.html
    }
}
