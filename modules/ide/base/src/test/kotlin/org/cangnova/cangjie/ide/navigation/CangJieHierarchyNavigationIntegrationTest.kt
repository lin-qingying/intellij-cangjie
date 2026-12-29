@file:OptIn(
    org.cangnova.cangjie.analysis.api.CaAllowAnalysisOnEdt::class,
    org.cangnova.cangjie.analysis.api.CaPlatformInterface::class,
)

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

package org.cangnova.cangjie.ide.navigation

import com.intellij.codeInsight.daemon.LineMarkerInfo
import com.intellij.icons.AllIcons
import com.intellij.ide.hierarchy.LanguageTypeHierarchy
import com.intellij.lang.LanguageCodeInsightActionHandler
import com.intellij.lang.LanguageExtension
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.PsiElement
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.searches.DefinitionsScopedSearch
import com.intellij.psi.stubs.StubIndex
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.LightProjectDescriptor
import org.cangnova.cangjie.analysis.api.permissions.allowAnalysisOnEdt
import org.cangnova.cangjie.ide.base.index.CangJieStubIndexKeys
import org.cangnova.cangjie.ide.hierarchy.CangJieSubtypesHierarchyTreeStructure
import org.cangnova.cangjie.ide.hierarchy.CangJieSupertypesHierarchyTreeStructure
import org.cangnova.cangjie.ide.hierarchy.CangJieTypeHierarchyProvider
import org.cangnova.cangjie.ide.hierarchy.CangJieTypeHierarchyTreeStructure
import org.cangnova.cangjie.ide.lineMarkers.CangJieInheritanceLineMarkerProvider
import org.cangnova.cangjie.lang.CangJieLanguage
import org.cangnova.cangjie.psi.CjClass
import org.cangnova.cangjie.psi.CjExtend
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjInterface
import org.cangnova.cangjie.psi.CjNamedFunction
import org.cangnova.cangjie.psi.CjProperty
import org.cangnova.cangjie.psi.CjTypeAlias
import org.cangnova.cangjie.psi.CjTypeStatement
import org.cangnova.cangjie.test.CangJieConfigLibraryUtil
import org.cangnova.cangjie.test.CangJieLightPlatformCodeInsightFixtureTestCase
import org.cangnova.cangjie.test.CangJieStdlibLightProjectDescriptor
import org.cangnova.cangjie.toolchain.api.CjProjectSdkConfig
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 宿主 IDE 层的继承导航、重写查找、持久反向 StubIndex、Gutter 图标与 TypeHierarchy 端到端集成测试。
 */
class CangJieHierarchyNavigationIntegrationTest : CangJieLightPlatformCodeInsightFixtureTestCase() {
    override fun getProjectDescriptor(): LightProjectDescriptor = CangJieStdlibLightProjectDescriptor.INSTANCE

    private lateinit var libraryName: String

    override fun setUp() {
        super.setUp()
        libraryName = "stdlib-hierarchy-navigation-${getTestName(true)}"
        val sdk = requireNotNull(CjProjectSdkConfig.getInstance(project).getProjectSdk())
        val module = requireNotNull(ModuleManager.getInstance(project).modules.firstOrNull())
        val root = requireNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(sdk.stdlibPath))
        CangJieConfigLibraryUtil.addLibrary(module, libraryName, root)
    }

    override fun tearDown() {
        try {
            if (::libraryName.isInitialized) {
                ModuleManager.getInstance(project).modules.firstOrNull()?.let { module ->
                    CangJieConfigLibraryUtil.removeLibrary(module, libraryName)
                }
            }
        } finally {
            super.tearDown()
        }
    }

    fun testExtensionPointsAreRegistered() {
        val gotoSuperHandler = LanguageExtension<LanguageCodeInsightActionHandler>("com.intellij.codeInsight.gotoSuper")
            .forLanguage(CangJieLanguage)
        assertIs<CangJieGotoSuperActionHandler>(gotoSuperHandler)

        val hierarchyProvider = LanguageTypeHierarchy.INSTANCE.forLanguage(CangJieLanguage)
        assertIs<CangJieTypeHierarchyProvider>(hierarchyProvider)

        assertTrue(
            DefinitionsScopedSearch.EP_NAME.extensionList.any { it is CangJieDefinitionsScopedSearcher },
            "CangJieDefinitionsScopedSearcher 必须注册到 definitionsScopedSearch 扩展点",
        )
    }

    fun testPersistentSuperTypeAndTypeAliasIndices() {
        val file = configureHierarchyFixture()
        val scope = GlobalSearchScope.fileScope(file)

        val greeterSubtypes = StubIndex.getElements(
            CangJieStubIndexKeys.SUPER_TYPE,
            "Greeter",
            project,
            scope,
            CjTypeStatement::class.java,
        )
        assertTrue(greeterSubtypes.any { it is CjClass && it.name == "BaseGreeter" })
        assertTrue(greeterSubtypes.any { it is CjExtend })

        val aliasesOfBase = StubIndex.getElements(
            CangJieStubIndexKeys.TYPE_ALIAS_BY_EXPANSION,
            "BaseGreeter",
            project,
            scope,
            CjTypeAlias::class.java,
        )
        assertTrue(aliasesOfBase.any { it.name == "BaseAlias" })
    }

    fun testGotoSuperAndDefinitionsScopedSearchEndToEnd() {
        val file = configureHierarchyFixture()
        allowAnalysisOnEdt {
            val greeter = findType<CjInterface>(file, "Greeter")
            val baseGreeter = findType<CjClass>(file, "BaseGreeter")
            val midGreeter = findType<CjClass>(file, "MidGreeter")
            val leafGreeter = findType<CjClass>(file, "LeafGreeter")
            val externalHost = findType<CjClass>(file, "ExternalHost")
            val subExternalHost = findType<CjClass>(file, "SubExternalHost")
            val extendDecl = PsiTreeUtil.findChildrenOfType(file, CjExtend::class.java).single()

            val greeterGreet = findFunc(greeter, "greet")
            val baseGreetString = baseGreeter.declarations
                .filterIsInstance<CjNamedFunction>()
                .single { it.name == "greet" && it.valueParameters.singleOrNull()?.name == "name" }
            val baseGreetInt = baseGreeter.declarations
                .filterIsInstance<CjNamedFunction>()
                .single { it.name == "greet" && it.valueParameters.singleOrNull()?.name == "count" }
            val leafGreet = findFunc(leafGreeter, "greet")
            val extendGreet = findFunc(extendDecl, "greet")

            val gotoSuper = CangJieGotoSuperActionHandler()
            assertEquals(listOf<PsiElement>(greeter), gotoSuper.findSuperNavigationTargets(project, baseGreeter))
            assertEquals(listOf<PsiElement>(baseGreeter), gotoSuper.findSuperNavigationTargets(project, midGreeter))
            assertEquals(listOf<PsiElement>(greeter), gotoSuper.findSuperNavigationTargets(project, extendDecl))
            assertTrue(gotoSuper.findSuperNavigationTargets(project, externalHost).isEmpty())

            assertEquals(listOf<PsiElement>(greeterGreet), gotoSuper.findSuperNavigationTargets(project, baseGreetString))
            assertEquals(listOf<PsiElement>(baseGreetString), gotoSuper.findSuperNavigationTargets(project, leafGreet))
            assertEquals(listOf<PsiElement>(greeterGreet), gotoSuper.findSuperNavigationTargets(project, extendGreet))
            assertTrue(gotoSuper.findSuperNavigationTargets(project, baseGreetInt).isEmpty())

            // Ctrl+Alt+B：DefinitionsScopedSearch 查找接口子类与成员重写
            val greeterImpls = DefinitionsScopedSearch.search(greeter).findAll()
            assertTrue(greeterImpls.containsAll(listOf(baseGreeter, midGreeter, leafGreeter, extendDecl, subExternalHost)))

            val greetOverrides = DefinitionsScopedSearch.search(greeterGreet).findAll()
            assertEquals(setOf<PsiElement>(baseGreetString, leafGreet, extendGreet), greetOverrides.toSet())
            assertFalse(greetOverrides.contains(baseGreetInt))

            val greeterLabel = findProp(greeter, "label")
            val baseLabel = findProp(baseGreeter, "label")
            val leafLabel = findProp(leafGreeter, "label")
            val extendLabel = findProp(extendDecl, "label")
            val labelOverrides = DefinitionsScopedSearch.search(greeterLabel).findAll()
            assertEquals(setOf<PsiElement>(baseLabel, leafLabel, extendLabel), labelOverrides.toSet())
        }
    }

    fun testInheritanceLineMarkersAreAnchoredAndAccurate() {
        val file = configureHierarchyFixture()
        allowAnalysisOnEdt {
            val greeter = findType<CjInterface>(file, "Greeter")
            val baseGreeter = findType<CjClass>(file, "BaseGreeter")
            val leafGreeter = findType<CjClass>(file, "LeafGreeter")
            val externalHost = findType<CjClass>(file, "ExternalHost")

            val greeterGreet = findFunc(greeter, "greet")
            val baseGreetString = baseGreeter.declarations
                .filterIsInstance<CjNamedFunction>()
                .single { it.name == "greet" && it.valueParameters.singleOrNull()?.name == "name" }
            val leafGreet = findFunc(leafGreeter, "greet")
            val ownFunc = findFunc(externalHost, "own")

            val provider = CangJieInheritanceLineMarkerProvider()
            val allLeaves = PsiTreeUtil.collectElements(file) { it.firstChild == null }.toList()
            val markers = mutableListOf<LineMarkerInfo<*>>()
            provider.collectSlowLineMarkers(allLeaves, markers)

            val markersByElement = markers.groupBy { it.element }

            val greeterMarker = markersByElement[assertNotNull(greeter.nameIdentifier)]?.singleOrNull()
            assertNotNull(greeterMarker, "被实现的接口 Greeter 应显示向下实现图标")
            assertEquals(AllIcons.Gutter.ImplementedMethod, greeterMarker.icon)

            val greeterGreetMarker = markersByElement[assertNotNull(greeterGreet.nameIdentifier)]?.singleOrNull()
            assertNotNull(greeterGreetMarker, "被实现的接口方法 Greeter.greet 应显示向下实现图标")
            assertEquals(AllIcons.Gutter.ImplementedMethod, greeterGreetMarker.icon)

            val baseGreetMarkers = markersByElement[assertNotNull(baseGreetString.nameIdentifier)].orEmpty()
            assertEquals(
                setOf(AllIcons.Gutter.ImplementingMethod, AllIcons.Gutter.OverridenMethod),
                baseGreetMarkers.map { it.icon }.toSet(),
                "BaseGreeter.greet 既实现接口又被子类重写，应同时有向上实现和向下被重写两个图标",
            )

            val leafGreetMarker = markersByElement[assertNotNull(leafGreet.nameIdentifier)]?.singleOrNull()
            assertNotNull(leafGreetMarker, "LeafGreeter.greet 应显示向上重写图标")
            assertEquals(AllIcons.Gutter.OverridingMethod, leafGreetMarker.icon)

            assertTrue(
                markersByElement[assertNotNull(ownFunc.nameIdentifier)].isNullOrEmpty(),
                "普通未重写且未被重写的 ExternalHost.own 不应产生任何继承图标",
            )
        }
    }

    fun testTypeHierarchyTreeStructures() {
        val file = configureHierarchyFixture()
        allowAnalysisOnEdt {
            val greeter = findType<CjInterface>(file, "Greeter")
            val baseGreeter = findType<CjClass>(file, "BaseGreeter")
            val midGreeter = findType<CjClass>(file, "MidGreeter")
            val leafGreeter = findType<CjClass>(file, "LeafGreeter")

            val supertypesTree = CangJieSupertypesHierarchyTreeStructure(project, leafGreeter)
            val leafParents = supertypesTree.getChildElements(supertypesTree.rootElement)
                .map { (it as com.intellij.ide.hierarchy.HierarchyNodeDescriptor).psiElement }
            assertEquals(listOf<PsiElement>(midGreeter), leafParents)

            val subtypesTree = CangJieSubtypesHierarchyTreeStructure(project, baseGreeter)
            val baseChildren = subtypesTree.getChildElements(subtypesTree.rootElement)
                .map { (it as com.intellij.ide.hierarchy.HierarchyNodeDescriptor).psiElement }
            assertEquals(listOf<PsiElement>(midGreeter), baseChildren)

            val fullTree = CangJieTypeHierarchyTreeStructure(project, midGreeter)
            assertEquals(greeter, (fullTree.rootElement as com.intellij.ide.hierarchy.HierarchyNodeDescriptor).psiElement)
            assertEquals(midGreeter, fullTree.baseDescriptor.psiElement)
        }
    }

    private fun configureHierarchyFixture(): CjFile {
        return myFixture.configureByText(
            "hierarchy_test.cj",
            """
            package ideNavTest

            public interface Greeter {
                func greet(name: String): String
                prop label: String
            }

            public open class BaseGreeter <: Greeter {
                public open func greet(name: String): String {
                    return "base:" + name
                }

                public open func greet(count: Int64): String {
                    return "count"
                }

                public open prop label: String {
                    get() { "base" }
                }
            }

            public type BaseAlias = BaseGreeter

            public open class MidGreeter <: BaseAlias {
            }

            public class LeafGreeter <: MidGreeter {
                public override func greet(name: String): String {
                    return "leaf:" + name
                }

                public override prop label: String {
                    get() { "leaf" }
                }
            }

            public open class ExternalHost {
                public func own(): Unit {}
            }

            extend ExternalHost <: Greeter {
                public func greet(name: String): String {
                    return "ext:" + name
                }

                public prop label: String {
                    get() { "ext" }
                }
            }

            public class SubExternalHost <: ExternalHost {
            }
            """.trimIndent(),
        ) as CjFile
    }

    private inline fun <reified T : CjTypeStatement> findType(file: CjFile, name: String): T =
        PsiTreeUtil.findChildrenOfType(file, T::class.java).single { it.name == name }

    private fun findFunc(owner: CjTypeStatement, name: String): CjNamedFunction =
        owner.declarations.filterIsInstance<CjNamedFunction>().single { it.name == name }

    private fun findProp(owner: CjTypeStatement, name: String): CjProperty =
        owner.declarations.filterIsInstance<CjProperty>().single { it.name == name }
}
