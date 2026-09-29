package org.cangnova.cangjie.ide.references

import com.intellij.psi.PsiDocumentManager
import com.intellij.openapi.application.ApplicationManager
import org.cangnova.cangjie.utils.runReadActionInSmartMode
import java.util.concurrent.Callable
import com.intellij.psi.util.PsiTreeUtil
import org.cangnova.cangjie.idea.references.mainReference
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjImportGroup
import org.cangnova.cangjie.psi.CjNamedDeclaration
import org.cangnova.cangjie.psi.CjSimpleNameExpression
import org.cangnova.cangjie.psi.packgae.CangJiePackage
import org.cangnova.cangjie.test.CangJieLightCodeInsightFixtureTestCase
import org.cangnova.cangjie.test.CANGJIE_WITH_STDLIB
import org.cangnova.cangjie.test.ProjectDescriptorKind
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** 通过 IDE 真实模块、文件索引及 Analysis 服务验证分组前缀和叶项导航。 */
class CangJieImportGroupNavigationTest : CangJieLightCodeInsightFixtureTestCase() {
    @ProjectDescriptorKind(CANGJIE_WITH_STDLIB)
    fun testOrganizationQualifiedGroupNavigatesToItsOwnPackageAndClass() {
        val firstFile = myFixture.addFileToProject(
            "org1/Box.cj", "package org1::sample.lib\npublic class Box {}",
        )
        val secondFile = myFixture.addFileToProject(
            "org2/Box.cj", "package org2::sample.lib\npublic class Box {}",
        )
        val consumerFile = myFixture.addFileToProject(
            "consumer.cj", "package consumer\nimport org1::sample.lib.{Box}\nfunc consume(): Unit {}",
        )
        // 物理源码必须经插件文件类型装配成为仓颉 PSI，不能用临时内存文件替代导航输入。
        assertIs<CjFile>(firstFile)
        assertIs<CjFile>(secondFile)
        val consumer = assertIs<CjFile>(consumerFile)
        myFixture.configureFromExistingVirtualFile(consumer.virtualFile)
        PsiDocumentManager.getInstance(project).commitAllDocuments()

        // 与产品导航入口一致，在后台智能读动作内执行分析，不放宽 EDT 分析权限。
        ApplicationManager.getApplication().executeOnPooledThread(Callable {
            project.runReadActionInSmartMode {
                val group = assertNotNull(PsiTreeUtil.findChildOfType(consumer, CjImportGroup::class.java))
                val prefixReference = PsiTreeUtil.findChildrenOfType(group.importedReference, CjSimpleNameExpression::class.java)
                    .maxBy { it.textOffset }
                val packageResults = prefixReference.mainReference.multiResolve(false).mapNotNull { it.element }
                assertEquals(1, packageResults.size)
                val psiPackage = assertIs<CangJiePackage>(packageResults.single())
                assertEquals("sample.lib", psiPackage.qualifiedName)
                assertEquals("org1", psiPackage.organizationName?.asString())
                assertTrue(psiPackage.manager.areElementsEquivalent(psiPackage, prefixReference.mainReference.resolve()))
                val firstDirectory = assertNotNull(firstFile.containingDirectory)
                val secondDirectory = assertNotNull(secondFile.containingDirectory)
                assertEquals(setOf(firstDirectory.virtualFile), psiPackage.directories.map { it.virtualFile }.toSet())
                assertTrue(psiPackage.canNavigate())
                assertTrue(psiPackage.directories.none { it.virtualFile == secondDirectory.virtualFile })

                val leafReference = group.importItems.single().importedReference as CjSimpleNameExpression
                val leafResults = leafReference.mainReference.multiResolve(false).mapNotNull { it.element }
                assertEquals(1, leafResults.size)
                val declaration = assertIs<CjNamedDeclaration>(leafResults.single())
                assertEquals("Box", declaration.name)
                assertEquals(firstFile.virtualFile, declaration.containingFile.virtualFile)
                assertEquals("org1", declaration.containingCjFile.packageDirective?.organizationName?.asString())
            }
        }).get()
    }
}
