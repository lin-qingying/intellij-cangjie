package org.cangnova.cangjie.test.ui.hooks

/** Java 专属的显式诊断仅由可选描述符注册，不参与通用失败采集。 */
class JavaDocumentationInvocationHook : UiTestHook {
    override val id: String = "capture-java-documentation-invocation"
    private val store = UiTestDiagnosticStore()
    override fun invoke(payload: String): String {
        require(payload.isEmpty())
        val (project, editor) = UiTestEditorStateProbe.read { project, editor -> project to editor }
        val snapshot = UiDocumentationInvocationDiagnostics.capture(project, editor)
        snapshot.rethrowFailures()
        return store.publish(snapshot)
    }
}
