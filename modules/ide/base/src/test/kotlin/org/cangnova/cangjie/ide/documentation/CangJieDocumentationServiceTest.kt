@file:OptIn(
    org.cangnova.cangjie.analysis.api.CaNonPublicApi::class,
    org.cangnova.cangjie.psi.CjNonPublicApi::class,
    org.cangnova.cangjie.psi.CjImplementationDetail::class,
)

package org.cangnova.cangjie.ide.documentation

import com.intellij.lang.documentation.DocumentationSettings
import com.intellij.psi.util.PsiTreeUtil
import org.cangnova.cangjie.analysis.api.analyze
import org.cangnova.cangjie.analysis.api.permissions.allowAnalysisOnEdt
import org.cangnova.cangjie.analysis.api.symbols.CaPatternBindingSymbol
import org.cangnova.cangjie.analysis.api.symbols.CaSymbolLocation
import org.cangnova.cangjie.analysis.api.symbols.bindingSymbol
import org.cangnova.cangjie.builtins.PrimitiveType
import org.cangnova.cangjie.documentation.resolve.DefaultDocumentationService
import org.cangnova.cangjie.documentation.resolve.DocumentationMode
import org.cangnova.cangjie.documentation.resolve.DocumentationRequest
import org.cangnova.cangjie.documentation.resolve.DocumentationResolution
import org.cangnova.cangjie.rendering.CangJieSemanticKind
import org.cangnova.cangjie.psi.CjBindingPattern
import org.cangnova.cangjie.psi.CjBasicType
import org.cangnova.cangjie.psi.CjCallExpression
import org.cangnova.cangjie.psi.CjMacroExpression
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjNameBasicReferenceExpression
import org.cangnova.cangjie.psi.CjNamedFunction
import org.cangnova.cangjie.psi.CjPsiFactory
import org.cangnova.cangjie.psi.CjTypeAlias
import org.cangnova.cangjie.test.CangJieLightPlatformCodeInsightFixtureTestCase
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class CangJieDocumentationServiceTest : CangJieLightPlatformCodeInsightFixtureTestCase() {
    fun testEveryPrimitiveBasicTypeHasDedicatedDocumentation() {
        val typeNames = PrimitiveType.entries.map { primitiveType -> primitiveType.typeName.asString() }
        val source = buildString {
            appendLine("package sample.docs")
            typeNames.forEachIndexed { index, typeName ->
                appendLine("public func primitiveType$index(value: $typeName): Unit {}")
            }
        }
        val file = configureCangJieByText(source) as CjFile
        val basicTypesByName = PsiTreeUtil.findChildrenOfType(file, CjBasicType::class.java)
            .associateBy { basicType -> basicType.name }
        assertEquals(typeNames.toSet(), basicTypesByName.keys)

        val descriptions = allowAnalysisOnEdt {
            analyze(file) {
                with(this) {
                    typeNames.associateWith { typeName ->
                        val basicType = requireNotNull(basicTypesByName[typeName])
                        val resolution = DefaultDocumentationService.resolve(
                            DocumentationRequest(
                                element = basicType,
                                origin = null,
                                useSiteFile = null,
                                mode = DocumentationMode.FULL,
                            ),
                        )
                        val content = assertIs<DocumentationResolution.Resolved>(resolution).content
                        assertEquals(typeName, content.definition)
                        assertTrue(content.body?.sections?.isEmpty() == true)
                        val description = requireNotNull(content.body?.description)
                        assertTrue(description.isNotBlank())
                        assertFalse(
                            description.startsWith("!quick.doc.basic.type."),
                            "缺少 " + typeName + " 的独立快速文档资源：" + description,
                        )
                        description
                    }
                }
            }
        }

        assertEquals(
            typeNames.size,
            descriptions.values.toSet().size,
            "每种基本类型必须有独立文档正文。",
        )

        val int64 = requireNotNull(basicTypesByName["Int64"])
        val hint = allowAnalysisOnEdt {
            analyze(file) {
                with(this) {
                    DefaultDocumentationService.resolve(
                        DocumentationRequest(
                            element = int64,
                            origin = null,
                            useSiteFile = null,
                            mode = DocumentationMode.HINT,
                        ),
                    )
                }
            }
        }
        assertEquals(null, assertIs<DocumentationResolution.Resolved>(hint).content.body)
    }

    fun testPrimitiveTypeConstructorAndReferenceResolveTheSameDocumentation() {
        val file = configureCangJieByText(
            """
                package sample.docs

                public func convert(): Int64 {
                    let converted: Int64 = Int64(1)
                    return converted
                }
            """.trimIndent(),
        ) as CjFile
        val reference = requireNotNull(
            PsiTreeUtil.findChildOfType(file, CjNameBasicReferenceExpression::class.java),
        )
        val call = requireNotNull(PsiTreeUtil.findChildOfType(file, CjCallExpression::class.java))

        val contents = allowAnalysisOnEdt {
            analyze(file) {
                with(this) {
                    listOf(reference, call).map { element ->
                        val resolution = DefaultDocumentationService.resolve(
                            DocumentationRequest(
                                element = element,
                                origin = null,
                                useSiteFile = null,
                                mode = DocumentationMode.FULL,
                            ),
                        )
                        assertIs<DocumentationResolution.Resolved>(resolution).content
                    }
                }
            }
        }

        assertEquals(contents.first(), contents.last())
        assertEquals("Int64", contents.first().definition)
    }

    fun testDirectDeclarationResolvesWithoutUseSiteFile() {
        val file = configureCangJieByText(
            """
                package sample.docs

                /** Direct declaration documentation. */
                public func direct(): Int64 { return 1 }
            """.trimIndent(),
        )
        val declaration = requireNotNull(PsiTreeUtil.findChildOfType(file, CjNamedFunction::class.java))

        val resolution = allowAnalysisOnEdt {
            analyze(declaration) {
                with(this) {
                    DefaultDocumentationService.resolve(
                        DocumentationRequest(
                            element = declaration,
                            origin = null,
                            useSiteFile = null,
                            mode = DocumentationMode.FULL,
                        ),
                    )
                }
            }
        }

        val resolved = assertIs<DocumentationResolution.Resolved>(resolution)
        assertEquals("public func direct(): Int64", resolved.content.definition)
        assertEquals("Direct declaration documentation.", resolved.content.body?.description)
    }

    fun testDefinitionCarriesSemanticAnnotationsForRendering() {
        val file = configureCangJieByText(
            """
                package sample.docs

                public class Payload {}
                public func convert(payload: Payload): Payload { return payload }
            """.trimIndent(),
        )
        val declaration = requireNotNull(PsiTreeUtil.findChildOfType(file, CjNamedFunction::class.java))

        val resolution = allowAnalysisOnEdt {
            analyze(declaration) {
                with(this) {
                    DefaultDocumentationService.resolve(
                        DocumentationRequest(
                            element = declaration,
                            origin = null,
                            useSiteFile = null,
                            mode = DocumentationMode.FULL,
                        ),
                    )
                }
            }
        }

        val content = assertIs<DocumentationResolution.Resolved>(resolution).content
        assertEquals("public func convert(payload: Payload): Payload", content.definition)
        assertEquals(
            listOf(
                "public" to CangJieSemanticKind.KEYWORD,
                "convert" to CangJieSemanticKind.FUNCTION,
                "payload" to CangJieSemanticKind.PARAMETER,
                "Payload" to CangJieSemanticKind.CLASS,
                "Payload" to CangJieSemanticKind.CLASS,
            ),
            content.definitionAnnotations.map { annotation ->
                content.definition.substring(annotation.startOffset, annotation.endOffset) to annotation.kind
            },
        )
        assertEquals(
            listOf(null, null, null, "sample.docs.Payload", "sample.docs.Payload"),
            content.definitionAnnotations.map { it.targetFqName },
        )

    }

    fun testLocalLetQuickDocKeepsWhitespaceAndColorsKeywords() {
        val file = configureCangJieByText(
            """
                package sample.docs

                public func owner(): UInt {
                    let flag: UInt = 1
                    return flag
                }
            """.trimIndent(),
        )
        val declaration = requireNotNull(PsiTreeUtil.findChildOfType(file, CjBindingPattern::class.java))

        val resolution = allowAnalysisOnEdt {
            analyze(declaration) {
                with(this) {
                    DefaultDocumentationService.resolve(
                        DocumentationRequest(
                            element = declaration,
                            origin = null,
                            useSiteFile = null,
                            mode = DocumentationMode.FULL,
                        ),
                    )
                }
            }
        }

        val content = assertIs<DocumentationResolution.Resolved>(resolution).content
        assertEquals("local let flag: UInt", content.definition)
        allowAnalysisOnEdt {
            analyze(declaration) {
                val binding = assertIs<CaPatternBindingSymbol>(declaration.bindingSymbol)
                assertEquals("flag", binding.name.asString())
                assertEquals(CaSymbolLocation.LOCAL, binding.location)
                assertTrue(binding.isLet)
                assertFalse(binding.isConst)
            }
        }
        assertEquals(
            listOf("local" to CangJieSemanticKind.KEYWORD, "flag" to CangJieSemanticKind.LOCAL_VARIABLE),
            content.definitionAnnotations.map { annotation ->
                content.definition.substring(annotation.startOffset, annotation.endOffset) to annotation.kind
            },
        )
        val html = IdeDefinitionRenderer.render(content)
        assertEquals(content.definition, html.replace(Regex("<[^>]*>"), ""))
        assertTrue("locallet" !in html)

        if (DocumentationSettings.isHighlightingOfQuickDocSignaturesEnabled()) {
            assertTrue(Regex("<[^>]+>let</[^>]+>").containsMatchIn(html))
            assertNotEquals(
                IdeDefinitionRenderer.render(content.copy(definitionAnnotations = emptyList())),
                html,
            )
        }
    }

    fun testTypeAliasDefinitionUsesCangjieKeywordAndColorsSoftKeywords() {
        val file = configureCangJieByText(
            """
                package sample.docs

                public type Amount = UInt64
            """.trimIndent(),
        ) as CjFile
        val declaration = requireNotNull(PsiTreeUtil.findChildOfType(file, CjTypeAlias::class.java))

        val resolution = allowAnalysisOnEdt {
            analyze(declaration) {
                with(this) {
                    DefaultDocumentationService.resolve(
                        DocumentationRequest(
                            element = declaration,
                            origin = null,
                            useSiteFile = null,
                            mode = DocumentationMode.FULL,
                        ),
                    )
                }
            }
        }

        val content = assertIs<DocumentationResolution.Resolved>(resolution).content
        assertEquals("public type Amount = UInt64", content.definition)
        assertTrue(content.definitionAnnotations.any { annotation ->
            content.definition.substring(annotation.startOffset, annotation.endOffset) == "Amount" &&
                annotation.kind == CangJieSemanticKind.TYPE_ALIAS
        })

        val html = IdeDefinitionRenderer.render(content)
        assertEquals(content.definition, html.replace(Regex("<[^>]*>"), ""))
        if (DocumentationSettings.isHighlightingOfQuickDocSignaturesEnabled()) {
            listOf("public", "type", "Amount").forEach { token ->
                assertTrue(
                    Regex("<[^>]+>${Regex.escape(token)}</[^>]+>").containsMatchIn(html),
                    "Expected `$token` to have a Quick Doc style: $html",
                )
            }
        }
    }

    fun testCrossFileTargetWithoutUseSiteReturnsMissingContext() {
        val useSite = configureCangJieByText(
            """
                package sample.use

                func use(): Int64 { return imported() }
            """.trimIndent(),
        ) as CjFile
        val targetFile = myFixture.addFileToProject(
            "library.cj",
            """
                package sample.library

                public func imported(): Int64 { return 1 }
            """.trimIndent(),
        ) as CjFile
        val target = requireNotNull(PsiTreeUtil.findChildOfType(targetFile, CjNamedFunction::class.java))

        val resolution = allowAnalysisOnEdt {
            analyze(useSite) {
                with(this) {
                    DefaultDocumentationService.resolve(
                        DocumentationRequest(
                            element = target,
                            origin = useSite,
                            useSiteFile = null,
                            mode = DocumentationMode.FULL,
                        ),
                    )
                }
            }
        }

        assertEquals(DocumentationResolution.MissingUseSiteContext, resolution)
    }

    fun testCrossFileExtendMemberResolvesThroughExtendScope() {
        val useSite = configureCangJieByText(
            """
                package sample.consumer

                public func use(): UInt64 { return 1 }
            """.trimIndent(),
        ) as CjFile
        val extensionFile = myFixture.addFileToProject(
            "integerExtensions.cj",
            """
                package sample.extensions

                extend UInt64 {
                    /** Converts little-endian bytes. */
                    public static func fromLittleEndian(value: Int64): UInt64 { return 0 }
                }
            """.trimIndent(),
        ) as CjFile
        val declaration = requireNotNull(PsiTreeUtil.findChildOfType(extensionFile, CjNamedFunction::class.java))

        val resolution = allowAnalysisOnEdt {
            analyze(useSite) {
                with(this) {
                    DefaultDocumentationService.resolve(
                        DocumentationRequest(
                            element = declaration,
                            origin = useSite,
                            useSiteFile = useSite,
                            mode = DocumentationMode.FULL,
                        ),
                    )
                }
            }
        }

        val content = assertIs<DocumentationResolution.Resolved>(resolution).content
        assertTrue("fromLittleEndian" in content.definition)
        assertEquals("Converts little-endian bytes.", content.body?.description)
    }

    fun testCrossFileAnnotatedExtendMemberResolvesThroughMacroWrapper() {
        val useSite = configureCangJieByText(
            """
                package sample.consumer

                public func use(): UInt64 { return 1 }
            """.trimIndent(),
        ) as CjFile
        val extensionFile = myFixture.addFileToProject(
            "annotatedIntegerExtensions.cj",
            """
                package sample.extensions

                macro Identity(input: Tokens): Tokens { return input }

                extend UInt64 {
                    @Identity
                    public static func fromLittleEndian(): UInt64 { return 0 }
                }
            """.trimIndent(),
        ) as CjFile
        val declaration = PsiTreeUtil.findChildrenOfType(extensionFile, CjNamedFunction::class.java)
            .single { function -> function.name == "fromLittleEndian" }
        assertTrue(PsiTreeUtil.getParentOfType(declaration, CjMacroExpression::class.java, false) != null)

        val resolution = allowAnalysisOnEdt {
            analyze(useSite) {
                with(this) {
                    DefaultDocumentationService.resolve(
                        DocumentationRequest(
                            element = declaration,
                            origin = useSite,
                            useSiteFile = useSite,
                            mode = DocumentationMode.FULL,
                        ),
                    )
                }
            }
        }

        val content = assertIs<DocumentationResolution.Resolved>(resolution).content
        assertTrue("fromLittleEndian" in content.definition)
    }

    fun testUnrecoverableTargetReturnsSymbolRecoveryFailure() {
        val useSite = configureCangJieByText(
            """
                package sample.host

                public func host(): Int64 { return 1 }
            """.trimIndent(),
        ) as CjFile
        val detachedFile = CjPsiFactory(project).createFile(
            """
                package sample.detached

                public func detached(): Int64 { return 1 }
            """.trimIndent(),
        )
        val target = requireNotNull(PsiTreeUtil.findChildOfType(detachedFile, CjNamedFunction::class.java))

        val resolution = allowAnalysisOnEdt {
            analyze(useSite) {
                with(this) {
                    DefaultDocumentationService.resolve(
                        DocumentationRequest(
                            element = target,
                            origin = useSite,
                            useSiteFile = useSite,
                            mode = DocumentationMode.FULL,
                        ),
                    )
                }
            }
        }

        assertEquals(DocumentationResolution.SymbolRecoveryFailed, resolution)
    }
}
