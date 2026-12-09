package org.cangnova.cangjie.test.ui.hooks

import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.DumbService

/** Driver RPC 门面：只编排测试准备、公开只读探针和显式诊断，不执行 UI 输入。 */
class UiTestHookService {
    private val diagnostics = UiTestProcessDiagnostics()
    fun captureProcessDesktopDiagnostics(): String = diagnostics.captureIdentity()
    fun captureDesktopScreenshot(): Array<String> = diagnostics.captureScreenshot()
    fun rethrowDiagnosticFailure(id: String) = diagnostics.rethrowFailure(id)
    fun registeredIds(): Array<String> = HOOKS.extensionList.map(UiTestHook::id).toTypedArray()
    fun invoke(id: String, payload: String): String = invokeWithProjectReadDiagnostics(id, payload, java.util.UUID.randomUUID().toString())
    fun invokeWithProjectReadDiagnostics(id: String, payload: String, requestId: String): String =
        UiTestProjectReadEvidence.withRequest(requestId, diagnostics.projectReadOrigin()) {
            HOOKS.extensionList.single { it.id == id }.invoke(payload)
        }
    fun projectReadDiagnostics(requestId: String): Array<String> = diagnostics.projectReadDiagnostics(requestId)
    fun selectedEditorState(): Array<String>? = UiTestEditorStateProbe.state()
    fun isCodeAnalysisRunning(): Boolean = UiTestEditorStateProbe.isCodeAnalysisRunning()
    fun isProjectSmart(): Boolean = !DumbService.isDumb(UiTestEditorStateProbe.project())
    fun macroSemanticAnalysisState(): Array<String> = UiTestEditorStateProbe.macroState()
    fun macroExpansionRequestHistory(): Array<String> = MacroAnalysisProbe.requestHistory(UiTestEditorStateProbe.project())
    fun setQuickDocumentationOnMouseOver(enabled: Boolean): Boolean = UiTestEnvironmentSettings.setQuickDocumentation(enabled)
    fun isQuickDocumentationOnMouseOverEnabled(): Boolean = UiTestEnvironmentSettings.quickDocumentation()
    fun documentationInvocationDiagnosticsWithProjectRead(requestId: String): String =
        invokeWithProjectReadDiagnostics("capture-java-documentation-invocation", "", requestId)

    private companion object {
        val HOOKS: ExtensionPointName<UiTestHook> = ExtensionPointName.create("org.cangnova.cangjie.test.ui.hooks")
    }
}
