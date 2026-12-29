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

package org.cangnova.cangjie.macro.analysis

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileEditor
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import com.intellij.util.messages.MessageBusConnection
import org.cangnova.cangjie.analysis.api.CaPlatformInterface
import org.cangnova.cangjie.analysis.api.projectStructure.CaModuleProvider
import org.cangnova.cangjie.analysis.api.projectStructure.CaSourceModule
import org.cangnova.cangjie.analysis.low.level.api.cfir.LLCfirInternals
import org.cangnova.cangjie.analysis.low.level.api.cfir.sessions.LLCfirResolvableModuleSession
import org.cangnova.cangjie.analysis.low.level.api.cfir.sessions.LLCfirSessionCache
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.analysis.api.components.CaDiagnosticCompleteness
import org.cangnova.cangjie.cfir.resolve.providers.macro.CfirMacroSemanticState
import org.cangnova.cangjie.cfir.resolve.providers.macro.macroSemanticAvailabilityOrNull
import org.jetbrains.annotations.ApiStatus
import java.util.WeakHashMap
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture

/**
 * 合并宏语义快照发布引起的模块级高亮失效请求。
 *
 * 快照在写访问屏障内原子发布；发布完成后，本服务把受影响的物理仓颉文件交给 IntelliJ daemon 重分析，
 * 并合并同一事件队列周期内来自同一 LL-CFIR session 的重复请求。daemon 终止事件会触发重新检查，
 * 只有在没有活动 pass 时才把失效请求交给高亮分析器。
 */
@ApiStatus.Internal
@Service(Service.Level.PROJECT)
class MacroSemanticHighlightingRefreshService(private val project: Project) : Disposable, MacroSemanticAnalysisStatusProvider {
    private class CompletionState {
        val future = CompletableFuture<Unit>()
        var acceptsRefreshes = true
    }

    private data class RefreshRequest(
        val session: LLCfirResolvableModuleSession,
        val files: MutableSet<VirtualFile>,
        val completion: CompletionState,
    )

    private val lock = Any()
    private val pendingRequests = LinkedHashMap<LLCfirResolvableModuleSession, RefreshRequest>()
    private val completionBySession = WeakHashMap<LLCfirResolvableModuleSession, CompletionState>()
    private val refreshPendingSessions = HashSet<LLCfirResolvableModuleSession>()
    private val disposedCompletion = CompletableFuture<Unit>().also {
        it.completeExceptionally(CancellationException("The project was disposed."))
    }
    private val invalidSessionCompletion = CompletableFuture<Unit>().also {
        it.completeExceptionally(CancellationException("The macro source session is no longer valid."))
    }
    private var drainPosted = false
    private var daemonRunning = false
    private var waitingForDaemonFinish = false
    private var daemonEventConnection: MessageBusConnection? = null
    private var disposed = false

    init {
        if (!project.isDisposed) {
            val connection = project.messageBus.connect(this)
            connection.subscribe(
                DaemonCodeAnalyzer.DAEMON_EVENT_TOPIC,
                object : DaemonCodeAnalyzer.DaemonListener {
                    override fun daemonStarting(fileEditors: Collection<out FileEditor>) {
                        synchronized(lock) {
                            if (!disposed && !project.isDisposed) {
                                daemonRunning = true
                            }
                        }
                    }

                    override fun daemonFinished() = onDaemonIdle()

                    override fun daemonFinished(fileEditors: Collection<out FileEditor>) = onDaemonIdle()

                    override fun daemonCanceled(reason: String, fileEditors: Collection<out FileEditor>) = onDaemonIdle()
                },
            )
            daemonEventConnection = connection
        }
    }

    /**
     * 查询指定仓颉源文件所属模块的宏语义快照发布与高亮刷新状态。
     */
    @OptIn(CaPlatformInterface::class, LLCfirInternals::class)
    override fun queryFileStatus(file: CjFile): MacroSemanticAnalysisStatus {
        return ReadAction.compute<MacroSemanticAnalysisStatus, RuntimeException> {
            val module = CaModuleProvider.getModule(project, file, useSiteModule = null) as? CaSourceModule
                ?: error("No CangJie source module owns the selected editor file: ${file.virtualFile?.path}")
            val session = LLCfirSessionCache.getInstance(project).getSession(module) as? LLCfirResolvableModuleSession
                ?: error("The selected CangJie source module has no resolvable LL-CFIR session")
            val completion = refreshCompletion(session)
            val availability = session.macroSemanticAvailabilityOrNull?.current()
            MacroSemanticAnalysisStatus(
                snapshotPublished = session.macroSemanticSnapshot != null,
                refreshCompleted = completion.isDone,
                refreshFailed = completion.isCompletedExceptionally,
                semanticCompleteness = when (availability?.state) {
                    null, CfirMacroSemanticState.READY, CfirMacroSemanticState.NOT_REQUIRED -> CaDiagnosticCompleteness.COMPLETE
                    CfirMacroSemanticState.PENDING -> CaDiagnosticCompleteness.MACRO_PENDING
                    CfirMacroSemanticState.NEEDS_BUILD -> CaDiagnosticCompleteness.MACRO_NEEDS_BUILD
                    CfirMacroSemanticState.FAILED -> CaDiagnosticCompleteness.MACRO_FAILED
                },
                dependencyToken = availability?.token,
            )
        }
    }

    /**
     * 返回 session 宏快照引起的高亮失效屏障。
     *
     * 测试可在触发快照构造后取得该 future，并等待刷新请求交给 daemon；future 完成不表示后续高亮 pass 已结束。
     */
    fun refreshCompletion(session: LLCfirResolvableModuleSession): CompletableFuture<Unit> = synchronized(lock) {
        if (disposed || project.isDisposed) disposedCompletion
        else if (!session.isValid) invalidSessionCompletion
        else completionBySession.getOrPut(session) { CompletionState() }.future
    }

    /**
     * 标记宏快照构造任务已经结束。
     *
     * 若本次构造没有发布快照，就没有后续高亮失效请求，等待者可以直接越过刷新屏障；
     * 已经排队的刷新仍由 daemon 协调流程完成。
     */
    fun finishConstruction(session: LLCfirResolvableModuleSession) {
        val completion = synchronized(lock) {
            if (disposed || project.isDisposed) return
            if (session in refreshPendingSessions) return
            completionBySession.getOrPut(session) { CompletionState() }.also {
                it.acceptsRefreshes = false
            }
        }
        if (!session.isValid) {
            completion.future.completeExceptionally(CancellationException("The macro source session is no longer valid."))
        } else {
            completion.future.complete(Unit)
        }
    }

    /** 合并受快照影响的源码文件，并在快照发布写访问结束后请求重新分析。 */
    fun scheduleRefresh(session: LLCfirResolvableModuleSession, files: Collection<VirtualFile>) {
        var completionToComplete: CompletionState? = null
        var completionFailure: Throwable? = null
        var completeSuccessfully = false
        var postDrain = false
        val validFiles = files.filter(VirtualFile::isValid)
        synchronized(lock) {
            if (disposed || project.isDisposed) return
            if (!session.isValid) {
                val sessionCompletion = completionForNewWork(session)
                completionToComplete = sessionCompletion
                completionFailure = CancellationException("The macro source session is no longer valid.")
                sessionCompletion.acceptsRefreshes = false
            } else if (validFiles.isEmpty()) {
                if (session in refreshPendingSessions || session in pendingRequests) return@synchronized
                completionToComplete = completionForNewWork(session).also {
                    it.acceptsRefreshes = false
                }
                completeSuccessfully = true
            } else {
                val sessionCompletion = completionForNewWork(session)
                val request = pendingRequests.getOrPut(session) {
                    RefreshRequest(session, linkedSetOf(), sessionCompletion)
                }
                request.files += validFiles
                refreshPendingSessions += session
                if (!drainPosted) {
                    drainPosted = true
                    postDrain = true
                }
            }
        }

        completionFailure?.let { completionToComplete?.future?.completeExceptionally(it) }
        if (completeSuccessfully) completionToComplete?.future?.complete(Unit)
        if (!postDrain) return

        // snapshot publication has already crossed its write-action barrier; defer invalidation out of that action.
        ApplicationManager.getApplication().invokeLater(
            { drainOnEdt() },
            ModalityState.defaultModalityState(),
        )
    }

    /** 获取仍接受本轮调度的屏障；已封口的构造/刷新必须开启新一代。 */
    private fun completionForNewWork(session: LLCfirResolvableModuleSession): CompletionState =
        completionBySession[session]
            ?.takeIf(CompletionState::acceptsRefreshes)
            ?: CompletionState().also { completionBySession[session] = it }

    private fun drainOnEdt() {
        if (project.isDisposed || synchronized(lock) { disposed }) return
        val daemonCodeAnalyzer = DaemonCodeAnalyzer.getInstance(project)
        val requests = synchronized(lock) {
            if (disposed || project.isDisposed) return
            if (daemonRunning) {
                waitingForDaemonFinish = true
                return
            }
            drainPosted = false
            pendingRequests.values.toList().also { pendingRequests.clear() }
        }

        val invalidRequests = requests.filterNot { it.session.isValid }
        invalidRequests.forEach { request ->
            completeRefresh(
                request,
                CancellationException("The macro source session became invalid before highlighting refresh."),
            )
        }

        val validRequests = requests - invalidRequests.toSet()
        if (validRequests.isEmpty()) return
        try {
            val filesToRestart = validRequests.asSequence()
                .flatMap { it.files.asSequence() }
                .distinct()
                .filter(VirtualFile::isValid)
                .mapNotNull { virtualFile ->
                    ReadAction.compute<CjFile?, RuntimeException> {
                        PsiManager.getInstance(project).findFile(virtualFile) as? CjFile
                    }
                }
                .filter(CjFile::isValid)
                .toList()

            if (synchronized(lock) { daemonRunning }) {
                requeue(validRequests)
                synchronized(lock) {
                    if (!disposed && !project.isDisposed && daemonRunning) {
                        waitingForDaemonFinish = true
                        return
                    }
                }
                ApplicationManager.getApplication().invokeLater(
                    { drainOnEdt() },
                    ModalityState.defaultModalityState(),
                )
                return
            }

            if (!project.isDisposed) {
                filesToRestart.forEach { file ->
                    daemonCodeAnalyzer.restart(file, MACRO_SEMANTIC_SNAPSHOT_PUBLISHED)
                }
            }
            validRequests.forEach { completeRefresh(it) }
        } catch (failure: Throwable) {
            validRequests.forEach { completeRefresh(it, failure) }
            throw failure
        }
    }

    /** 完成这一轮刷新；并发到达的新请求仍属于同一等待屏障。 */
    private fun completeRefresh(request: RefreshRequest, failure: Throwable? = null) {
        val completion = synchronized(lock) {
            if (request.session in pendingRequests) {
                null
            } else {
                refreshPendingSessions.remove(request.session)
                if (completionBySession[request.session] === request.completion) {
                    request.completion.acceptsRefreshes = false
                }
                request.completion
            }
        }
        if (completion == null) return
        if (failure == null) completion.future.complete(Unit)
        else completion.future.completeExceptionally(failure)
    }

    /** 收到 daemon 终止/取消事件后解除等待并继续排空挂起的刷新请求。 */
    private fun onDaemonIdle() {
        val shouldDrain = synchronized(lock) {
            daemonRunning = false
            val wasWaiting = waitingForDaemonFinish
            waitingForDaemonFinish = false
            !disposed && !project.isDisposed && wasWaiting && drainPosted && pendingRequests.isNotEmpty()
        }
        if (shouldDrain) {
            ApplicationManager.getApplication().invokeLater(
                { drainOnEdt() },
                ModalityState.defaultModalityState(),
            )
        }
    }

    /** 在再次调度前保留完整请求和原 completion 屏障，合并时链式传递完成状态避免等待方永久挂起。 */
    private fun requeue(requests: List<RefreshRequest>) {
        val chainedCompletions = mutableListOf<Pair<CompletionState, CompletionState>>()
        synchronized(lock) {
            if (disposed || project.isDisposed) return
            requests.forEach { request ->
                val existing = pendingRequests[request.session]
                if (existing == null) {
                    pendingRequests[request.session] = request
                } else {
                    existing.files += request.files
                    if (existing.completion !== request.completion) {
                        chainedCompletions += existing.completion to request.completion
                    }
                }
            }
            if (pendingRequests.isNotEmpty()) drainPosted = true
        }
        chainedCompletions.forEach { (primary, merged) ->
            primary.future.whenComplete { _, failure ->
                if (failure == null) {
                    merged.future.complete(Unit)
                } else {
                    merged.future.completeExceptionally(failure)
                }
            }
        }
    }

    override fun dispose() {
        val (completions, daemonConnection) = synchronized(lock) {
            disposed = true
            val completions = pendingRequests.values.map { it.completion.future }.also { pendingRequests.clear() }
                .plus(completionBySession.values.map(CompletionState::future))
                .distinct()
            completionBySession.clear()
            refreshPendingSessions.clear()
            daemonRunning = false
            waitingForDaemonFinish = false
            completions to daemonEventConnection.also { daemonEventConnection = null }
        }
        daemonConnection?.disconnect()
        completions.forEach { completion ->
            completion.completeExceptionally(CancellationException("The project was disposed."))
        }
    }

    companion object {
        private const val MACRO_SEMANTIC_SNAPSHOT_PUBLISHED = "CangJie macro semantic snapshot published"

        fun getInstance(project: Project): MacroSemanticHighlightingRefreshService = project.service()
    }
}
