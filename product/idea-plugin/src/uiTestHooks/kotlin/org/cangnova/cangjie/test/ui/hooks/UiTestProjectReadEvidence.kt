package org.cangnova.cangjie.test.ui.hooks

import com.intellij.diagnostic.ThreadDumper
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.util.concurrency.ThreadingAssertions
import org.cangnova.cangjie.test.ui.common.DesktopDiagnosticSnapshot
import java.time.Instant

/** 单次 RPC 拥有阶段证据；ThreadLocal 只在原调用线程登记，协程通过显式 Record 传递。 */
internal object UiTestProjectReadEvidence {
    private class Request(val id: String, val origin: Origin) {
        val records = mutableListOf<Record>()
    }

    private val currentRequest = ThreadLocal<Request>()
    private val activeRequests = mutableSetOf<String>()
    private val completedRequests = linkedMapOf<String, List<DesktopDiagnosticSnapshot>>()

    /** 不改变原返回值或异常；发布证据失败不能覆盖业务 primary。 */
    fun <T> withRequest(id: String, origin: Origin, action: () -> T): T {
        require(id.isNotBlank()) { "Project-read request id must not be blank" }
        check(currentRequest.get() == null) { "Nested project-read RPC scopes are not allowed" }
        synchronized(this) {
            check(id !in activeRequests && id !in completedRequests) { "Duplicate project-read request id" }
            activeRequests.add(id)
        }
        val request = Request(id, origin)
        currentRequest.set(request)
        var primary: Throwable? = null
        try {
            return action()
        } catch (failure: Throwable) {
            primary = failure
            throw failure
        } finally {
            currentRequest.remove()
            try {
                val snapshots = request.records.map { it.completedSnapshot() }
                synchronized(this) {
                    check(activeRequests.remove(id))
                    completedRequests[id] = snapshots
                    while (completedRequests.size > 16) completedRequests.remove(completedRequests.keys.first())
                }
            } catch (publicationFailure: Throwable) {
                synchronized(this) { activeRequests.remove(id) }
                if (primary == null) throw publicationFailure
                if (publicationFailure !== primary) primary.addSuppressed(publicationFailure)
            }
        }
    }

    /** 原请求只消费一次；过期或仍未结束不能返回旧请求或制造空成功回执。 */
    @Synchronized
    fun takeCompleted(id: String): List<DesktopDiagnosticSnapshot> =
        checkNotNull(completedRequests.remove(id)) { "Unknown, active or expired project-read request: " + id }

    fun begin(operation: String, binding: Binding): Record {
        val request = checkNotNull(currentRequest.get()) { "Project-read evidence requires its owning RPC scope" }
        return Record(request.id, operation, binding, request.origin).also { request.records.add(it) }
    }

    /** 复用原 captureProcessDesktopDiagnostics 已经采集的实际 JVM/PathManager 数据；不重新查询平台。 */
    class Origin private constructor(private val values: Map<String, String>) {
        fun requireCurrentProcess() {
            check(values["process.pid"]?.toLong() == ProcessHandle.current().pid()) { "Project-read identity is not this Driver JVM" }
            listOf("ide.config", "ide.system", "ide.log").forEach { key ->
                checkNotNull(values[key]) { "Missing captured Driver identity: " + key }
            }
        }

        fun copyTo(sample: DesktopDiagnosticSnapshot) {
            val prefixes = listOf("process.", "jvm.", "java.", "os.", "graphics.", "ide.")
            values.forEach { (key, value) ->
                if (prefixes.any { key.startsWith(it) }) sample.put(key, value)
            }
            listOf("diagnostic.id", "sample.utc", "sample.nanoTime", "thread.javaId", "thread.name").forEach { key ->
                values[key]?.let { sample.put("identity.origin." + key, it) }
            }
            sample.put("identity.source", "existing-driver-root-snapshot")
        }

        companion object {
            fun from(snapshot: DesktopDiagnosticSnapshot): Origin =
                Origin(snapshot.values.entries.associate { it.key.toString() to it.value.toString() })
        }
    }

    data class LeaseObservation(val state: Any?, val sdk: Sdk?)

    /** 在原 JavaEnv write/read 或文档 Context read 中构造；等待阶段不重新获取读锁。 */
    class Binding(
        val project: Project,
        editor: Editor,
        private val sdk: Sdk?,
        private val lease: Any?,
        private val observeLease: () -> LeaseObservation,
    ) {
        private val captured = DesktopDiagnosticSnapshot("driver-ide:project-read-binding").also { sample ->
            sample.put("binding.captured.utc", Instant.now())
            sample.put("binding.captured.nanoTime", System.nanoTime())
            sample.observe("binding.capture") {
                identity(sample, "binding.project", project)
                sample.put("binding.project.name", project.name)
                val basePath = project.basePath
                sample.put("binding.project.basePath.present", basePath != null)
                basePath?.let { sample.put("binding.project.basePath", it) }
                sample.put("binding.editor.identity", System.identityHashCode(editor))
                sample.put("binding.document.identity", System.identityHashCode(editor.document))
                sample.put("binding.document.stamp", editor.document.modificationStamp)
                sample.put("binding.roots.stamp", ProjectRootManager.getInstance(project).modificationCount)
                identity(sample, "binding.sdk", sdk)
                identity(sample, "binding.lease", lease)
                sample.put("binding.sdk.role", if (lease != null) "owned-state-sdk" else "project-root-sdk-at-context-capture")
                sdk?.let {
                    sample.put("binding.sdk.name", it.name)
                    sample.put("binding.sdk.type", it.sdkType.name)
                    it.homePath?.let { home -> sample.put("binding.sdk.home", home) }
                }
                "captured"
            }
        }

        /** 这里只复制既有 read/write 捕获值；不在 action 的20秒内读 Editor/SDK/roots 属性。 */
        fun initial(sample: DesktopDiagnosticSnapshot) {
            captured.values.forEach { key, value ->
                if (key.toString().startsWith("binding.")) sample.put(key.toString(), value)
            }
            captured.rethrowFailures()
        }

        /** 仅取实际 STATE 的原子 user-data 引用；这里不查询需要读锁的 ProjectRootManager。 */
        fun currentLease(sample: DesktopDiagnosticSnapshot, prefix: String) {
            val observation = observeLease()
            identity(sample, prefix + ".lease", observation.state)
            identity(sample, prefix + ".leaseSdk", observation.sdk)
            sample.put(prefix + ".lease.sameCaptured", observation.state === lease)
            sample.put(prefix + ".leaseSdk.sameCapturedSdk", observation.sdk === sdk)
            sample.put(prefix + ".project.disposed", project.isDisposed)
        }

        private fun identity(sample: DesktopDiagnosticSnapshot, prefix: String, value: Any?) {
            sample.put(prefix + ".present", value != null)
            if (value != null) {
                sample.put(prefix + ".class", value.javaClass.name)
                sample.put(prefix + ".identity", System.identityHashCode(value))
            }
        }
    }

    /** snapshot 的写入统一串行；VM dump 在锁外获取，避免挡住真实阶段和取消回执。 */
    class Record internal constructor(requestId: String, operation: String, private val binding: Binding, origin: Origin) {
        private val sample = DesktopDiagnosticSnapshot("driver-ide:project-read")
        private val evidenceFailures = mutableListOf<Throwable>()
        private var sequence = 0
        private var trackerSequence = 0
        private var dumpSequence = 0
        private var phase = "created"
        private var sealed = false

        init {
            sample.put("request.id", requestId)
            sample.put("operation", operation)
            sample.put("caller.thread.javaId", Thread.currentThread().id)
            sample.put("caller.thread.name", Thread.currentThread().name)
            // 全部在原20秒开始之前完成；原Root来源/Binding来源时间与后面的实时事件时间分别保留。
            observe("identity.origin") { origin.copyTo(sample) }
            observe("identity.binding") { binding.initial(sample) }
        }

        @Synchronized
        fun timeout(timeoutMillis: Long) { sample.put("scope.timeoutMillis", timeoutMillis) }

        @Synchronized
        fun mark(name: String) {
            observe(name) {
                check(!sealed)
                phase = name
                val prefix = "event." + ++sequence
                sample.put(prefix + ".name", name)
                sample.put(prefix + ".utc", Instant.now())
                sample.put(prefix + ".nanoTime", System.nanoTime())
                sample.put(prefix + ".thread.javaId", Thread.currentThread().id)
                sample.put(prefix + ".thread.name", Thread.currentThread().name)
                sample.put(name + ".utc", sample.values.getProperty(prefix + ".utc"))
                sample.put(name + ".nanoTime", sample.values.getProperty(prefix + ".nanoTime"))
                binding.currentLease(sample, prefix)
            }
        }

        @Synchronized
        fun tracker(message: String) {
            observe("configuration.callback") {
                val prefix = "configuration.callback." + ++trackerSequence
                mark(prefix)
                sample.put(prefix + ".message", message)
                sample.put("configuration.callbackCount", trackerSequence)
            }
        }

        @Synchronized
        fun configurationReturned(observedActivity: Boolean) {
            observe("configuration.return") {
                mark("configuration.return")
                sample.put("configuration.observedActivity", observedActivity)
            }
        }

        /** 原 VM 的当次 dump，有真实起止时刻和当时 phase；不把事后堆栈倒写到早先事件。 */
        fun captureThreads(reason: String, cancellation: Throwable? = null) {
            var operation = "threadDump"
            try {
                val prefix = synchronized(this) {
                    check(!sealed)
                    val key = "threadDump." + ++dumpSequence
                    operation = key
                    sample.put(key + ".reason", reason)
                    sample.put(key + ".beforePhase", phase)
                    sample.put(key + ".before.utc", Instant.now())
                    sample.put(key + ".before.nanoTime", System.nanoTime())
                    sample.put(key + ".capture.thread.javaId", Thread.currentThread().id)
                    sample.put(key + ".capture.thread.name", Thread.currentThread().name)
                    cancellation?.let { sample.put(key + ".cancellation", DesktopDiagnosticSnapshot.fullTrace(it)) }
                    observe(key + ".lease") { binding.currentLease(sample, key + ".before") }
                    key
                }
                ThreadingAssertions.assertBackgroundThread()
                ThreadingAssertions.assertNoReadAccess()
                val dump = ThreadDumper.dumpThreadsToString()
                synchronized(this) {
                    sample.put(prefix + ".text", dump)
                    sample.put(prefix + ".afterPhase", phase)
                    sample.put(prefix + ".after.utc", Instant.now())
                    sample.put(prefix + ".after.nanoTime", System.nanoTime())
                    observe(prefix + ".after.lease") { binding.currentLease(sample, prefix + ".after") }
                }
            } catch (failure: Throwable) {
                synchronized(this) { evidenceFailure(operation, failure) }
            }
        }

        @Synchronized
        fun failed(failure: Throwable) {
            sample.put("failure.lastPhase", phase)
            mark("scope.failed")
            sample.recordFailure("scope", failure)
        }

        @Synchronized
        fun attachEvidenceFailures(primary: Throwable) {
            evidenceFailures.forEach { failure ->
                if (failure !== primary && primary.suppressed.none { it === failure }) primary.addSuppressed(failure)
            }
        }

        @Synchronized
        fun seal() { sealed = true }

        @Synchronized
        fun completedSnapshot(): DesktopDiagnosticSnapshot {
            check(sealed) { "Project-read evidence was published before its scope ended" }
            return sample
        }

        private fun observe(name: String, action: () -> Unit) {
            try { action() } catch (failure: Throwable) { evidenceFailure(name, failure) }
        }

        private fun evidenceFailure(name: String, failure: Throwable) {
            evidenceFailures.add(failure)
            try {
                sample.recordFailure("evidence." + name, failure)
            } catch (renderingFailure: Throwable) {
                // recordFailure先登记原Throwable再渲染；渲染异常也留给primary/现有诊断重抛通道。
                evidenceFailures.add(renderingFailure)
            }
        }

        @Synchronized
        fun recordingFailed(name: String, failure: Throwable) { evidenceFailure(name, failure) }
    }
}
