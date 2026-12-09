package org.cangnova.cangjie.ide.settings

import com.intellij.openapi.ui.DialogPanel
import java.awt.Container
import javax.swing.JRadioButton
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.cangnova.cangjie.configurable.CangJieLanguageServerConfigurable
import org.cangnova.cangjie.ide.base.settings.CangJieSemanticEngine
import org.cangnova.cangjie.ide.base.settings.CangJieSemanticEngineService
import org.cangnova.cangjie.messages.CangJieUiBundle
import org.cangnova.cangjie.test.CangJieLightCodeInsightFixtureTestCase

class CangJieSemanticEngineServiceTest : CangJieLightCodeInsightFixtureTestCase() {
    override fun setUp() {
        super.setUp()
        CangJieSemanticEngineService.getInstance(project)
            .loadState(CangJieSemanticEngineService.State())
    }

    override fun tearDown() {
        try {
            CangJieSemanticEngineService.getInstance(project).select(CangJieSemanticEngine.CFIR)
        } finally {
            super.tearDown()
        }
    }

    fun testProjectEngineDefaultsToCfirAndRoundTripsThroughState() {
        val settings = CangJieSemanticEngineService.getInstance(project)
        assertEquals(CangJieSemanticEngine.CFIR, settings.engine)

        settings.select(CangJieSemanticEngine.LSP)
        val savedState = settings.state
        settings.select(CangJieSemanticEngine.CFIR)
        settings.loadState(savedState)

        assertEquals(CangJieSemanticEngine.LSP, settings.engine)
    }

    fun testConfigurableResetAndApply() {
        val settings = CangJieSemanticEngineService.getInstance(project)
        settings.select(CangJieSemanticEngine.LSP)
        val configurable = CangJieLanguageServerConfigurable(project)

        try {
            val panel = configurable.createComponent() as DialogPanel
            val cfirButton = assertNotNull(
                findRadioButton(panel, CangJieUiBundle.message("cangJie.languageServer.engine.cfir")),
            )
            val lspButton = assertNotNull(
                findRadioButton(panel, CangJieUiBundle.message("cangJie.languageServer.engine.lsp")),
            )

            cfirButton.doClick()
            assertTrue(configurable.isModified)
            configurable.reset()
            assertTrue(lspButton.isSelected)
            assertEquals(CangJieSemanticEngine.LSP, settings.engine)
            assertFalse(configurable.isModified)

            cfirButton.doClick()
            configurable.apply()
            assertEquals(CangJieSemanticEngine.CFIR, settings.engine)
        } finally {
            configurable.disposeUIResources()
        }
    }

    private fun findRadioButton(container: Container, text: String): JRadioButton? {
        for (component in container.components) {
            if (component is JRadioButton && component.text == text) return component
            if (component is Container) {
                findRadioButton(component, text)?.let { return it }
            }
        }
        return null
    }
}
