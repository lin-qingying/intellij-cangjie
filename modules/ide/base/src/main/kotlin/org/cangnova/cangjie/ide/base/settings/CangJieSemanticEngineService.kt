package org.cangnova.cangjie.ide.base.settings

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.RoamingType
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.project.Project
import com.intellij.util.messages.Topic

/** IDE 中可选择的仓颉语义引擎。 */
enum class CangJieSemanticEngine {
    CFIR,
    LSP,
}

/**
 * 保存单个项目的语义引擎选择，并向该项目的客户端集成发布切换事件。
 * 选择存入 workspace.xml，避免不同项目之间共享引擎状态。
 */
@State(
    name = "CangJieSemanticEngineSettings",
    storages = [Storage(StoragePathMacros.WORKSPACE_FILE, roamingType = RoamingType.DISABLED)],
)
@Service(Service.Level.PROJECT)
class CangJieSemanticEngineService(private val project: Project) :
    PersistentStateComponent<CangJieSemanticEngineService.State> {

    private var selectedEngine: CangJieSemanticEngine = CangJieSemanticEngine.CFIR

    val engine: CangJieSemanticEngine
        get() = selectedEngine

    fun select(engine: CangJieSemanticEngine) {
        val previous = selectedEngine
        if (previous == engine) return

        selectedEngine = engine
        project.messageBus.syncPublisher(CangJieSemanticEngineListener.TOPIC)
            .engineChanged(project, previous, engine)
    }

    override fun getState(): State = State(selectedEngine)

    override fun loadState(state: State) {
        select(state.engine)
    }

    data class State(var engine: CangJieSemanticEngine = CangJieSemanticEngine.CFIR)

    companion object {
        fun getInstance(project: Project): CangJieSemanticEngineService =
            project.getService(CangJieSemanticEngineService::class.java)
    }
}

/** 项目级语义引擎切换通知，供 LSP 客户端与 IDE 分析入口协调使用。 */
fun interface CangJieSemanticEngineListener {
    fun engineChanged(project: Project, previous: CangJieSemanticEngine, current: CangJieSemanticEngine)

    companion object {
        @JvmField
        val TOPIC: Topic<CangJieSemanticEngineListener> =
            Topic.create("CangJie semantic engine changed", CangJieSemanticEngineListener::class.java)
    }
}
