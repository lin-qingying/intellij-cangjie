package org.cangnova.cangjie.macro.analysis

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.util.concurrency.AppExecutorUtil
import org.cangnova.cangjie.analysis.api.projectStructure.CaModule
import org.cangnova.cangjie.analysis.low.level.api.cfir.sessions.LLCfirSession
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Future

/**
 * 宏语义快照构造的调度服务。
 *
 * 对齐 Kotlin LL FIR 的会话/缓存约定：
 * - 会话配置器（[LLCfirSessionConfigurator]）只负责提交请求，不直接做模块级构建；
 * - 同一模块的整模块构建串行执行，避免多个会话同时重建同一模块造成 PSI 锁竞争与内存峰值；
 * - 同一会话只允许一个在途构造，重复提交直接忽略。
 *
 * 注意：`PreMacroRawBuildResult` 与 `MacroConstructionResult` 都绑定到创建它们的 session
 * （`publishMacroSemanticSnapshot` 会校验 `pre.session === this`），因此目前无法跨会话复用构建结果。
 * 跨会话复用时需要先把快照存储提升到模块级，这属于后续独立改动。
 */
@Service(Service.Level.PROJECT)
internal class LLCfirMacroSnapshotService(private val project: Project) {
    /**
     * 每个模块一把锁，保证整模块构建串行。
     *
     * 会话对象只用于标识"同一会话不重复提交"，不参与锁粒度。
     */
    private val moduleLocks = ConcurrentHashMap<CaModule, Any>()

    /**
     * 正在构造中的会话集合。
     */
    private val inFlightSessions: MutableSet<LLCfirSession> =
        Collections.newSetFromMap(ConcurrentHashMap())

    /**
     * 各模块最近一次成功发布快照时的输入 revision。
     *
     * 快照存储按模块共享，新 session 命中该 revision 时可以直接复用、跳过整模块构建。
     */
    private val publishedRevisions = ConcurrentHashMap<CaModule, MacroSemanticSnapshotInputRevision>()

    /**
     * 各模块最近一次构造失败时的输入 revision。
     *
     * 失败通常是确定性的（源码里存在无法转换的 token 等）；同一 revision 反复重试只会重复
     * 整模块构建。输入变化后 revision 不同，会自然重新尝试。
     */
    private val failedRevisions = ConcurrentHashMap<CaModule, MacroSemanticSnapshotInputRevision>()

    /**
     * 判断 [module] 当前已发布快照是否仍匹配 [revision]。
     */
    fun isSnapshotUpToDate(module: CaModule, revision: MacroSemanticSnapshotInputRevision): Boolean =
        publishedRevisions[module] == revision

    /**
     * 判断 [module] 是否已在 [revision] 上构造失败。
     */
    fun isSnapshotFailed(module: CaModule, revision: MacroSemanticSnapshotInputRevision): Boolean =
        failedRevisions[module] == revision

    /**
     * 记录 [module] 在 [revision] 上构造失败，避免同一输入反复重试。
     */
    fun markSnapshotFailed(module: CaModule, revision: MacroSemanticSnapshotInputRevision) {
        failedRevisions[module] = revision
    }

    /**
     * 记录 [module] 已完成一次成功发布。
     */
    fun markSnapshotPublished(module: CaModule, revision: MacroSemanticSnapshotInputRevision) {
        publishedRevisions[module] = revision
        failedRevisions.remove(module)
    }

    /**
     * 丢弃 [module] 的发布/失败记录（快照被失效或模块被移除时调用）。
     */
    fun forgetSnapshot(module: CaModule) {
        publishedRevisions.remove(module)
        failedRevisions.remove(module)
    }

    /**
     * 提交一次宏快照构造；同一会话重复提交返回 `null`。
     *
     * 任务在线程池中等待模块锁，拿到锁后再检查会话与线程状态，避免为已失效会话做无意义构建。
     */
    fun submit(
        module: CaModule,
        session: LLCfirSession,
        task: () -> Unit,
    ): Future<*>? {
        if (!inFlightSessions.add(session)) {
            return null
        }

        return try {
            AppExecutorUtil.getAppExecutorService().submit {
                try {
                    val lock = moduleLocks.computeIfAbsent(module) { Any() }
                    synchronized(lock) {
                        if (session.isValid && !session.project.isDisposed && !Thread.currentThread().isInterrupted) {
                            task()
                        }
                    }
                } finally {
                    inFlightSessions.remove(session)
                }
            }
        } catch (throwable: Throwable) {
            inFlightSessions.remove(session)
            throw throwable
        }
    }

    companion object {
        fun getInstance(project: Project): LLCfirMacroSnapshotService = project.service()
    }
}
