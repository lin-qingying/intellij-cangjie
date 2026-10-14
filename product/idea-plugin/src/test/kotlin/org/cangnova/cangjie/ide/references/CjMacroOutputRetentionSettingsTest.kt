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

package org.cangnova.cangjie.ide.references

import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.editor.LogicalPosition
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.xdebugger.impl.XSourcePositionImpl
import org.jdom.Element
import org.cangnova.cangjie.cjpm.toml.CjpmMacroDebugOption
import org.cangnova.cangjie.lang.CangJieFileType
import org.cangnova.cangjie.run.CangJieBuildManager
import org.cangnova.cangjie.run.CangJieProgramRunConfiguration
import org.cangnova.cangjie.run.CangJieProgramRunConfigurationType
import org.cangnova.cangjie.debugger.macro.MacroDebugPositionSynchronizer
import org.cangnova.cangjie.debugger.macro.MacroDebugSessionLauncher
import java.awt.datatransfer.DataFlavor
import kotlin.test.assertFalse
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.cangnova.cangjie.macro.service.MacroExpansionOptions
import org.cangnova.cangjie.macro.service.MacroExpansionSettings
import org.cangnova.cangjie.test.CANGJIE_WITH_STDLIB
import org.cangnova.cangjie.test.CangJieLightCodeInsightFixtureTestCase
import org.cangnova.cangjie.test.ProjectDescriptorKind

/** 宏展开行为、项目视图可见性和编译器输出保留由各自的设置控制。 */
class CjMacroOutputRetentionSettingsTest : CangJieLightCodeInsightFixtureTestCase() {

    fun testMacroFunctionDebugActionAndDapLauncherAreRegistered() {
        assertNotNull(ActionManager.getInstance().getAction("CangJie.DebugMacroFunction"))
        assertEquals(
            listOf("org.cangnova.cangjie.debugger.runconfig.DapMacroDebugSessionLauncher"),
            MacroDebugSessionLauncher.EP_NAME.extensionList.map { it.javaClass.name },
        )
    }

    fun testMacroDiagnosticsCopyActionIsRegistered() {
        val action = assertNotNull(ActionManager.getInstance().getAction("CangJie.CopyMacroExpansionDiagnostics"))
        val dataContext = SimpleDataContext.builder()
            .add(CommonDataKeys.PROJECT, project)
            .build()
        action.actionPerformed(AnActionEvent.createFromDataContext(ActionPlaces.UNKNOWN, Presentation(), dataContext))

        val copiedReport = CopyPasteManager.getInstance().getContents<String>(DataFlavor.stringFlavor)
        assertNotNull(copiedReport)
        assertTrue(copiedReport.contains("Macro expansion diagnostics"))
    }

    fun testMacroDebugBuildActionTogglesOnlyPackageCompileOption() {
        val file = myFixture.configureByText(
            "cjpm.toml",
            """
            [package]
            name = "demo"
            compile-option = "-g -O1" # retain this comment
            """.trimIndent(),
        )
        val action = assertNotNull(ActionManager.getInstance().getAction("CangJie.ToggleMacroDebugBuildOption"))
        val dataContext = SimpleDataContext.builder()
            .add(CommonDataKeys.PROJECT, project)
            .add(CommonDataKeys.PSI_FILE, file)
            .build()
        val event = AnActionEvent.createFromDataContext(ActionPlaces.UNKNOWN, Presentation(), dataContext)

        action.update(event)
        assertTrue(event.presentation.isVisible)
        assertTrue(event.presentation.text.contains("Enable"))
        action.actionPerformed(event)

        assertTrue(file.text.contains("compile-option = \"-g -O1 --debug-macro\" # retain this comment"))
        action.update(event)
        assertTrue(event.presentation.text.contains("Disable"))
        action.actionPerformed(event)
        assertTrue(file.text.contains("compile-option = \"-g -O1\" # retain this comment"))
    }

    fun testMacroDebugRunConfigurationPersistsAndConfiguresItsBuild() {
        val factory = CangJieProgramRunConfigurationType.instance.factory
        val configuration = CangJieProgramRunConfiguration(project, factory, "Macro debug")
        configuration.macroDebugOverride = true

        val serialized = Element("configuration")
        configuration.writeExternal(serialized)
        val restored = CangJieProgramRunConfiguration(project, factory, "Restored")
        restored.readExternal(serialized)

        assertEquals(true, restored.macroDebugOverride)
        val buildConfiguration = assertNotNull(CangJieBuildManager.getBuildConfiguration(restored))
        assertEquals(true, buildConfiguration.macroDebugOverride)
    }

    fun testMacroDebugRunConfigurationUpdatesManifestAndMacrocallIsCangJieSource() {
        val file = myFixture.configureByText(
            "cjpm.toml",
            """
            [package]
            name = "demo"
            compile-option = "-g -O1" # keep this comment
            """.trimIndent(),
        )

        CjpmMacroDebugOption.apply(project, file.virtualFile, enabled = true)
        assertTrue(file.text.contains("compile-option = \"-g -O1 --debug-macro\" # keep this comment"))
        CjpmMacroDebugOption.apply(project, file.virtualFile, enabled = false)
        assertTrue(file.text.contains("compile-option = \"-g -O1\" # keep this comment"))
        assertEquals(CangJieFileType.INSTANCE, FileTypeManager.getInstance().getFileTypeByExtension("macrocall"))
    }

    fun testMacroDebugPositionAndEditorCaretsFollowEachOther() {
        val sourceFile = myFixture.addFileToProject(
            "demo.cj",
            "first\nsecond\nthird\nfourth\nfifth\nsixth",
        )
        val expansionFile = myFixture.addFileToProject(
            "demo.cj.macrocall",
            """
            /* ===== Emitted by MacroCall @Build in demo.cj:2:3 ===== */
            /* 2.3 */  first
            /* 4.1 */  second
            /* ===== End of the Emit ===== */
            """.trimIndent(),
        )
        val synchronizer = assertNotNull(project.getService(MacroDebugPositionSynchronizer::class.java))

        ApplicationManager.getApplication().invokeAndWait(
            {
                synchronizer.updateFromDebugPosition(XSourcePositionImpl.create(expansionFile.virtualFile, 1))
            },
            ModalityState.any(),
        )

        val fileEditorManager = FileEditorManager.getInstance(project)
        val sourceEditor = assertNotNull(
            fileEditorManager.getEditors(sourceFile.virtualFile).filterIsInstance<TextEditor>().firstOrNull(),
        ).editor
        val expansionEditor = assertNotNull(
            fileEditorManager.getEditors(expansionFile.virtualFile).filterIsInstance<TextEditor>().firstOrNull(),
        ).editor

        assertEquals(LogicalPosition(1, 2), sourceEditor.caretModel.logicalPosition)

        sourceEditor.caretModel.moveToLogicalPosition(LogicalPosition(4, 0))
        assertEquals(LogicalPosition(2, 11), expansionEditor.caretModel.logicalPosition)

        expansionEditor.caretModel.moveToLogicalPosition(LogicalPosition(1, 4))
        assertEquals(LogicalPosition(1, 2), sourceEditor.caretModel.logicalPosition)
    }

    @ProjectDescriptorKind(CANGJIE_WITH_STDLIB)
    fun testOutputRetentionAndRecursiveExpansionSettingsAreIndependent() {
        val settings = MacroExpansionSettings.getInstance(project)
        val previousState = settings.state
        val visibleSetting = Registry.get("cangjie.macro.expansion.file.visible")
        val previousVisibility = visibleSetting.asBoolean()
        val recursiveSetting = Registry.get("cangjie.macro.expansion.recursive")
        val previousRecursive = recursiveSetting.asBoolean()

        try {
            settings.loadState(MacroExpansionSettings.State())
            assertFalse(settings.keepCompilerMacroCallFiles)

            settings.keepCompilerMacroCallFiles = true
            assertTrue(settings.state.keepCompilerMacroCallFiles)

            visibleSetting.setValue(true)
            assertTrue(org.cangnova.cangjie.macro.file.CjMacroCallFile.isUserVisible())
            assertTrue(settings.keepCompilerMacroCallFiles)

            visibleSetting.setValue(false)
            assertFalse(org.cangnova.cangjie.macro.file.CjMacroCallFile.isUserVisible())
            assertTrue(settings.keepCompilerMacroCallFiles)

            recursiveSetting.setValue(false)
            assertFalse(MacroExpansionOptions.DEFAULT.recursive)
            recursiveSetting.setValue(true)
            assertTrue(MacroExpansionOptions.DEFAULT.recursive)
        } finally {
            settings.loadState(previousState)
            visibleSetting.setValue(previousVisibility)
            recursiveSetting.setValue(previousRecursive)
        }
    }
}
