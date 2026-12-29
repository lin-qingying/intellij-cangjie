@file:OptIn(org.cangnova.cangjie.analysis.api.CaPlatformInterface::class, org.cangnova.cangjie.analysis.api.CaExperimentalApi::class)

package org.cangnova.cangjie.ide.index

import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.stubs.StubIndex
import com.intellij.psi.util.PsiTreeUtil
import org.cangnova.cangjie.analysis.api.analyze
import org.cangnova.cangjie.analysis.api.components.CaDiagnosticCheckerFilter
import org.cangnova.cangjie.analysis.api.permissions.allowAnalysisOnEdt
import org.cangnova.cangjie.analysis.api.platform.declarations.CangJieDeclarationProviderFactory
import org.cangnova.cangjie.analysis.api.platform.projectStructure.CangJieProjectStructureProvider
import org.cangnova.cangjie.ide.base.index.CangJieStubIndexKeys
import org.cangnova.cangjie.name.CallableId
import org.cangnova.cangjie.name.FqName
import org.cangnova.cangjie.name.Name
import org.cangnova.cangjie.psi.CjEnumConstructor
import org.cangnova.cangjie.psi.CjElement
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjSimpleNameExpression
import org.cangnova.cangjie.test.CangJieLightPlatformCodeInsightFixtureTestCase
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 真实物理文件的持久 StubIndex、包 provider 和共享前端同时覆盖裸 Unsigned 构造项。 */
class CangJieEnumConstructorIndexTest : CangJieLightPlatformCodeInsightFixtureTestCase() {
    fun testProtectedEnumPrefixIndexPackageProviderAndBareArgumentResolve() {
        val enumFile = assertIs<CjFile>(myFixture.addFileToProject("EnumFiles.cj", ENUM_SOURCE))
        val main = assertIs<CjFile>(myFixture.addFileToProject("Main.cj", MAIN_SOURCE))
        myFixture.configureFromExistingVirtualFile(main.virtualFile)
        assertTrue(enumFile.isPhysical && main.isPhysical, "必须使用实际 indexed 文件，不能落入 nonPhysical provider")
        val constructor = PsiTreeUtil.findChildrenOfType(enumFile, CjEnumConstructor::class.java).single()
        val scope = GlobalSearchScope.projectScope(project)
        val rawIndex = StubIndex.getElements(CangJieStubIndexKeys.ENUM_CONSTRUCTOR, "p:Uns", project, scope, CjElement::class.java)
        assertTrue(rawIndex.all { it is CjEnumConstructor }, "枚举索引不能包含其它声明种类")
        val indexed = rawIndex.filterIsInstance<CjEnumConstructor>()
        assertEquals(listOf("Unsigned"), indexed.map { it.name })
        assertSame(constructor, indexed.single())
        val declarationProvider = CangJieDeclarationProviderFactory.getInstance(project).createDeclarationProvider(scope, null)
        val packageName = FqName("enumprobe")
        assertEquals(listOf(constructor), declarationProvider.getTopLevelEnumConstructors(CallableId(packageName, Name.identifier("Unsigned"))).toList())
        assertTrue(Name.identifier("Unsigned") in declarationProvider.getTopLevelEnumConstructorNamesInPackage(packageName))
        val module = CangJieProjectStructureProvider.getInstance(project).getModule(main, null)
        val moduleProvider = CangJieDeclarationProviderFactory.getInstance(project).createDeclarationProvider(module.baseContentScope, module)
        assertEquals(listOf(constructor), moduleProvider.getTopLevelEnumConstructors(CallableId(packageName, Name.identifier("Unsigned"))).toList())
        assertTrue(Name.identifier("Unsigned") in moduleProvider.getTopLevelEnumConstructorNamesInPackage(packageName))
        allowAnalysisOnEdt {
            analyze(main) {
                val diagnostics = main.collectDiagnostics(CaDiagnosticCheckerFilter.EXTENDED_AND_COMMON_CHECKERS)
                assertFalse(diagnostics.any { it.factoryName.startsWith("UNRESOLVED") }, diagnostics.map { it.factoryName }.toString())
                assertEquals(1, diagnostics.count { it.factoryName == "RETURN_TYPE_MISMATCH" }, "保留独立 badReturn 的完整正文诊断")
                val references = PsiTreeUtil.findChildrenOfType(main, CjSimpleNameExpression::class.java).filter { it.referencedName == "Unsigned" }
                assertEquals(2, references.size)
                references.forEach { reference -> assertEquals(listOf(constructor), reference.resolveToSymbols().map { it.psi }) }
            }
        }
    }

    private companion object {
        val ENUM_SOURCE = """
            protected package enumprobe
            protected enum ColumnFlag {
                | Unsigned
            }
        """.trimIndent()
        val MAIN_SOURCE = """
            protected package enumprobe
            protected class ColumnDefinition {
                public func hasFlag(flag: ColumnFlag): Bool {
                    match (flag) { case Unsigned => true }
                }
            }
            protected func use(definition: ColumnDefinition): Bool {
                return definition.hasFlag(Unsigned)
            }
            protected func badReturn(value: Bool): Int64 { return value }
        """.trimIndent()
    }
}
