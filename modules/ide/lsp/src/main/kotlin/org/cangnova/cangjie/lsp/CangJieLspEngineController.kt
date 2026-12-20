package org.cangnova.cangjie.lsp

import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.project.Project
import com.intellij.platform.lsp.api.LspClientManager
import org.cangnova.cangjie.ide.base.settings.CangJieSemanticEngine
import org.cangnova.cangjie.ide.base.settings.CangJieSemanticEngineListener

/**
 * 将项目引擎切换同步到 IntelliJ 原生 LSP 客户端生命周期。
 * LSP 启动错误由服务端描述符报告，选择本身始终保留为 LSP。
 */
@Service(Service.Level.PROJECT)
class CangJieLspEngineController(private val project: Project) : Disposable {

    internal fun onEngineChanged(changedProject: Project, current: CangJieSemanticEngine) {
        if (changedProject !== project || project.isDisposed) return

        val manager = LspClientManager.getInstance(project)
        when (current) {
            CangJieSemanticEngine.CFIR ->
                manager.stopClients(CangJieLspIntegrationProvider::class.java)

            CangJieSemanticEngine.LSP ->
                manager.startClientsIfNeeded(CangJieLspIntegrationProvider::class.java)
        }
    }

    override fun dispose() = Unit

    companion object {
        fun getInstance(project: Project): CangJieLspEngineController =
            project.getService(CangJieLspEngineController::class.java)
    }
}

/**
 * 声明式监听语义引擎切换事件，确保在 [CangJieLspEngineController] 尚未懒初始化时也能及时启停 LSP 客户端。
 */
internal class CangJieLspEngineListener(private val project: Project) : CangJieSemanticEngineListener {
    override fun engineChanged(
        project: Project,
        previous: CangJieSemanticEngine,
        current: CangJieSemanticEngine,
    ) {
        if (project !== this.project || this.project.isDisposed) return
        CangJieLspEngineController.getInstance(this.project).onEngineChanged(project, current)
    }
}
