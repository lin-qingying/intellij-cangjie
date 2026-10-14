package org.cangnova.cangjie.ide.references

import com.intellij.openapi.application.ApplicationManager
import com.intellij.codeInsight.lookup.LookupElementPresentation
import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.search.LocalSearchScope
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.psi.util.PsiTreeUtil
import org.cangnova.cangjie.idea.references.mainReference
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjMacroDeclaration
import org.cangnova.cangjie.psi.CjMacroExpression
import org.cangnova.cangjie.test.CANGJIE_WITH_STDLIB
import org.cangnova.cangjie.test.CangJieLightCodeInsightFixtureTestCase
import org.cangnova.cangjie.test.ProjectDescriptorKind
import org.cangnova.cangjie.utils.runReadActionInSmartMode
import java.util.concurrent.Callable
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame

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
    fun testCompletionInsertsOrganizationQualifiedMacroPackageImport() {
        addMacroPackage(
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

        myFixture.completeBasic()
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
            "package consumer\n\nimport org_one::macro_pkg.*\n\nfunc use() { @Build(42) }",
            myFixture.file.text,
        )
    }

    private fun addMacroPackage(path: String, source: String): CjMacroDeclaration {
        val file = myFixture.addFileToProject(path, source) as CjFile
        return assertNotNull(PsiTreeUtil.findChildOfType(file, CjMacroDeclaration::class.java))
    }

    private fun resolveMacro(file: CjFile): List<CjMacroDeclaration> {
        myFixture.configureFromExistingVirtualFile(file.virtualFile)
        PsiDocumentManager.getInstance(project).commitAllDocuments()

        return ApplicationManager.getApplication().executeOnPooledThread(Callable {
            project.runReadActionInSmartMode {
                val expression = assertNotNull(PsiTreeUtil.findChildOfType(file, CjMacroExpression::class.java))
                assertNotNull(expression.mainReference).multiResolve(false)
                    .mapNotNull { it.element as? CjMacroDeclaration }
            }
        }).get()
    }
}
