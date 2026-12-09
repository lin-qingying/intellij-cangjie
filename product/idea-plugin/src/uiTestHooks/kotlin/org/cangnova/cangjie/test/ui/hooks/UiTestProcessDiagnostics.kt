package org.cangnova.cangjie.test.ui.hooks

import com.intellij.openapi.application.PathManager
import org.cangnova.cangjie.test.ui.common.DesktopDiagnosticSnapshot

/** 保存 Driver 当前进程的只读身份及独立诊断传输状态。 */
internal class UiTestProcessDiagnostics {
    private val store = UiTestDiagnosticStore()
    private var origin: UiTestProjectReadEvidence.Origin? = null
    fun captureIdentity(): String {
        val snapshot = snapshot("driver-ide:identity")
        origin = UiTestProjectReadEvidence.Origin.from(snapshot)
        return store.publish(snapshot)
    }
    fun captureScreenshot(): Array<String> {
        val snapshot = snapshot("driver-ide:screenshot")
        val bytes = snapshot.captureScreen()
        return arrayOf(store.publish(snapshot), java.util.Base64.getEncoder().encodeToString(bytes))
    }
    fun projectReadOrigin(): UiTestProjectReadEvidence.Origin =
        checkNotNull(origin).also { it.requireCurrentProcess() }
    fun projectReadDiagnostics(requestId: String): Array<String> =
        UiTestProjectReadEvidence.takeCompleted(requestId).map(store::publish).toTypedArray()
    fun rethrowFailure(id: String) = store.rethrowFailure(id)
    private fun snapshot(source: String): DesktopDiagnosticSnapshot = DesktopDiagnosticSnapshot(source).also {
        it.captureProcess()
        it.observe("ide.home") { PathManager.getHomePath() }
        it.observe("ide.config") { PathManager.getConfigPath() }
        it.observe("ide.system") { PathManager.getSystemPath() }
        it.observe("ide.log") { PathManager.getLogPath() }
        UiTestNativeDesktopQueries.capture(it, "caller.native")
        UiTestNativeSessionQueries.capture(it, "caller.session")
    }
}
