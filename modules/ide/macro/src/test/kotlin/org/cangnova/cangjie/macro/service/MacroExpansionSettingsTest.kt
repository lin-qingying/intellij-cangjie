package org.cangnova.cangjie.macro.service

import com.intellij.util.ui.UIUtil
import com.intellij.util.xmlb.XmlSerializer
import org.cangnova.cangjie.test.CangJieLightPlatformCodeInsightFixtureTestCase

/** 在真实项目宿主中验证宏源码编译许可的默认值及持久化恢复。 */
class MacroExpansionSettingsTest : CangJieLightPlatformCodeInsightFixtureTestCase() {
    fun testMacroSourceCompilationRequiresExplicitProjectPermission() {
        val settings = MacroExpansionSettings(project)

        assertFalse(settings.autoCompileMacroSource)
        assertFalse(settings.getState().autoCompileMacroSource)
    }

    fun testEnabledMacroSourceCompilationPermissionSurvivesStateSerialization() {
        val settings = MacroExpansionSettings(project)
        settings.autoCompileMacroSource = true
        UIUtil.dispatchAllInvocationEvents()

        val serialized = XmlSerializer.serialize(settings.getState())
        val restored = MacroExpansionSettings(project)
        restored.loadState(XmlSerializer.deserialize(serialized, MacroExpansionSettings.State::class.java))

        assertTrue(restored.autoCompileMacroSource)
        assertTrue(restored.getState().autoCompileMacroSource)
    }

    fun testOldStateWithoutCompilationPermissionKeepsItDisabled() {
        val settings = MacroExpansionSettings(project)
        settings.autoCompileMacroSource = true
        UIUtil.dispatchAllInvocationEvents()
        settings.loadState(XmlSerializer.deserialize(org.jdom.Element("State"), MacroExpansionSettings.State::class.java))

        assertFalse(settings.autoCompileMacroSource)
    }
}
