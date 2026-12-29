package org.cangnova.cangjie.ide.documentation

import com.intellij.codeInsight.navigation.fileLocation
import com.intellij.codeInsight.navigation.fileStatusAttributes
import com.intellij.icons.AllIcons
import com.intellij.navigation.ColoredItemPresentation
import com.intellij.navigation.NavigationItem
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.TextAttributesKey
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.util.Iconable
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.impl.light.LightElement
import com.intellij.psi.util.PsiTreeUtil
import org.cangnova.cangjie.lang.CangJieLanguage
import org.cangnova.cangjie.psi.CjNamedFunction
import org.cangnova.cangjie.test.CangJieLightPlatformCodeInsightFixtureTestCase
import java.awt.Color
import javax.swing.Icon
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame

/** 验证文档窗口的可见展示合同，防止公开 API 迁移丢失名称、主题样式和项目位置。 */
class CangJieDocumentationPresentationTest : CangJieLightPlatformCodeInsightFixtureTestCase() {
    fun testSourceDeclarationShowsItsNameAndProjectLocation() {
        val file = myFixture.addFileToProject("sample/Greeter.cj", """
            package sample.docs
            class Greeter {
                func greet(): Int64 { return 1 }
            }
        """.trimIndent())
        val function = PsiTreeUtil.findChildrenOfType(file, CjNamedFunction::class.java).single()
        val target = assertNotNull(CangJiePsiDocumentationTargetProvider().documentationTarget(function, function))
        val restored = assertNotNull(target.createPointer().dereference())
        val presentation = restored.computePresentation()

        assertEquals("greet", presentation.presentableText)
        assertEquals(function.getIcon(Iconable.ICON_FLAG_VISIBILITY or Iconable.ICON_FLAG_READ_STATUS), presentation.icon)
        val location = assertNotNull(fileLocation(project, file.virtualFile))
        assertEquals(location.text, presentation.locationText)
        assertEquals(location.icon, presentation.locationIcon)
    }

    fun testColoredItemKeepsItsDisplayNameContainerAndThemeAttributes() {
        val file = myFixture.addFileToProject("sample/Presentation.cj", "package sample.docs")
        val attributes = TextAttributes().apply { foregroundColor = Color(17, 41, 83) }
        val key = TextAttributesKey.createTextAttributesKey("CangJieDocumentationPresentationTest.name", attributes)
        val element = PresentedElement(file, key)
        for (target in listOf(CangJieDocumentationTarget(element, element), LegacyPsiDocumentationTarget(element, element))) {
            val presentation = target.computePresentation()
            assertEquals("greet(value: Int64)", presentation.presentableText)
            assertSame(AllIcons.Nodes.Function, presentation.icon)
            assertEquals("sample.docs.Greeter", presentation.containerText)
            assertEquals(EditorColorsManager.getInstance().schemeForCurrentUITheme.getAttributes(key), presentation.presentableTextAttributes)
            assertEquals(fileStatusAttributes(project, file.virtualFile), presentation.containerTextAttributes)
            val location = assertNotNull(fileLocation(project, file.virtualFile))
            assertEquals(location.text, presentation.locationText)
            assertEquals(location.icon, presentation.locationIcon)
        }
    }

    private class PresentedElement(
        private val file: PsiFile,
        private val key: TextAttributesKey,
    ) : LightElement(file.manager, CangJieLanguage), NavigationItem {
        override fun getName(): String = "greet"
        override fun getText(): String = "func greet(value: Int64): Int64 { return value }"
        override fun getContainingFile(): PsiFile = file
        override fun getIcon(flags: Int): Icon = AllIcons.Nodes.Function
        override fun getPresentation(): ColoredItemPresentation = object : ColoredItemPresentation {
            override fun getPresentableText(): String = "greet(value: Int64)"
            override fun getLocationString(): String = "(in sample.docs.Greeter)"
            override fun getTextAttributesKey(): TextAttributesKey = key
            override fun getIcon(unused: Boolean): Icon = AllIcons.Nodes.Function
        }
        override fun toString(): String = "PresentedElement"
        override fun copy(): PsiElement = PresentedElement(file, key)
    }
}
