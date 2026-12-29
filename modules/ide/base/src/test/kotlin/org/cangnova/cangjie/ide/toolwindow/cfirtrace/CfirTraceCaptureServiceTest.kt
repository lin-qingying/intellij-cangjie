package org.cangnova.cangjie.ide.toolwindow.cfirtrace

import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDocumentManager
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.util.ui.UIUtil
import org.cangnova.cangjie.cfir.declarations.CfirResolvePhase
import org.cangnova.cangjie.test.CangJieLightPlatformCodeInsightFixtureTestCase
import org.cangnova.cangjie.test.CangJieStdlibLightProjectDescriptor
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 在同一物理文件上验证实际Trace采集、方法/析构正文编辑和恢复后的诊断代次。 */
class CfirTraceCaptureServiceTest : CangJieLightPlatformCodeInsightFixtureTestCase() {
    override fun getProjectDescriptor(): LightProjectDescriptor = CangJieStdlibLightProjectDescriptor.INSTANCE

    fun testSameFileCaptureTracksMethodAndFinalizerEdits() {
        val file = myFixture.addFileToProject("src/model.cj", VALID_SOURCE)
        val document = assertNotNull(PsiDocumentManager.getInstance(project).getDocument(file))
        val service = CfirTraceCaptureService(project)
        val paths = mutableListOf<Path>()
        try {
            val first = capture(service, file.virtualFile, paths)
            assertCompleteTrace(first, file.virtualFile)
            assertTrue(first.snapshots.first().nodes.any { it.attributes["materialization"] == "LAZY" })
            assertFalse(first.diagnostics.any { it.severity == "ERROR" })

            val edited = VALID_SOURCE.replace("return 42", "return false")
                .replace("let marker = 1", "let marker = missingDestructorMarker")
            WriteCommandAction.runWriteCommandAction(project) {
                document.setText(edited)
                PsiDocumentManager.getInstance(project).commitDocument(document)
            }
            val second = capture(service, file.virtualFile, paths)
            assertCompleteTrace(second, file.virtualFile)
            assertNotEquals(first.traceId, second.traceId)
            val errors = second.diagnostics.filter { it.severity == "ERROR" }
            val returnedFalse = edited.indexOf("false")
            val missingMarker = edited.indexOf("missingDestructorMarker")
            assertTrue(errors.any { diagnostic -> diagnostic.target?.startOffset?.let { it <= returnedFalse } == true &&
                diagnostic.target?.endOffset?.let { it > returnedFalse } == true }, errors.toString())
            assertTrue(errors.any { diagnostic -> diagnostic.factoryName.contains("UNRESOLVED_REFERENCE") &&
                diagnostic.target?.startOffset?.let { it <= missingMarker } == true &&
                diagnostic.target?.endOffset?.let { it > missingMarker } == true }, errors.toString())

            WriteCommandAction.runWriteCommandAction(project) {
                document.setText(VALID_SOURCE)
                PsiDocumentManager.getInstance(project).commitDocument(document)
            }
            val restored = capture(service, file.virtualFile, paths)
            assertCompleteTrace(restored, file.virtualFile)
            assertNotEquals(second.traceId, restored.traceId)
            assertFalse(restored.diagnostics.any { it.severity == "ERROR" }, restored.diagnostics.toString())
            assertEquals(3, paths.distinct().size)
        } finally {
            service.dispose()
            paths.forEach(Files::deleteIfExists)
        }
    }

    fun testInheritedGenericClassAndPropertyTraceHasUniqueNodeIds() {
        val file = myFixture.addFileToProject("src/inherited_model.cj", INHERITED_MODEL_SOURCE)
        val service = CfirTraceCaptureService(project)
        val paths = mutableListOf<Path>()
        try {
            val artifact = capture(service, file.virtualFile, paths)
            assertCompleteTrace(artifact, file.virtualFile)
            for (snapshot in artifact.snapshots) {
                val ids = snapshot.nodes.map { it.id }
                assertEquals(ids.size, ids.toSet().size, "Snapshot ${snapshot.id} 包含重复节点 ID")
            }
        } finally {
            service.dispose()
            paths.forEach(Files::deleteIfExists)
        }
    }

    private fun capture(service: CfirTraceCaptureService, file: VirtualFile, paths: MutableList<Path>): CfirTraceArtifact {
        val completion = CompletableFuture<Path>()
        assertTrue(service.capture(file) { result ->
            result.fold(completion::complete, completion::completeExceptionally)
        })
        val startedAt = System.nanoTime()
        while (!completion.isDone && System.nanoTime() - startedAt < TimeUnit.SECONDS.toNanos(60)) {
            UIUtil.dispatchAllInvocationEvents()
            Thread.sleep(10)
        }
        assertTrue(completion.isDone, "Trace采集没有完成：${service.lastFailure}")
        val path = completion.join()
        paths.add(path)
        assertFalse(service.isCapturing)
        assertEquals(null, service.lastFailure)
        assertEquals(path.toString(), service.lastArtifactPath)
        return CfirTraceJsonCodec.read(path)
    }

    private fun assertCompleteTrace(artifact: CfirTraceArtifact, file: VirtualFile) {
        assertTrue(artifact.events.all { it.outcome == CfirTraceOutcome.SUCCEEDED }, artifact.events.toString())
        assertEquals(null, artifact.truncationReason)
        val phases = listOf("RAW_CFIR") + CfirResolvePhase.entries.filterNot(CfirResolvePhase::noProcessor).map { it.name }
        assertEquals(phases, artifact.snapshots.map { it.phase })
        assertTrue(artifact.snapshots.all { it.target.filePath == file.path && it.nodes.isNotEmpty() })
        assertTrue(artifact.snapshots.all { snapshot -> artifact.events.any { it.id == snapshot.eventId } })
        assertEquals(setOf("CHECKERS_DEFAULT", "CHECKERS_EXTRA", "CHECKERS_EXPERIMENTAL"),
            artifact.events.filter { it.kind == CfirTraceEventKind.DIAGNOSTIC }.map { it.name }.toSet())
        assertTrue(artifact.diagnostics.all { it.target?.filePath == file.path })
    }

    private companion object {
        val VALID_SOURCE = """
            package trace_acceptance

            class Meter {
                public func read(): Int64 {
                    return 42
                }
                ~init() {
                    let marker = 1
                }
            }
        """.trimIndent()

        val INHERITED_MODEL_SOURCE = """
            package trace_acceptance

            open class Holder<T> {
                public let value: T

                public init(seed: T) {
                    value = seed
                }
            }

            class Meter <: Holder<Int64> {
                public init(seed: Int64) {
                    super(seed)
                }

                public prop count: Int64 {
                    get() {
                        return this.value
                    }
                }

                public func read(): Int64 {
                    return count
                }

                func inferred() {
                    return value
                }

                ~init() {
                    let marker = "1"
                    marker
                }
            }
        """.trimIndent()
    }
}
