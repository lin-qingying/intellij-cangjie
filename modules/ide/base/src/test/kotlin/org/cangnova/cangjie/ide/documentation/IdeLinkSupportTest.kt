package org.cangnova.cangjie.ide.documentation

import org.cangnova.cangjie.analysis.api.analyze
import org.cangnova.cangjie.analysis.api.permissions.allowAnalysisOnEdt
import org.cangnova.cangjie.documentation.api.DocumentationContainer
import org.cangnova.cangjie.documentation.api.DocumentationLink
import org.cangnova.cangjie.documentation.api.DocumentationLinkKind
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.test.CangJieLightPlatformCodeInsightFixtureTestCase
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 验证文档成员链接的真实声明容器、别名展开和目标唯一性。 */
class IdeLinkSupportTest : CangJieLightPlatformCodeInsightFixtureTestCase() {
    fun testQualifiedClassMemberSample() {
        val sample = resolveSample(
            """
            package sample.docs

            class Greeter {
                func greet(): String {
                    return "hello"
                }
            }
            """.trimIndent(),
            "sample.docs.Greeter.greet",
        )

        assertEquals("return \"hello\"", sample)
    }

    fun testUnqualifiedMemberUsesDocumentationContainer() {
        val sample = resolveSample(
            """
            package sample.docs

            class Greeter {
                func greet(): String {
                    return "hello"
                }
            }
            """.trimIndent(),
            "greet",
            DocumentationContainer.ClassLike("sample.docs.Greeter"),
        )

        assertEquals("return \"hello\"", sample)
    }

    fun testTypeAliasChainMemberUsesExpandedDeclaration() {
        val sample = resolveSample(
            """
            package sample.docs

            class Greeter {
                func greet(): String {
                    return "hello"
                }
            }

            type Greeting = Greeter
            type GreetingAlias = Greeting
            """.trimIndent(),
            "sample.docs.GreetingAlias.greet",
        )

        assertEquals("return \"hello\"", sample)
    }

    fun testTypeAliasLinkKeepsAliasDeclaration() {
        val sample = resolveSample(
            """
            package sample.docs

            class Greeter {}
            type Greeting = Greeter
            """.trimIndent(),
            "sample.docs.Greeting",
        )

        assertEquals("type Greeting = Greeter", sample)
    }

    fun testPrimitiveAliasHasNoDeclaredMemberContainer() {
        val sample = resolveSample(
            """
            package sample.docs

            type Count = Int64
            """.trimIndent(),
            "sample.docs.Count.missing",
        )

        assertEquals(null, sample)
    }

    fun testOverloadedMemberRemainsAmbiguous() {
        val sample = resolveSample(
            """
            package sample.docs

            class Greeter {
                func greet(): String {
                    return "hello"
                }

                func greet(name: String): String {
                    return name
                }
            }
            """.trimIndent(),
            "sample.docs.Greeter.greet",
        )

        assertEquals(null, sample)
    }

    fun testInheritedMemberIsOutsideDeclaredMemberScope() {
        val sample = resolveSample(
            """
            package sample.docs

            open class Greeter {
                func greet(): String {
                    return "hello"
                }
            }

            class ChildGreeter <: Greeter {}
            """.trimIndent(),
            "sample.docs.ChildGreeter.greet",
        )

        assertEquals(null, sample)
    }

    fun testPackageAndPackageDeclarationLinksResolveDirectlyWithoutCodeFragment() {
        val file = configureCangJieByText(
            """
            package sample.docs

            public class Greeter {}
            public func greet(): Unit {}
            public func greet(name: String): Unit {}
            """.trimIndent(),
        ) as CjFile

        val (pkgLink, classLink, overloadedFuncLink) = allowAnalysisOnEdt {
            analyze(file) {
                val support = IdeLinkSupport(project, this, file, DocumentationContainer.Package("sample.docs", null), contextElement = null)
                Triple(
                    support.hyperlink(
                        DocumentationLink("docs", "sample.docs", DocumentationLinkKind.PACKAGE),
                        "docs",
                    ),
                    support.hyperlink(
                        DocumentationLink("Greeter", "sample.docs.Greeter", DocumentationLinkKind.PACKAGE_DECLARATION),
                        "Greeter",
                    ),
                    support.hyperlink(
                        DocumentationLink("greet", "sample.docs.greet", DocumentationLinkKind.PACKAGE_DECLARATION),
                        "greet",
                    ),
                )
            }
        }

        assertNotNull(pkgLink)
        assertTrue(pkgLink.contains("psi_element://sample.docs"), "包链接应指向 sample.docs: $pkgLink")
        assertNotNull(classLink)
        assertTrue(classLink.contains("psi_element://sample.docs.Greeter"), "包声明类链接应指向 sample.docs.Greeter: $classLink")
        assertNotNull(overloadedFuncLink)
        assertTrue(overloadedFuncLink.contains("psi_element://sample.docs.greet"), "重载顶层函数也应生成包声明链接: $overloadedFuncLink")
    }

    private fun resolveSample(
        source: String,
        qualifiedName: String,
        container: DocumentationContainer? = null,
    ): String? {
        val file = configureCangJieByText(source) as CjFile
        return allowAnalysisOnEdt {
            analyze(file) {
                IdeLinkSupport(project, this, file, container).sampleCode(
                    DocumentationLink(qualifiedName, qualifiedName.takeIf { '.' in it }),
                )
            }
        }
    }
}
