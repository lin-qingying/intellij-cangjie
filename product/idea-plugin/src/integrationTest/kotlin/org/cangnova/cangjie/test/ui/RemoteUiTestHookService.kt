package org.cangnova.cangjie.test.ui

import com.intellij.driver.client.Remote

@Remote(
    value = "org.cangnova.cangjie.test.ui.hooks.UiTestHookService",
    plugin = "org.cangnova.cangjie.ui.test.hooks",
)
internal interface RemoteUiTestHookService {
    fun invoke(id: String, payload: String): String
    fun invokeWithProjectReadDiagnostics(id: String, payload: String, requestId: String): String
    fun projectReadDiagnostics(requestId: String): Array<String>
    fun registeredIds(): Array<String>
    fun captureProcessDesktopDiagnostics(): String
    fun captureDesktopScreenshot(): Array<String>
    fun rethrowDiagnosticFailure(id: String)
    fun macroExpansionRequestHistory(): Array<String>
    fun selectedEditorState(): Array<String>?
    fun documentationInvocationDiagnosticsWithProjectRead(requestId: String): String
    fun setQuickDocumentationOnMouseOver(enabled: Boolean): Boolean
    fun isQuickDocumentationOnMouseOverEnabled(): Boolean
    fun isCodeAnalysisRunning(): Boolean
    fun isProjectSmart(): Boolean
    fun macroSemanticAnalysisState(): Array<String>
}

@Remote("com.intellij.openapi.project.ProjectManager")
internal interface RemoteProjectManager {
    fun getOpenProjects(): Array<RemoteProject>
}

@Remote("com.intellij.openapi.project.Project")
internal interface RemoteProject {
    fun getBasePath(): String?
}
