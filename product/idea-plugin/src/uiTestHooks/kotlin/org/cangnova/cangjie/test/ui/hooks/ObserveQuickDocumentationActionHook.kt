package org.cangnova.cangjie.test.ui.hooks

import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.ex.AnActionListener
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.Disposable
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.event.EditorMouseEvent
import com.intellij.openapi.editor.event.EditorMouseMotionListener
import com.intellij.openapi.editor.impl.EditorMouseHoverPopupControl
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.util.Disposer
import org.cangnova.cangjie.test.ui.common.DesktopDiagnosticSnapshot

/** 观察真实 QuickJavaDoc 动作和编辑器鼠标事件，文档求值仍由平台执行。 */
class ObserveQuickDocumentationActionHook : UiTestHook {
    override val id: String = "observe-quick-documentation-action"

    override fun invoke(payload: String): String {
        ApplicationManager.getApplication().invokeAndWait {
            when (payload) {
                "arm" -> QuickDocumentationActionObservation.arm()
                "disarm" -> QuickDocumentationActionObservation.disarm()
                else -> error("Unknown Quick Documentation observation operation: $payload")
            }
        }
        return payload
    }
}

internal object QuickDocumentationActionObservation {
    private data class MouseMotion(val editor: Editor, val values: Map<String, String>)

    private var lifetime: Disposable? = null
    @Volatile private var latest: Map<String, String>? = null
    @Volatile private var latestMotion: MouseMotion? = null

    fun arm() {
        check(lifetime == null)
        val disposable = Disposer.newDisposable("Quick Documentation input observation")
        lifetime = disposable
        latest = null
        latestMotion = null
        EditorFactory.getInstance().eventMulticaster.addEditorMouseMotionListener(object : EditorMouseMotionListener {
            override fun mouseMoved(event: EditorMouseEvent) {
                val editor = event.editor
                val project = editor.project ?: return
                if (editor.isDisposed) return
                latestMotion = MouseMotion(editor, mapOf(
                    "offset" to event.offset.toString(),
                    "area" to event.area.toString(),
                    "overText" to event.isOverText.toString(),
                    "collapsedFold" to (event.collapsedFoldRegion != null).toString(),
                    "eventMillis" to event.mouseEvent.`when`.toString(),
                    "consumed" to event.mouseEvent.isConsumed.toString(),
                    "editor.focusOwner" to editor.contentComponent.isFocusOwner.toString(),
                    "editor.popupsDisabled" to EditorMouseHoverPopupControl.arePopupsDisabled(editor).toString(),
                    "project.smart" to (!DumbService.isDumb(project)).toString(),
                    "quickDoc.enabled" to UiTestEnvironmentSettings.quickDocumentation().toString(),
                ))
            }
        }, disposable)
        ApplicationManager.getApplication().messageBus.connect(disposable).also { bus ->
            bus.subscribe(AnActionListener.TOPIC, object : AnActionListener {
                override fun beforeActionPerformed(action: AnAction, event: AnActionEvent) {
                    if (ActionManager.getInstance().getId(action) != "QuickJavaDoc") return
                    latest = runCatching {
                        val context = event.dataContext
                        val editor = CommonDataKeys.EDITOR.getData(context)
                        val file = CommonDataKeys.PSI_FILE.getData(context)
                        mapOf(
                            "class" to action.javaClass.name,
                            "place" to event.place,
                            "context" to context.javaClass.name,
                            "editor.present" to (editor != null).toString(),
                            "editor.caretOffset" to (editor?.caretModel?.offset ?: -1).toString(),
                            "editor.focusOwner" to (editor?.contentComponent?.isFocusOwner == true).toString(),
                            "file.path" to file?.virtualFile?.path.orEmpty(),
                            "file.language" to file?.language?.id.orEmpty(),
                        )
                    }.getOrElse { failure -> mapOf("capture.error" to failure.toString()) }
                }
            })
        }
    }

    fun disarm() {
        lifetime?.let(Disposer::dispose)
        lifetime = null
        latest = null
        latestMotion = null
    }

    fun record(sample: DesktopDiagnosticSnapshot, editor: Editor) {
        val values = latest
        sample.put("action.event.observed", values != null)
        values?.forEach { (key, value) -> sample.put("action.event.$key", value) }
        val motion = latestMotion?.takeIf { it.editor === editor }
        sample.put("hover.event.observed", motion != null)
        motion?.values?.forEach { (key, value) -> sample.put("hover.event.$key", value) }
    }
}
