package org.cangnova.cangjie.ide.references

import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.codeInsight.lookup.LookupElementPresentation
import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiPolyVariantReference
import com.intellij.psi.search.LocalSearchScope
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.PlatformTestUtil
import org.cangnova.cangjie.idea.references.mainReference
import org.cangnova.cangjie.ide.completion.completeAfterAnalysisReady
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjMacroDeclaration
import org.cangnova.cangjie.psi.CjMacroExpression
import org.cangnova.cangjie.psi.CjImportAlias
import org.cangnova.cangjie.idea.references.CjReference
import org.cangnova.cangjie.test.CANGJIE_WITH_STDLIB
import org.cangnova.cangjie.test.CangJieLightCodeInsightFixtureTestCase
import org.cangnova.cangjie.test.ProjectDescriptorKind
import org.cangnova.cangjie.utils.runReadActionInSmartMode
import java.util.concurrent.Callable
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 通过产品装配、stub 索引和真实 PSI 引用验证组织限定宏包及重导出解析。 */
class CjMacroOrganizationQualifiedReferenceTest : CangJieLightCodeInsightFixtureTestCase() {

    @ProjectDescriptorKind(CANGJIE_WITH_STDLIB)
    fun testOrganizationQualifiedImportSelectsTheMatchingMacroPackage() {
        val orgOneDeclaration = addMacroPackage(
            "orgOneMacro.cj",
            "macro package org_one::macro_pkg\npublic macro Build(input: Tokens): Tokens { return input }",
        )
        addMacroPackage(
            "orgTwoMacro.cj",
            "macro package org_two::macro_pkg\npublic macro Build(input: Tokens): Tokens { return input }",
        )
        val consumer = myFixture.addFileToProject(
            "consumer.cj",
            "package consumer\nimport org_one::macro_pkg.*\nfunc use() { @Build(42) }",
        ) as CjFile

        val targets = resolveMacro(consumer)

        assertEquals(1, targets.size)
        assertSame(orgOneDeclaration, targets.single())
        assertEquals(1, ReferencesSearch.search(orgOneDeclaration, LocalSearchScope(consumer), false).findAll().size)
    }

    @ProjectDescriptorKind(CANGJIE_WITH_STDLIB)
    fun testOrganizationQualifiedPublicReexportResolvesToOriginalMacro() {
        val originalDeclaration = addMacroPackage(
            "orgOneMacro.cj",
            "macro package org_one::macro_pkg\npublic macro Build(input: Tokens): Tokens { return input }",
        )
        addMacroPackage(
            "orgTwoMacro.cj",
            "macro package org_two::macro_pkg\npublic macro Build(input: Tokens): Tokens { return input }",
        )
        myFixture.addFileToProject(
            "orgOneFacade.cj",
            "macro package org_one::macro_facade\npublic import org_one::macro_pkg.*",
        )
        myFixture.addFileToProject(
            "orgTwoFacade.cj",
            "macro package org_two::macro_facade\npublic import org_two::macro_pkg.*",
        )
        val consumer = myFixture.addFileToProject(
            "consumer.cj",
            "package consumer\nimport org_one::macro_facade.*\nfunc use() { @Build(42) }",
        ) as CjFile

        val targets = resolveMacro(consumer)

        assertEquals(1, targets.size)
        assertSame(originalDeclaration, targets.single())
        assertEquals(1, ReferencesSearch.search(originalDeclaration, LocalSearchScope(consumer), false).findAll().size)
    }

    @ProjectDescriptorKind(CANGJIE_WITH_STDLIB)
    fun testOrganizationQualifiedAliasReexportResolvesToOriginalMacro() {
        val originalDeclaration = addMacroPackage(
            "orgOneMacro.cj",
            "macro package org_one::macro_pkg\npublic macro Build(input: Tokens): Tokens { return input }",
        )
        addMacroPackage(
            "orgTwoMacro.cj",
            "macro package org_two::macro_pkg\npublic macro Build(input: Tokens): Tokens { return input }",
        )
        myFixture.addFileToProject(
            "orgOneFacade.cj",
            "macro package org_one::macro_facade\npublic import org_one::macro_pkg.Build as Exported",
        )
        myFixture.addFileToProject(
            "orgTwoFacade.cj",
            "macro package org_two::macro_facade\npublic import org_two::macro_pkg.Build as Exported",
        )
        val consumer = myFixture.addFileToProject(
            "consumer.cj",
            "package consumer\nimport org_one::macro_facade.Exported\nfunc use() { @Exported(42) }",
        ) as CjFile

        assertSame(originalDeclaration, resolveMacro(consumer).single())
    }

    @ProjectDescriptorKind(CANGJIE_WITH_STDLIB)
    fun testMacroCallGoToDeclarationOpensTheResolvedMacroDeclaration() {
        val macroDeclaration = addMacroPackage(
            "orgOneMacro.cj",
            "macro package org_one::macro_pkg\npublic macro Build(input: Tokens): Tokens { return input }",
        )
        addMacroPackage(
            "orgTwoMacro.cj",
            "macro package org_two::macro_pkg\npublic macro Build(input: Tokens): Tokens { return input }",
        )
        val consumer = myFixture.configureByText(
            "consumer.cj",
            "package consumer\nimport org_one::macro_pkg.*\nfunc Build(input: Int64): Int64 { return input }\nfunc use() { @Bu<caret>ild(42) }",
        ) as CjFile
        val sourceVirtualFile = assertNotNull(consumer.virtualFile)
        val macroExpression = assertNotNull(PsiTreeUtil.findChildOfType(consumer, CjMacroExpression::class.java))
        val callee = assertNotNull(macroExpression.referenceExpression)
        val caretReference = assertNotNull(
            consumer.findReferenceAt(myFixture.editor.caretModel.offset),
            "The macro callee under the caret must expose a PSI reference.",
        )
        assertSame(callee, caretReference.element, "The reference host must be the actual macro callee PSI.")
        assertEquals("Build", caretReference.canonicalText)
        assertEquals(com.intellij.openapi.util.TextRange(0, callee.textLength), caretReference.rangeInElement)
        assertSame(macroDeclaration, caretReference.resolve())
        assertEquals(
            listOf(macroDeclaration),
            (caretReference as PsiPolyVariantReference).multiResolve(false).mapNotNull { it.element },
            "The imported org_one macro must win over the ordinary local function and org_two macro.",
        )
        assertTrue(caretReference is CjReference)

        myFixture.performEditorAction(IdeActions.ACTION_GOTO_DECLARATION)

        val targetEditor = assertNotNull(
            (FileEditorManager.getInstance(project) as FileEditorManagerEx).selectedTextEditor,
            "Go To Declaration on a macro call must open a text editor for its declaration.",
        )
        val targetVirtualFile = assertNotNull(targetEditor.virtualFile)
        val targetPsi = assertNotNull(
            PsiDocumentManager.getInstance(project).getPsiFile(targetEditor.document),
            "The macro navigation target document must map back to PSI.",
        )

        assertTrue(targetVirtualFile != sourceVirtualFile, "Navigation must leave the macro call site.")
        assertSame(macroDeclaration.containingFile.virtualFile, targetVirtualFile)
        val targetLeaf = assertNotNull(targetPsi.findElementAt(targetEditor.caretModel.offset))
        assertSame(
            macroDeclaration,
            PsiTreeUtil.getParentOfType(targetLeaf, CjMacroDeclaration::class.java, false),
            "Go To Declaration must land inside the exact imported macro declaration.",
        )
    }

    @ProjectDescriptorKind(CANGJIE_WITH_STDLIB)
    fun testAliasedMacroCallGoToDeclarationOpensTheResolvedMacroDeclaration() {
        val macroDeclaration = addMacroPackage(
            "orgOneMacro.cj",
            "macro package org_one::macro_pkg\npublic macro Build(input: Tokens): Tokens { return input }",
        )
        val otherOrganizationDeclaration = addMacroPackage(
            "orgTwoMacro.cj",
            "macro package org_two::macro_pkg\npublic macro Build(input: Tokens): Tokens { return input }",
        )
        val consumer = myFixture.configureByText(
            "consumer.cj",
            "package consumer\nimport org_one::macro_pkg.Build as Exported\nfunc use() { @Exp<caret>orted(42) }",
        ) as CjFile
        val macroExpression = assertNotNull(PsiTreeUtil.findChildOfType(consumer, CjMacroExpression::class.java))
        val callee = assertNotNull(macroExpression.referenceExpression)
        val caretReference = assertNotNull(consumer.findReferenceAt(myFixture.editor.caretModel.offset))
        val importAlias = assertNotNull(PsiTreeUtil.findChildOfType(consumer, CjImportAlias::class.java))

        assertSame(callee, caretReference.element)
        assertSame(macroDeclaration, caretReference.resolve())
        assertEquals(
            listOf(macroDeclaration),
            (caretReference as PsiPolyVariantReference).multiResolve(false).mapNotNull { it.element },
            "The organization-qualified import alias must select only its own macro declaration.",
        )
        assertTrue(!caretReference.isReferenceTo(otherOrganizationDeclaration))
        assertTrue(caretReference.isReferenceTo(importAlias), "The macro call reference must retain its import-alias identity.")
        val macroDeclarationUsages = ReferencesSearch.search(macroDeclaration, LocalSearchScope(consumer), false).findAll()
        assertEquals(1, macroDeclarationUsages.count { it.element == callee })
        val aliasUsages = ReferencesSearch.search(importAlias, LocalSearchScope(consumer), false).findAll()
        assertEquals(1, aliasUsages.count { it.element == callee })

        myFixture.performEditorAction(IdeActions.ACTION_GOTO_DECLARATION)

        val targetEditor = assertNotNull(
            (FileEditorManager.getInstance(project) as FileEditorManagerEx).selectedTextEditor,
            "Go To Declaration on an aliased macro call must open the macro declaration.",
        )
        val targetPsi = assertNotNull(PsiDocumentManager.getInstance(project).getPsiFile(targetEditor.document))
        val targetLeaf = assertNotNull(targetPsi.findElementAt(targetEditor.caretModel.offset))
        assertSame(
            macroDeclaration,
            PsiTreeUtil.getParentOfType(targetLeaf, CjMacroDeclaration::class.java, false),
        )
    }

    @ProjectDescriptorKind(CANGJIE_WITH_STDLIB)
    fun testImportedMacroNameGoToDeclarationOpensTheMacroDefinition() {
        val macroDeclaration = addMacroPackage(
            "orgOneMacro.cj",
            "macro package org_one::macro_pkg\npublic macro Build(input: Tokens): Tokens { return input }",
        )
        addMacroPackage(
            "orgTwoMacro.cj",
            "macro package org_two::macro_pkg\npublic macro Build(input: Tokens): Tokens { return input }",
        )
        val consumer = myFixture.configureByText(
            "consumer.cj",
            "package consumer\nimport org_one::macro_pkg.Bu<caret>ild\nfunc use() { @Build(42) }",
        ) as CjFile
        val sourceVirtualFile = assertNotNull(consumer.virtualFile)
        val importLeaf = assertNotNull(consumer.findReferenceAt(myFixture.editor.caretModel.offset))
        val importResolveResultsFuture = ApplicationManager.getApplication().executeOnPooledThread(Callable {
            project.runReadActionInSmartMode {
                (importLeaf as PsiPolyVariantReference).multiResolve(false).toList()
            }
        })
        val importResolveResults = PlatformTestUtil.waitForFuture(importResolveResultsFuture, TimeUnit.SECONDS.toMillis(30))
        assertEquals(1, importResolveResults.size, "The import leaf must have exactly one macro target.")
        assertSame(
            macroDeclaration,
            importResolveResults.single().element,
            "The organization-qualified import name must resolve uniquely through the matching macro package.",
        )

        myFixture.performEditorAction(IdeActions.ACTION_GOTO_DECLARATION)

        val targetEditor = assertNotNull(
            (FileEditorManager.getInstance(project) as FileEditorManagerEx).selectedTextEditor,
            "Go To Declaration on the imported macro name must open its macro definition.",
        )
        val targetPsi = assertNotNull(PsiDocumentManager.getInstance(project).getPsiFile(targetEditor.document))
        val targetLeaf = assertNotNull(targetPsi.findElementAt(targetEditor.caretModel.offset))
        assertTrue(targetEditor.virtualFile != sourceVirtualFile, "Navigation must leave the import statement.")
        assertSame(
            macroDeclaration,
            PsiTreeUtil.getParentOfType(targetLeaf, CjMacroDeclaration::class.java, false),
            "The import's macro name must navigate to the exact macro declaration.",
        )
    }

    @ProjectDescriptorKind(CANGJIE_WITH_STDLIB)
    fun testUnresolvedMacroCalleeDoesNotFallBackToAnOrdinaryCallable() {
        val consumer = myFixture.configureByText(
            "consumer.cj",
            "package consumer\nfunc Missing(input: Int64): Int64 { return input }\nfunc use() { @Mis<caret>sing(42) }",
        ) as CjFile
        val macroExpression = assertNotNull(PsiTreeUtil.findChildOfType(consumer, CjMacroExpression::class.java))
        val callee = assertNotNull(macroExpression.referenceExpression)
        val references = callee.references.filterIsInstance<CjReference>()

        assertEquals(1, references.size, "A macro callee has one macro-namespace reference, not an ordinary CFIR name reference.")
        assertTrue(references.single().multiResolve(false).isEmpty())
        assertEquals("Missing", references.single().canonicalText)
    }

    @ProjectDescriptorKind(CANGJIE_WITH_STDLIB)
    fun testCompletionInsertsOrganizationQualifiedMacroPackageImport() {
        val orgOneDeclaration = addMacroPackage(
            "orgOneMacro.cj",
            "macro package org_one::macro_pkg\npublic macro Build(input: Tokens): Tokens { return input }",
        )
        addMacroPackage(
            "orgTwoMacro.cj",
            "macro package org_two::macro_pkg\npublic macro Build(input: Tokens): Tokens { return input }",
        )
        myFixture.configureByText(
            "consumer.cj",
            "package consumer\nfunc use() { @Bu<caret>(42) }",
        )

        myFixture.completeAfterAnalysisReady()
        val lookup = assertNotNull(LookupManager.getInstance(project).activeLookup)
        val selected = lookup.items.single { item ->
            if (item.lookupString != "Build") return@single false
            val presentation = LookupElementPresentation()
            item.renderElement(presentation)
            presentation.tailText?.contains("org_one::macro_pkg") == true
        }
        lookup.currentItem = selected
        myFixture.finishLookup('\n')

        assertEquals(
            "package consumer\n\nimport org_one::macro_pkg.Build\n\nfunc use() { @Build(42) }",
            myFixture.file.text,
        )
        assertSame(orgOneDeclaration, resolveMacroInCurrentPsi(myFixture.file as CjFile).single())
    }

    private fun addMacroPackage(path: String, source: String): CjMacroDeclaration {
        val file = myFixture.addFileToProject(path, source) as CjFile
        return assertNotNull(PsiTreeUtil.findChildOfType(file, CjMacroDeclaration::class.java))
    }

    private fun resolveMacro(file: CjFile): List<CjMacroDeclaration> {
        myFixture.configureFromExistingVirtualFile(file.virtualFile)
        PsiDocumentManager.getInstance(project).commitAllDocuments()

        return resolveMacroInCurrentPsi(file)
    }

    private fun resolveMacroInCurrentPsi(file: CjFile): List<CjMacroDeclaration> {
        PsiDocumentManager.getInstance(project).commitAllDocuments()
        return ApplicationManager.getApplication().executeOnPooledThread(Callable {
            project.runReadActionInSmartMode {
                val expression = assertNotNull(PsiTreeUtil.findChildOfType(file, CjMacroExpression::class.java))
                assertNotNull(expression.referenceExpression?.mainReference).multiResolve(false)
                    .mapNotNull { it.element as? CjMacroDeclaration }
            }
        }).get()
    }
}
