package org.cangnova.cangjie.ide.toolwindow.cfirtrace

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import com.intellij.util.concurrency.AppExecutorUtil
import org.cangnova.cangjie.analysis.api.CaPlatformInterface
import org.cangnova.cangjie.analysis.api.platform.projectStructure.CangJieProjectStructureProvider
import org.cangnova.cangjie.analysis.low.level.api.cfir.LLCfirInternals
import org.cangnova.cangjie.analysis.low.level.api.cfir.api.DiagnosticCheckerFilter
import org.cangnova.cangjie.analysis.low.level.api.cfir.api.LLResolutionFacade
import org.cangnova.cangjie.analysis.low.level.api.cfir.api.collectDiagnosticsForFile
import org.cangnova.cangjie.analysis.low.level.api.cfir.api.getOrBuildCfirFile
import org.cangnova.cangjie.analysis.low.level.api.cfir.api.getResolutionFacade
import org.cangnova.cangjie.cfir.CfirElement
import org.cangnova.cangjie.cfir.declarations.CfirResolvePhase
import org.cangnova.cangjie.cfir.declarations.resolvePhaseOrNull
import org.cangnova.cangjie.cfir.diagnostics.CjDiagnostic
import org.cangnova.cangjie.cfir.diagnostics.CjPsiDiagnostic
import org.cangnova.cangjie.cfir.symbols.lazyResolveToPhase
import org.cangnova.cangjie.psi.CjFile
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.SwingUtilities

/**
 * IDE 工具侧的显式采集服务。它只在用户点击“分析当前文件”后运行，不向 CFIR/Analysis 常规请求注册钩子。
 */
@OptIn(CaPlatformInterface::class, LLCfirInternals::class)
internal class CfirTraceCaptureService(private val project: Project) : Disposable {
    private val capturing = AtomicBoolean()
    private val disposed = AtomicBoolean()

    @Volatile
    var lastArtifactPath: String? = null
        private set

    @Volatile
    var lastFailure: String? = null
        private set

    val isCapturing: Boolean
        get() = capturing.get()

    fun capture(virtualFile: VirtualFile, onFinished: (Result<Path>) -> Unit): Boolean {
        if (disposed.get() || !capturing.compareAndSet(false, true)) return false
        lastFailure = null
        AppExecutorUtil.getAppExecutorService().execute {
            val result = try {
                val artifact = ReadAction.compute<CfirTraceArtifact, RuntimeException> {
                    val file = PsiManager.getInstance(project).findFile(virtualFile) as? CjFile
                        ?: error("当前文件不是仓颉源文件。")
                    require(file.isValid) { "当前 CangJie 文件已失效。" }
                    captureInsideReadAction(file)
                }
                val path = defaultOutputPath(artifact.traceId)
                Result.success(CfirTraceJsonCodec.write(path, artifact))
            } catch (e: ProcessCanceledException) {
                Result.failure(e)
            } catch (e: CancellationException) {
                Result.failure(e)
            } catch (failure: Throwable) {
                Result.failure(failure)
            } finally {
                capturing.set(false)
            }
            result.exceptionOrNull()?.let { failure ->
                lastFailure = failure.message ?: failure.javaClass.simpleName
            }
            result.getOrNull()?.let { lastArtifactPath = it.toString() }
            if (!disposed.get() && !project.isDisposed) SwingUtilities.invokeLater {
                if (!disposed.get() && !project.isDisposed) onFinished(result)
            }
        }
        return true
    }

    override fun dispose() {
        disposed.set(true)
    }

    private fun captureInsideReadAction(file: CjFile): CfirTraceArtifact {
        val filePath = file.virtualFile?.path ?: file.name
        val textRange = file.textRange
        val target = CfirTraceTarget(
            stableId = "$filePath#CjFile@${textRange.startOffset}:${textRange.endOffset}",
            filePath = filePath,
            declarationKind = "CjFile",
            declarationName = file.name,
            startOffset = textRange.startOffset,
            endOffset = textRange.endOffset,
        )
        val run = CfirTraceRun(target)

        try {
            val module = CangJieProjectStructureProvider.getModule(project, file, useSiteModule = null)
            val resolutionFacade = module.getResolutionFacade(project)
            val (rawEventId, cfirFile) = run.measure(
                kind = CfirTraceEventKind.PIPELINE_STAGE,
                name = "RAW_CFIR",
                target = target,
                attributes = mapOf("source" to "PSI", "operation" to "getOrBuildCfirFile"),
            ) {
                file.getOrBuildCfirFile(resolutionFacade)
            }
            run.addSnapshot("RAW_CFIR", rawEventId, target, cfirFile)

            CfirResolvePhase.entries
                .filterNot(CfirResolvePhase::noProcessor)
                .forEach { phase ->
                    val beforePhase = cfirFile.resolvePhaseOrNull
                    val attributes = buildMap {
                        beforePhase?.let { put("resolvedBefore", it.name) }
                        put("alreadyResolved", (beforePhase != null && beforePhase.ordinal >= phase.ordinal).toString())
                    }
                    val (eventId, _) = run.measure(
                        kind = CfirTraceEventKind.RESOLVE_PHASE,
                        name = phase.name,
                        phase = phase.name,
                        target = target,
                        attributes = attributes,
                    ) {
                        cfirFile.lazyResolveToPhase(phase)
                        cfirFile.resolvePhaseOrNull
                    }
                    run.addSnapshot(phase.name, eventId, target, cfirFile)
                }

            collectDiagnostics(run, file, resolutionFacade, target)
        } catch (failure: ProcessCanceledException) {
            throw failure
        } catch (failure: CancellationException) {
            throw failure
        } catch (failure: Throwable) {
            run.failRoot(failure)
            return run.finish()
        }

        return run.finish()
    }

    private fun collectDiagnostics(
        run: CfirTraceRun,
        file: CjFile,
        resolutionFacade: LLResolutionFacade,
        target: CfirTraceTarget,
    ) {
        val checkerSets = listOf(
            "DEFAULT" to DiagnosticCheckerFilter.ONLY_DEFAULT_CHECKERS,
            "EXTRA" to DiagnosticCheckerFilter.ONLY_EXTRA_CHECKERS,
            "EXPERIMENTAL" to DiagnosticCheckerFilter.ONLY_EXPERIMENTAL_CHECKERS,
        )
        checkerSets.forEach { (name, filter) ->
            val (eventId, diagnostics) = run.measure(
                kind = CfirTraceEventKind.DIAGNOSTIC,
                name = "CHECKERS_$name",
                phase = name,
                target = target,
                action = { file.collectDiagnosticsForFile(resolutionFacade, filter).toList() },
            )
            diagnostics.forEachIndexed { index, diagnostic ->
                run.addDiagnostic(eventId, index, diagnostic, target)
            }
        }
    }

    private fun defaultOutputPath(traceId: String): Path {
        val basePath = project.basePath?.let { Path.of(it) }
            ?: Path.of(System.getProperty("java.io.tmpdir"), "cangjie-project-traces")
        return basePath.resolve("build").resolve("cfir-traces").resolve("$traceId.cjtrace")
    }

    private class CfirTraceRun(private val target: CfirTraceTarget) {
        data class MeasuredEvent<T>(val eventId: Long, val value: T)

        private val traceId = UUID.randomUUID().toString()
        private val startedAtEpochMillis = System.currentTimeMillis()
        private val rootStartedAtNanos = System.nanoTime()
        private val events = ArrayList<CfirTraceEvent>()
        private val snapshots = ArrayList<CfirTraceSnapshot>()
        private val diagnostics = ArrayList<CfirTraceDiagnostic>()
        private val dependencies = emptyList<CfirTraceDependency>()
        private val snapshotBuilder = CfirTraceSnapshotBuilder()
        private var nextEventId = 1L
        private var rootFailure: Throwable? = null

        fun <T> measure(
            kind: CfirTraceEventKind,
            name: String,
            phase: String? = null,
            target: CfirTraceTarget? = null,
            attributes: Map<String, String> = emptyMap(),
            action: () -> T,
        ): MeasuredEvent<T> {
            val eventId = ++nextEventId
            val sequence = eventId
            val startMillis = System.currentTimeMillis()
            val startNanos = System.nanoTime()
            try {
                val value = action()
                events += CfirTraceEvent(
                    id = eventId,
                    parentId = 1L,
                    sequence = sequence,
                    kind = kind,
                    name = name,
                    phase = phase,
                    target = target,
                    attributes = attributes,
                    startedAtEpochMillis = startMillis,
                    elapsedNanos = (System.nanoTime() - startNanos).coerceAtLeast(0),
                    outcome = CfirTraceOutcome.SUCCEEDED,
                )
                return MeasuredEvent(eventId, value)
            } catch (failure: Throwable) {
                events += CfirTraceEvent(
                    id = eventId,
                    parentId = 1L,
                    sequence = sequence,
                    kind = kind,
                    name = name,
                    phase = phase,
                    target = target,
                    attributes = attributes,
                    startedAtEpochMillis = startMillis,
                    elapsedNanos = (System.nanoTime() - startNanos).coerceAtLeast(0),
                    outcome = if (failure is CancellationException) CfirTraceOutcome.CANCELLED else CfirTraceOutcome.FAILED,
                    failureType = failure.javaClass.name,
                    failureMessage = failure.message,
                )
                throw failure
            }
        }

        fun addSnapshot(phase: String, eventId: Long, target: CfirTraceTarget, root: CfirElement) {
            snapshots += snapshotBuilder.build(traceId, snapshots.size + 1, eventId, phase, target, root)
        }

        fun addDiagnostic(eventId: Long, ordinal: Int, diagnostic: CjPsiDiagnostic, fallbackTarget: CfirTraceTarget) {
            val path = diagnostic.psiFile.virtualFile?.path ?: fallbackTarget.filePath
            val range = diagnostic.textRanges.firstOrNull()
            val name = diagnostic.factory.name
            val diagnosticTarget = CfirTraceTarget(
                stableId = "diagnostic:$path:$name:${range?.startOffset ?: -1}:${range?.endOffset ?: -1}",
                filePath = path,
                declarationKind = diagnostic.javaClass.simpleName,
                declarationName = name,
                startOffset = range?.startOffset,
                endOffset = range?.endOffset,
            )
            val message = (diagnostic as? CjDiagnostic)?.let { coreDiagnostic ->
                runCatching(coreDiagnostic::renderMessage).getOrDefault(name)
            } ?: name
            diagnostics += CfirTraceDiagnostic(
                id = "$traceId:diagnostic:${eventId}:$ordinal",
                eventId = eventId,
                factoryName = name,
                severity = diagnostic.severity.name,
                message = message,
                target = diagnosticTarget,
            )
        }

        fun failRoot(failure: Throwable) {
            rootFailure = failure
        }

        fun finish(): CfirTraceArtifact {
            val failure = rootFailure
            val completedAt = System.currentTimeMillis()
            events += CfirTraceEvent(
                id = 1L,
                parentId = null,
                sequence = 1L,
                kind = CfirTraceEventKind.TOOL_RUN,
                name = "CFIR_VISUALIZER_RUN",
                phase = null,
                target = target,
                attributes = mapOf("captureMode" to "explicit-tool-run"),
                startedAtEpochMillis = startedAtEpochMillis,
                elapsedNanos = (System.nanoTime() - rootStartedAtNanos).coerceAtLeast(0),
                outcome = when (failure) {
                    null -> CfirTraceOutcome.SUCCEEDED
                    is CancellationException -> CfirTraceOutcome.CANCELLED
                    else -> CfirTraceOutcome.FAILED
                },
                failureType = failure?.javaClass?.name,
                failureMessage = failure?.message,
            )
            return CfirTraceArtifact(
                schemaVersion = CfirTraceSchema.CURRENT_VERSION,
                traceId = traceId,
                startedAtEpochMillis = startedAtEpochMillis,
                completedAtEpochMillis = completedAt,
                events = events.sortedBy(CfirTraceEvent::sequence),
                snapshots = snapshots.toList(),
                dependencies = dependencies,
                diagnostics = diagnostics.toList(),
            )
        }
    }
}
