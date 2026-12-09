package org.cangnova.cangjie.test.ui.hooks

import com.intellij.ide.DataManager
import com.intellij.lang.documentation.ide.IdeDocumentationTargetProvider
import com.intellij.lang.documentation.psi.PsiElementDocumentationTarget
import com.intellij.model.Pointer
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.impl.Utils
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.projectRoots.Sdk
import java.awt.MouseInfo
import java.time.Instant
import com.intellij.platform.backend.documentation.DocumentationTarget
import com.intellij.platform.backend.documentation.impl.computeDocumentationBlocking
import com.intellij.platform.ide.documentation.DOCUMENTATION_TARGETS
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiNameIdentifierOwner
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.SmartPointerManager
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.util.concurrency.ThreadingAssertions
import org.cangnova.cangjie.test.ui.common.DesktopDiagnosticSnapshot
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicReference

/** 独立采样 selected editor 的服务及组件 DataContext；这是旁路证据，不冒充实际 AnActionEvent。 */
internal object UiDocumentationInvocationDiagnostics {
    private data class Context(val file: PsiFile, val offset: Int, val stamp: Long, val rootsStamp: Long,
                               val data: DataContext, val readEvidence: UiTestProjectReadEvidence.Binding,
                               val document: Document)

    /** 只有完整 Smart 捕获及超时作用域成功返回，才能发布给 FULL 的真实 pointer 集合。 */
    private data class CapturedTargets(
        val requests: List<Pair<String, Pointer<out DocumentationTarget>>>,
        val canonicalPointer: SmartPsiElementPointer<PsiElement>?,
    )

    fun capture(project: Project, editor: Editor): DesktopDiagnosticSnapshot {
        ThreadingAssertions.assertBackgroundThread()
        ThreadingAssertions.assertNoReadAccess()
        val documentationKey = DOCUMENTATION_TARGETS
        val sample = DesktopDiagnosticSnapshot("driver-ide:documentation-invocation")
        sample.captureProcess()
        QuickDocumentationActionObservation.record(sample, editor)
        val contextRef = AtomicReference<Context>()
        val modelCaptureFailure = AtomicReference<Throwable>()
        sample.observe("context.capture") {
            ApplicationManager.getApplication().invokeAndWait {
                ReadAction.run<RuntimeException> {
                    check(!project.isDisposed && !editor.isDisposed)
                    check(FileEditorManager.getInstance(project).selectedTextEditor === editor)
                    val documents = PsiDocumentManager.getInstance(project)
                    check(documents.isCommitted(editor.document)) { "Documentation document is not committed" }
                    val file = checkNotNull(documents.getPsiFile(editor.document))
                    sample.observe("input.position") {
                        recordEditorInput(sample, editor)
                        "captured"
                    }
                    contextRef.set(Context(file, editor.caretModel.offset, editor.document.modificationStamp,
                        ProjectRootManager.getInstance(project).modificationCount,
                        Utils.createAsyncDataContext(DataManager.getInstance().getDataContext(editor.contentComponent)),
                        JavaDocumentationEnvironmentHook.captureReadEvidence(project, editor), editor.document))
                    try {
                        recordModelState(sample, "context.expected.model", project, file)
                        sample.put("context.model.capture", "captured")
                    } catch (failure: Throwable) {
                        // 可选baseline错误最后入诊断序列，不得抢占后来原guard/FULL的primary。
                        modelCaptureFailure.set(failure)
                    }
                }
            }
            "captured"
        }
        val context = contextRef.get() ?: return sample
        val capturedReference = AtomicReference<CapturedTargets>()
        sample.observe("targets.capture") {
            val captured = UiTestSmartProjectRead.compute(project, UiTestSmartProjectRead.READY_TIMEOUT_MILLIS,
                "documentation-target-capture", context.readEvidence) {
                val requests = mutableListOf<Pair<String, Pointer<out DocumentationTarget>>>()
                var canonicalPointer: SmartPsiElementPointer<PsiElement>? = null
                checkCurrent(project, editor, context, sample, "targets.capture.before")
                check(!DumbService.isDumb(project)) { "Documentation probe requires a smart project" }
                val file = context.file
                sample.put("file.path", file.virtualFile?.path ?: file.name)
                sample.put("file.class", file.javaClass.name)
                sample.put("file.language", file.language.id)
                sample.put("caret.offset", context.offset)
                val leaf = file.findElementAt(context.offset)
                sample.put("caret.leaf.class", leaf?.javaClass?.name ?: "<none>")
                sample.put("caret.leaf.text", leaf?.text ?: "")
                sample.put("caret.ancestry", generateSequence(leaf) { it.parent }.take(8).joinToString(" -> ") { it.javaClass.name })
                val reference = file.findReferenceAt(context.offset)
                val resolved = reference?.resolve()
                val declaration = generateSequence(leaf) { it.parent }.filterIsInstance<PsiNameIdentifierOwner>()
                    .firstOrNull { it.nameIdentifier?.textRange?.contains(context.offset) == true }
                val canonical = if (reference != null) resolved else declaration
                canonicalPointer = canonical?.let { SmartPointerManager.getInstance(project).createSmartPsiElementPointer(it) }
                sample.put("caret.role", when { reference != null -> "reference"; declaration != null -> "declaration"; else -> "none" })
                recordPsi(sample, "canonical", canonical)
                sample.put("reference.class", reference?.javaClass?.name ?: "<none>")
                recordPsi(sample, "reference.resolved", resolved)
                val module = file.virtualFile?.let { ProjectFileIndex.getInstance(project).getModuleForFile(it) }
                sample.put("module.name", module?.name ?: "<none>")
                sample.put("sdk.home", ProjectRootManager.getInstance(project).projectSdk?.homePath ?: "<none>")
                val dataEditor = CommonDataKeys.EDITOR.getData(context.data)
                val dataFile = CommonDataKeys.PSI_FILE.getData(context.data)
                sample.put("context.class", context.data.javaClass.name)
                sample.put("context.projectMatches", CommonDataKeys.PROJECT.getData(context.data) === project)
                sample.put("context.editorMatches", dataEditor === editor)
                sample.put("context.fileMatches", dataFile === file)
                sample.put("context.caretOffset", dataEditor?.caretModel?.offset ?: -1)
                val provider = IdeDocumentationTargetProvider.getInstance(project)
                sample.put("service.provider.class", provider.javaClass.name)
                fun recordTargets(prefix: String, targets: List<DocumentationTarget>) {
                    sample.put(prefix + ".targetCount", targets.size)
                    for ((index, target) in targets.withIndex()) {
                        val key = prefix + ".target." + index
                        sample.put(key + ".class", target.javaClass.name)
                        recordTargetPsi(sample, key, target, canonical, project)
                        captureDocumentationHint(sample, key, target)
                        requests += key to target.createPointer()
                    }
                }
                observeTargetProducer(sample, "service.capture") {
                    recordTargets("service", provider.documentationTargets(editor, file, context.offset))
                    "captured"
                }
                observeTargetProducer(sample, "context.targets.capture") {
                    val targets = documentationKey.getData(context.data)
                    sample.put("context.targets.present", targets != null)
                    recordTargets("context", targets.orEmpty())
                    "captured"
                }
                checkCurrent(project, editor, context, sample, "targets.capture.after")
                CapturedTargets(requests.toList(), canonicalPointer)
            }
            // withTimeout 拒收结果或捕获失败时，observe 仍保留原异常，但不能发布未完成阶段。
            capturedReference.set(captured)
            "captured"
        }
        // 只有 pointer 跨越读锁；FULL 可能异步，不能把等待放到 EDT 或任何读/写锁内。
        val captured = capturedReference.get()
        if (captured != null) {
            for ((key, pointer) in captured.requests) {
                var cancellation: Throwable? = null
                sample.observe(key + ".full.html") {
                    try {
                        // FULL 前先核验同一上下文；实际等待仍在这个短读锁退出之后。
                        ReadAction.run<RuntimeException> { checkCurrent(project, editor, context, sample, key + ".full.before") }
                        ThreadingAssertions.assertNoReadAccess()
                        val result = computeDocumentationBlocking(pointer)
                        sample.put(key + ".full.present", result != null)
                        result?.html ?: ""
                    } catch (failure: Throwable) {
                        if (isDocumentationCancellation(failure)) cancellation = failure
                        throw failure
                    }
                }
                sample.observe(key + ".restored.capture") {
                    ReadAction.run<RuntimeException> {
                        checkCurrent(project, editor, context, sample, key + ".restored.before")
                        val restored = pointer.dereference()
                        sample.put(key + ".restored.present", restored != null)
                        if (restored != null) {
                            recordTargetPsi(sample, key + ".restored", restored, captured.canonicalPointer?.element, project)
                        }
                    }
                    "captured"
                }
                // 保留当前 pointer 的恢复/身份证据；取消后不继续执行其余 FULL 请求。
                if (cancellation != null) break
            }
        }
        sample.observe("context.stable") {
            ApplicationManager.getApplication().invokeAndWait {
                ReadAction.run<RuntimeException> { checkCurrent(project, editor, context, sample, "context.stable") }
            }
            true
        }
        modelCaptureFailure.get()?.let { sample.recordFailure("context.model.capture", it) }
        return sample
    }

    /** 从当前 EDT 样本记录实际鼠标位置和编辑器坐标，不发送输入或采集图像。 */
    private fun recordEditorInput(sample: DesktopDiagnosticSnapshot, editor: Editor) {
        val component = editor.contentComponent
        val caretOffset = editor.caretModel.offset
        sample.put("input.editor.focusOwner", component.isFocusOwner)
        sample.put("input.editor.showing", component.isShowing)
        sample.put("input.caret.offset", caretOffset)
        if (!component.isShowing) return
        val origin = component.locationOnScreen
        val caret = editor.offsetToXY(caretOffset)
        sample.put("input.caret.screen.x", origin.x + caret.x)
        sample.put("input.caret.screen.y", origin.y + caret.y)
        val pointer = MouseInfo.getPointerInfo()?.location ?: return
        sample.put("input.pointer.screen.x", pointer.x)
        sample.put("input.pointer.screen.y", pointer.y)
        pointer.translate(-origin.x, -origin.y)
        val inside = component.visibleRect.contains(pointer)
        sample.put("input.pointer.inEditor", inside)
        if (inside) {
            sample.put("input.pointer.editorOffset", editor.logicalPositionToOffset(editor.xyToLogicalPosition(pointer)))
        }
    }

    /** 普通 HINT 失败仍记录供独立 FULL 对比；取消必须使整个捕获阶段失败。 */
    private fun captureDocumentationHint(sample: DesktopDiagnosticSnapshot, key: String, target: DocumentationTarget) {
        try {
            val hint = target.computeDocumentationHint()
            sample.put(key + ".hint.present", hint != null)
            sample.put(key + ".hint", hint ?: "")
        } catch (failure: Throwable) {
            sample.recordFailure(key + ".hint", failure)
            if (isDocumentationCancellation(failure)) throw failure
        }
    }

    /** service/context 子阶段可记录普通错误；取消不能被子阶段 observe 吞掉。 */
    private fun observeTargetProducer(sample: DesktopDiagnosticSnapshot, operation: String, action: () -> String) {
        try {
            sample.put(operation, action())
        } catch (failure: Throwable) {
            sample.recordFailure(operation, failure)
            if (isDocumentationCancellation(failure)) throw failure
        }
    }

    private fun isDocumentationCancellation(failure: Throwable): Boolean =
        failure is ProcessCanceledException || failure is CancellationException

    /** 保留原短路顺序和原predicate；缓存原guard真正读取的值，不能用事后重读代替。 */
    private fun checkCurrent(project: Project, editor: Editor, context: Context,
                             sample: DesktopDiagnosticSnapshot, point: String) {
        val operands = linkedMapOf<String, Any?>()
        fun <T> operand(name: String, read: () -> T): T = read().also { operands[name] = it }
        try {
            check(!operand("project.disposed") { project.isDisposed } &&
                !operand("editor.disposed") { editor.isDisposed } &&
                operand("file.valid") { context.file.isValid })
            check(operand("selected.editor") { FileEditorManager.getInstance(project).selectedTextEditor } === editor &&
                operand("caret.offset") { editor.caretModel.offset } == context.offset &&
                operand("document.stamp") { operand("document.forStamp") { editor.document }.modificationStamp } == context.stamp &&
                operand("roots.stamp") { ProjectRootManager.getInstance(project).modificationCount } == context.rootsStamp &&
                operand("document.file") {
                    PsiDocumentManager.getInstance(project).getPsiFile(operand("document.forPsi") { editor.document })
                } === context.file) {
                "Documentation evidence changed project roots, editor, file, caret or document"
            }
        } catch (primary: Throwable) {
            try {
                recordGuardComparison(sample, point, project, editor, context, operands)
            } catch (diagnosticFailure: Throwable) {
                if (diagnosticFailure !== primary) primary.addSuppressed(diagnosticFailure)
                try {
                    // 外层observe随后登记原primary；此处只加suppressed和文本，不能抢占firstFailures顺序。
                    sample.put("guard." + point + ".comparison.error", DesktopDiagnosticSnapshot.fullTrace(diagnosticFailure))
                } catch (renderingFailure: Throwable) {
                    if (renderingFailure !== primary) primary.addSuppressed(renderingFailure)
                }
            }
            throw primary
        }
    }

    /** 同一原ReadAction内写故障操作数；未被短路guard读取的字段只标supplemental。 */
    private fun recordGuardComparison(sample: DesktopDiagnosticSnapshot, point: String, project: Project,
                                      editor: Editor, context: Context, operands: Map<String, Any?>) {
        val prefix = "guard." + point
        sample.put(prefix + ".utc", Instant.now())
        sample.put(prefix + ".nanoTime", System.nanoTime())
        sample.put(prefix + ".thread.javaId", Thread.currentThread().id)
        sample.put(prefix + ".thread.name", Thread.currentThread().name)
        sample.put(prefix + ".readAccess", ApplicationManager.getApplication().isReadAccessAllowed)
        sample.put(prefix + ".project.identity", System.identityHashCode(project))
        val expected: Map<String, Any?> = linkedMapOf(
            "project.disposed" to false, "editor.disposed" to false, "file.valid" to true,
            "selected.editor" to editor, "caret.offset" to context.offset,
            "document.stamp" to context.stamp, "roots.stamp" to context.rootsStamp,
            "document.file" to context.file,
            "document.forStamp" to context.document, "document.forPsi" to context.document,
        )
        val identityFields = setOf("selected.editor", "document.file", "document.forStamp", "document.forPsi")
        val documentReferences = setOf("document.forStamp", "document.forPsi")
        val changed = mutableListOf<String>()
        for ((field, expectedValue) in expected) {
            val key = prefix + "." + field
            val evaluated = operands.containsKey(field)
            sample.put(key + ".guardEvaluated", evaluated)
            sample.put(key + ".comparedByOriginalPredicate", field !in documentReferences)
            recordOperand(sample, key + ".expected", expectedValue)
            if (evaluated) {
                val currentValue = operands[field]
                recordOperand(sample, key + ".current", currentValue)
                val matches = if (field in identityFields) currentValue === expectedValue else currentValue == expectedValue
                sample.put(key + ".matchesExpected", matches)
                if (!matches && field !in documentReferences) changed.add(field)
            }
        }
        sample.put(prefix + ".changedGuardFields", changed.joinToString(","))
        // 补充model不能反向充当guard的原操作数；对已disposed对象不做SDK/module查询。
        if (project.isDisposed || editor.isDisposed || !context.file.isValid) {
            sample.put(prefix + ".supplemental.model.available", false)
        } else {
            sample.put(prefix + ".supplemental.model.available", true)
            recordModelState(sample, prefix + ".supplemental.model", project, context.file)
            recordOperand(sample, prefix + ".supplemental.selectedEditor",
                FileEditorManager.getInstance(project).selectedTextEditor)
            sample.put(prefix + ".supplemental.caretOffset", editor.caretModel.offset)
            sample.put(prefix + ".supplemental.documentStamp", editor.document.modificationStamp)
            recordOperand(sample, prefix + ".supplemental.documentFile",
                PsiDocumentManager.getInstance(project).getPsiFile(editor.document))
        }
    }

    private fun recordOperand(sample: DesktopDiagnosticSnapshot, prefix: String, value: Any?) {
        sample.put(prefix + ".present", value != null)
        if (value is Number || value is Boolean || value is String) {
            sample.put(prefix + ".value", value)
        } else if (value != null) {
            sample.put(prefix + ".class", value.javaClass.name)
            sample.put(prefix + ".identity", System.identityHashCode(value))
        }
    }

    /** baseline与失败补充分别取原读锁内的实际model；不刷新、不setup SDK、不写project。 */
    private fun recordModelState(sample: DesktopDiagnosticSnapshot, prefix: String, project: Project, file: PsiFile) {
        sample.put(prefix + ".utc", Instant.now())
        sample.put(prefix + ".nanoTime", System.nanoTime())
        val roots = ProjectRootManager.getInstance(project)
        sample.put(prefix + ".rootsStamp", roots.modificationCount)
        val sdk = roots.projectSdk
        recordSdk(sample, prefix + ".projectSdk", sdk)
        sample.put(prefix + ".projectSdkName.present", roots.projectSdkName != null)
        roots.projectSdkName?.let { sample.put(prefix + ".projectSdkName", it) }
        sample.put(prefix + ".projectSdkType.present", roots.projectSdkTypeName != null)
        roots.projectSdkTypeName?.let { sample.put(prefix + ".projectSdkType", it) }
        val virtualFile = file.virtualFile
        sample.put(prefix + ".file.present", virtualFile != null)
        virtualFile?.let { sample.put(prefix + ".file.path", it.path) }
        val module = virtualFile?.let { ProjectFileIndex.getInstance(project).getModuleForFile(it) }
        recordOperand(sample, prefix + ".module", module)
        if (module != null) {
            sample.put(prefix + ".module.name", module.name)
            val moduleRoots = ModuleRootManager.getInstance(module)
            sample.put(prefix + ".module.sdkInherited", moduleRoots.isSdkInherited)
            val moduleSdk = moduleRoots.sdk
            recordSdk(sample, prefix + ".moduleSdk", moduleSdk)
            sample.put(prefix + ".moduleSdk.sameProjectSdk", moduleSdk === sdk)
        }
        JavaDocumentationEnvironmentHook.recordOwnedState(sample, prefix + ".ownedState", project)
    }

    private fun recordSdk(sample: DesktopDiagnosticSnapshot, prefix: String, sdk: Sdk?) {
        recordOperand(sample, prefix, sdk)
        if (sdk != null) {
            sample.put(prefix + ".name", sdk.name)
            sample.put(prefix + ".type", sdk.sdkType.name)
            sample.put(prefix + ".home.present", sdk.homePath != null)
            sdk.homePath?.let { sample.put(prefix + ".home", it) }
            val classes = sdk.rootProvider.getUrls(OrderRootType.CLASSES)
            sample.put(prefix + ".declaredClassRootCount", classes.size)
            sample.put(prefix + ".declaredClassRoots", classes.joinToString("\n"))
            sample.put(prefix + ".declaredRootSource", "Sdk.rootProvider.getUrls(CLASSES)")
        }
    }

    private fun recordPsi(sample: DesktopDiagnosticSnapshot, key: String, element: PsiElement?) {
        sample.put(key + ".class", element?.javaClass?.name ?: "<none>")
        sample.put(key + ".name", (element as? PsiNamedElement)?.name ?: "")
        sample.put(key + ".start", element?.textRange?.startOffset ?: -1)
        sample.put(key + ".end", element?.textRange?.endOffset ?: -1)
        sample.put(key + ".file", element?.containingFile?.virtualFile?.path ?: "<none>")
    }

    /** 通用 target 保留真实实现类型；只对 SDK 公开的 PSI target 比较 canonical，不伪造 symbol 的 PSI。 */
    private fun recordTargetPsi(sample: DesktopDiagnosticSnapshot, key: String, target: DocumentationTarget,
                                canonical: PsiElement?, project: Project) {
        val element = (target as? PsiElementDocumentationTarget)?.targetElement
        recordPsi(sample, key + ".psi", element)
        sample.put(key + ".psi.available", element != null)
        sample.put(key + ".canonicalEquivalent", element != null && canonical != null &&
            element.project === project && canonical.project === project &&
            PsiManager.getInstance(project).areElementsEquivalent(element, canonical))
    }
}
