package org.cangnova.cangjie.test.ui.hooks

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.projectRoots.JavaSdkType
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.projectRoots.SdkType
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Key
import com.intellij.psi.PsiDocumentManager
import com.intellij.util.concurrency.ThreadingAssertions
import org.cangnova.cangjie.test.ui.common.DesktopDiagnosticSnapshot
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/** 只配置当前 Driver JVM 的 Java 夹具；空 payload 准备，restore 显式恢复本 hook 拥有的项目 SDK。 */
class JavaDocumentationEnvironmentHook : UiTestHook {
    override val id: String = "prepare-java-documentation-environment"

    private class State(
        val project: Project,
        val sdk: Sdk,
        val previousName: String?,
        val previousType: String?,
        val lifetime: Disposable,
    ) {
        // 仅在 EDT 的 write action 内读写，显式 release 与 project disposal 不会重复还原。
        var released: Boolean = false
    }

    override fun invoke(payload: String): String {
        require(payload.isEmpty() || payload == "restore")
        ThreadingAssertions.assertBackgroundThread()
        ThreadingAssertions.assertNoReadAccess()
        val target = AtomicReference<Pair<Project, Editor?>>()
        val reusable = AtomicReference<Pair<State, UiTestProjectReadEvidence.Binding>?>()
        ApplicationManager.getApplication().invokeAndWait {
            ReadAction.run<RuntimeException> {
                val project = ProjectManager.getInstance().openProjects.single { !it.isDisposed }
                val editor = FileEditorManager.getInstance(project).selectedTextEditor
                target.set(project to editor)
                if (payload.isEmpty()) {
                    checkNotNull(editor)
                    project.getUserData(STATE)?.let { reusable.set(it to captureReadEvidence(project, checkNotNull(editor))) }
                }
            }
        }
        val (project, selectedEditor) = checkNotNull(target.get())
        if (payload == "restore") {
            val restored = AtomicReference<String>()
            ApplicationManager.getApplication().invokeAndWait {
                val state = checkNotNull(project.getUserData(STATE)) { "No Java documentation SDK is owned by this project" }
                val retiredName = state.sdk.name
                disposeOwnedState(state)
                ReadAction.run<RuntimeException> {
                    val roots = ProjectRootManager.getInstance(project)
                    val sample = DesktopDiagnosticSnapshot("driver-ide:java-documentation-environment-restored")
                    sample.put("sdk.retired.name", retiredName)
                    sample.put("sdk.retired.registered", ProjectJdkTable.getInstance().allJdks.any { it === state.sdk })
                    sample.put("sdk.previous.name", state.previousName ?: "<none>")
                    sample.put("sdk.previous.type", state.previousType ?: "<none>")
                    sample.put("sdk.current.name", roots.projectSdkName ?: "<none>")
                    sample.put("sdk.current.type", roots.projectSdkTypeName ?: "<none>")
                    sample.put("sdk.stateReleased", project.getUserData(STATE) == null)
                    restored.set(sample.encode())
                }
            }
            return checkNotNull(restored.get())
        }
        val editor = checkNotNull(selectedEditor)
        reusable.get()?.let { (state, binding) ->
            return UiTestSmartProjectRead.computeAfterConfiguration(project, UiTestSmartProjectRead.READY_TIMEOUT_MILLIS,
                "java-sdk-reuse", binding) {
                check(project.getUserData(STATE) === state) { "The reused Java documentation SDK lease changed during readiness" }
                describe(project, editor, state.sdk)
            }
        }

        val type = checkNotNull(SdkType.findByName("JavaSDK")) { "The real Java plugin JavaSDK type is not loaded" }
        check(type is JavaSdkType) { "JavaSDK does not implement JavaSdkType" }
        val home = checkNotNull(System.getProperty("java.home"))
        check(type.isValidSdkHome(home)) { "The bound IDEA runtime is not a full Java SDK: $home" }
        val version = checkNotNull(type.getVersionString(home))
        val sdk = ProjectJdkTable.getInstance().createSdk("ui-java-" + UUID.randomUUID(), type)
        var installedState: State? = null
        var installedEvidence: UiTestProjectReadEvidence.Binding? = null
        try {
            ApplicationManager.getApplication().invokeAndWait {
                WriteAction.run<RuntimeException> {
                    check(!project.isDisposed && !editor.isDisposed)
                    val modifier = sdk.sdkModificator
                    modifier.setHomePath(home)
                    modifier.setVersionString(version)
                    modifier.commitChanges()
                }
            }
            // 独立 SDK 尚未发布到项目；扫描线程不持读/写锁，JavaSdkImpl 自行切换到 EDT commit。
            type.setupSdkPaths(sdk)
            ApplicationManager.getApplication().invokeAndWait {
                WriteAction.run<RuntimeException> {
                    check(!project.isDisposed && !editor.isDisposed)
                    check(project.getUserData(STATE) == null) { "Concurrent Java SDK preparation is not allowed" }
                    check(FileEditorManager.getInstance(project).selectedTextEditor === editor)
                    validateFixture(project, editor)
                    check(sdk.rootProvider.getFiles(OrderRootType.CLASSES).isNotEmpty())
                    val roots = ProjectRootManager.getInstance(project)
                    val previousName = roots.projectSdkName
                    val previousType = roots.projectSdkTypeName
                    check((previousName == null) == (previousType == null)) { "Incomplete original SDK identity" }
                    val ownedLifetime = Disposer.newDisposable("java-documentation-sdk")
                    val state = State(project, sdk, previousName, previousType, ownedLifetime)
                    installedState = state
                    Disposer.register(ownedLifetime, Disposable { release(state) })
                    Disposer.register(project, ownedLifetime)
                    project.putUserData(STATE, state)
                    ProjectJdkTable.getInstance().addJdk(sdk)
                    roots.projectSdk = sdk
                    installedEvidence = captureReadEvidence(project, editor)
                }
            }
            return UiTestSmartProjectRead.computeAfterConfiguration(project, UiTestSmartProjectRead.READY_TIMEOUT_MILLIS,
                "java-sdk-install", checkNotNull(installedEvidence)) {
                check(project.getUserData(STATE) === checkNotNull(installedState)) {
                    "The installed Java documentation SDK lease changed during readiness"
                }
                describe(project, editor, sdk)
            }
        } catch (failure: Throwable) {
            try {
                val state = installedState
                if (state != null) disposeOwnedState(state) else removeOwnedSdk(sdk)
            } catch (cleanup: Throwable) {
                if (cleanup !== failure) failure.addSuppressed(cleanup)
            }
            throw failure
        }
    }

    /** 先恢复原 SDK 名称/类型（包含原来未解析的 SDK），再删除 owned SDK；清理错误不能覆盖原错误。 */
    private fun release(state: State) {
        WriteAction.runAndWait<RuntimeException> {
            if (state.released) return@runAndWait
            state.released = true
            var failure: Throwable? = null
            try {
                if (!state.project.isDisposed) {
                    val roots = ProjectRootManager.getInstance(state.project)
                    when {
                        roots.projectSdkName == state.sdk.name && roots.projectSdkTypeName == state.sdk.sdkType.name ->
                            if (state.previousName == null) roots.projectSdk = null
                            else roots.setProjectSdkName(state.previousName, checkNotNull(state.previousType))
                        roots.projectSdkName == state.previousName && roots.projectSdkTypeName == state.previousType -> Unit
                        else -> error("Java documentation SDK ownership changed; the current SDK will not be overwritten")
                    }
                }
            } catch (restoreFailure: Throwable) {
                failure = restoreFailure
            }
            try {
                removeOwnedSdk(state.sdk)
            } catch (removeFailure: Throwable) {
                if (failure == null) failure = removeFailure else failure.addSuppressed(removeFailure)
            } finally {
                if (state.project.getUserData(STATE) === state) state.project.putUserData(STATE, null)
            }
            failure?.let { throw it }
        }
    }

    /** Disposer 在生产 IDE 会把 dispose 异常记为 LOG.error；显式清理先直接调用 release 保留原异常。 */
    private fun disposeOwnedState(state: State) {
        var primary: Throwable? = null
        try {
            release(state)
        } catch (failure: Throwable) {
            primary = failure
            throw failure
        } finally {
            try {
                Disposer.dispose(state.lifetime)
            } catch (cleanup: Throwable) {
                if (primary == null) throw cleanup
                if (cleanup !== primary) primary.addSuppressed(cleanup)
            }
        }
    }

    private fun removeOwnedSdk(sdk: Sdk) {
        WriteAction.runAndWait<RuntimeException> {
            val table = ProjectJdkTable.getInstance()
            if (table.allJdks.any { it === sdk }) table.removeJdk(sdk)
            else if (sdk is Disposable && !Disposer.isDisposed(sdk)) Disposer.dispose(sdk)
        }
    }

    private fun validateFixture(project: Project, editor: Editor) {
        check(!project.isDisposed && !editor.isDisposed)
        check(FileEditorManager.getInstance(project).selectedTextEditor === editor)
        val documents = PsiDocumentManager.getInstance(project)
        check(documents.isCommitted(editor.document)) { "Java fixture document is not committed" }
        val psi = checkNotNull(documents.getPsiFile(editor.document))
        check(psi.language.id == "JAVA") { "Actual Java PSI is required: " + psi.javaClass.name }
        val file = checkNotNull(psi.virtualFile)
        val index = ProjectFileIndex.getInstance(project)
        check(index.isInSourceContent(file)) { "Java fixture is outside the source roots" }
        val module = checkNotNull(index.getModuleForFile(file))
        check(ModuleRootManager.getInstance(module).isSdkInherited) { "Java fixture module must inherit its project SDK" }
    }

    private fun describe(project: Project, editor: Editor, sdk: Sdk): String {
        validateFixture(project, editor)
        check(ProjectRootManager.getInstance(project).projectSdk === sdk)
        val psi = checkNotNull(PsiDocumentManager.getInstance(project).getPsiFile(editor.document))
        val file = checkNotNull(psi.virtualFile)
        val module = checkNotNull(ProjectFileIndex.getInstance(project).getModuleForFile(file))
        check(ModuleRootManager.getInstance(module).sdk === sdk)
        val sample = DesktopDiagnosticSnapshot("driver-ide:java-documentation-environment")
        sample.put("sdk.name", sdk.name)
        sample.put("sdk.home", checkNotNull(sdk.homePath))
        sample.put("sdk.type", sdk.sdkType.name)
        sample.put("sdk.version", checkNotNull(sdk.versionString))
        val classRoots = sdk.rootProvider.getFiles(OrderRootType.CLASSES)
        check(classRoots.isNotEmpty())
        sample.put("sdk.classRoots", classRoots.joinToString("\n") { it.url })
        sample.put("module.name", module.name)
        sample.put("file.class", psi.javaClass.name)
        sample.put("file.language", psi.language.id)
        sample.put("file.path", file.path)
        sample.put("project.smart", !DumbService.isDumb(project))
        return sample.encode()
    }

    companion object {
        private val STATE: Key<State> = Key.create("ui.java.documentation.environment")

        /** 故障原ReadAction内只读实际STATE/previous身份；缺失不创建默认SDK或清除旧身份。 */
        internal fun recordOwnedState(sample: DesktopDiagnosticSnapshot, prefix: String, project: Project) {
            check(ApplicationManager.getApplication().isReadAccessAllowed)
            val state = project.getUserData(STATE)
            sample.put(prefix + ".present", state != null)
            if (state != null) {
                sample.put(prefix + ".identity", System.identityHashCode(state))
                sample.put(prefix + ".sdk.identity", System.identityHashCode(state.sdk))
                sample.put(prefix + ".sdk.name", state.sdk.name)
                sample.put(prefix + ".released", state.released)
                sample.put(prefix + ".project.sameCurrent", state.project === project)
                sample.put(prefix + ".sdk.sameProjectSdk", state.sdk === ProjectRootManager.getInstance(project).projectSdk)
                sample.put(prefix + ".previous.name.present", state.previousName != null)
                sample.put(prefix + ".previous.type.present", state.previousType != null)
                state.previousName?.let { sample.put(prefix + ".previous.name", it) }
                state.previousType?.let { sample.put(prefix + ".previous.type", it) }
                val table = ProjectJdkTable.getInstance().allJdks
                sample.put(prefix + ".sdk.registered", table.any { it === state.sdk })
                // State只保存previousName/type；这些仅是descriptor matches，不能认作原previous SDK对象。
                val descriptorMatches = table.filter { it.name == state.previousName && it.sdkType.name == state.previousType }
                sample.put(prefix + ".previous.descriptorMatchCount", descriptorMatches.size)
                sample.put(prefix + ".previous.descriptorMatchIdentities", descriptorMatches.joinToString(",") { System.identityHashCode(it).toString() })
            }
        }

        /** 仅在既有 Context read 或 SDK安装 write 中调用；不向外泄露private State类型。 */
        internal fun captureReadEvidence(project: Project, editor: Editor): UiTestProjectReadEvidence.Binding {
            check(ApplicationManager.getApplication().isReadAccessAllowed) { "SDK evidence binding requires the existing read/write action" }
            val state = project.getUserData(STATE)
            val sdk = if (state != null) state.sdk else ProjectRootManager.getInstance(project).projectSdk
            return UiTestProjectReadEvidence.Binding(project, editor, sdk, state) {
                val currentState = project.getUserData(STATE)
                UiTestProjectReadEvidence.LeaseObservation(currentState, currentState?.sdk)
            }
        }
    }
}
