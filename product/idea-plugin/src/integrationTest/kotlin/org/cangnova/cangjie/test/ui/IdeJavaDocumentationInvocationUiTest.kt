package org.cangnova.cangjie.test.ui

import java.awt.event.KeyEvent
import java.io.StringReader
import java.time.Duration
import java.util.Properties
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

/** 真实 Java PSI、pointer 与 popup 的联合验证；保持原夹具正文、声明位测试和 NoDoc 失败判据。 */
@IdeUiTest(reuse = IdeSessionReuse.PER_CLASS, projectPath = "product/idea-plugin/src/integrationTest/testData/ide-ui-framework-smoke")
class IdeJavaDocumentationInvocationUiTest {
    @Test
    fun declarationAndUseHaveTheSameJavaDocumentationTarget(session: IdeTestSession) {
        withEnvironment(session) {
            val source = session.editor.text()
            for (name in listOf("generatedApiValue", "generatedCount")) {
                var declarationTargetStart = -1
                var declarationTargetFile = ""
                for (isUse in listOf(false, true)) {
                    val start = if (isUse) source.lastIndexOf("$name()") else source.indexOf("$name()")
                    assertTrue(start >= 0)
                    val offset = start + name.length / 2
                    session.editor.moveCaretToOffset(offset)
                    session.editor.focus()
                    val values = evidence(session, name + if (isUse) "-use" else "-declaration")
                    assertContext(values, name, offset)
                    assertEquals(if (isUse) "reference" else "declaration", values.getProperty("caret.role"))
                    if (!isUse) {
                        declarationTargetStart = values.getProperty("canonical.start").toInt()
                        declarationTargetFile = values.getProperty("canonical.file")
                    } else {
                        assertEquals(name, values.getProperty("reference.resolved.name"))
                        assertEquals(declarationTargetStart, values.getProperty("reference.resolved.start").toInt())
                        assertEquals(declarationTargetFile, values.getProperty("reference.resolved.file"))
                    }
                    assertEquals(declarationTargetStart, values.getProperty("canonical.start").toInt())
                    assertEquals(declarationTargetFile, values.getProperty("canonical.file"))
                }
            }
        }
    }

    @Test
    fun quickJavaDocUsesCurrentCaretForSuccessiveTargets(session: IdeTestSession) {
        withEnvironment(session) {
            withQuickDocumentationSetting(session, false) {
                val source = session.editor.text()
                for ((step, pair) in listOf("generatedApiValue" to false, "generatedCount" to true,
                    "generatedApiValue" to true, "generatedCount" to false).withIndex()) {
                    val (name, isUse) = pair
                    val start = if (isUse) source.lastIndexOf("$name()") else source.indexOf("$name()")
                    assertTrue(start >= 0)
                    val offset = start + name.length / 2
                    session.editor.moveCaretToOffset(offset)
                    session.editor.focus()
                    assertContext(evidence(session, "action-" + step + "-before"), name, offset)
                    session.editor.invokeAction("QuickJavaDoc")
                    assertPopup(session, name)
                    // 此独立采样来自组件上下文；不把它标成实际 Action event 的 target。
                    assertContext(evidence(session, "action-" + step + "-after"), name, offset)
                    session.keyboard.press(KeyEvent.VK_ESCAPE)
                    session.editor.waitForDocumentationPopupHidden(Duration.ofSeconds(5))
                }
            }
        }
    }

    @Test
    fun hoverAtJavaUseShowsFullDocumentationAfterRealEditorEvents(session: IdeTestSession) {
        withEnvironment(session) {
            withQuickDocumentationSetting(session, true) {
                val name = "generatedApiValue"
                val start = session.editor.text().lastIndexOf("$name()")
                assertTrue(start >= 0)
                val offset = start + name.length / 2
                session.editor.moveCaretToOffset(offset)
                session.editor.focus()
                assertContext(evidence(session, "hover-before"), name, offset)
                repeat(2) { step ->
                    session.editor.hoverAtCaret()
                    assertEquals(offset, session.editor.state().caretOffset)
                    assertPopup(session, name)
                    assertContext(evidence(session, "hover-" + step + "-after"), name, offset)
                    session.keyboard.press(KeyEvent.VK_ESCAPE)
                    session.editor.waitForDocumentationPopupHidden(Duration.ofSeconds(5))
                    session.editor.movePointerAwayFromEditor()
                }
            }
        }
    }

    @Test
    fun javaEnvironmentRestoresSdkAndAllowsAnotherPreparation(session: IdeTestSession) {
        var previousOwnedName: String? = null
        repeat(2) {
            val restored = withEnvironment(session) {
                val first = decode(session.hooks.invoke("prepare-java-documentation-environment", ""))
                val second = decode(session.hooks.invoke("prepare-java-documentation-environment", ""))
                val ownedName = first.getProperty("sdk.name")
                assertEquals(ownedName, second.getProperty("sdk.name"))
                if (previousOwnedName != null) assertNotEquals(previousOwnedName, ownedName)
                previousOwnedName = ownedName
            }
            assertEquals(previousOwnedName, restored.getProperty("sdk.retired.name"))
            assertEquals("false", restored.getProperty("sdk.retired.registered"))
            assertEquals("true", restored.getProperty("sdk.stateReleased"))
            assertEquals(restored.getProperty("sdk.previous.name"), restored.getProperty("sdk.current.name"))
            assertEquals(restored.getProperty("sdk.previous.type"), restored.getProperty("sdk.current.type"))
        }
    }

    /** 夹具后处理异常作为 suppressed 保留；不依赖进程退出才归还 live project 的 SDK。 */
    private fun withEnvironment(session: IdeTestSession, block: () -> Unit): Properties {
        session.editor.openFile("FrameworkDocumentationSmoke.java", listOf("FrameworkDocumentationSmoke"))
        val environment = decode(session.hooks.invoke("prepare-java-documentation-environment", ""))
        var primary: Throwable? = null
        var restored: Properties? = null
        try {
            assertEquals("JavaSDK", environment.getProperty("sdk.type"))
            assertEquals("JAVA", environment.getProperty("file.language"))
            assertTrue(environment.getProperty("sdk.classRoots").isNotBlank())
            assertEquals("0", environment.getProperty("diagnostic.failureOperations"))
            session.waits.until("real Java project analysis completes", Duration.ofSeconds(20)) {
                !session.editor.isCodeAnalysisRunning()
            }
            block()
        } catch (failure: Throwable) {
            primary = failure
            throw failure
        } finally {
            try {
                restored = decode(session.hooks.invoke("prepare-java-documentation-environment", "restore"))
            } catch (cleanup: Throwable) {
                if (primary == null) throw cleanup
                if (cleanup !== primary) primary.addSuppressed(cleanup)
            }
        }
        return checkNotNull(restored)
    }

    private fun withQuickDocumentationSetting(session: IdeTestSession, enabled: Boolean, block: () -> Unit) {
        val previous = session.editor.isQuickDocumentationOnMouseOverEnabled()
        var primary: Throwable? = null
        try {
            session.editor.setQuickDocumentationOnMouseOver(enabled)
            block()
        } catch (failure: Throwable) {
            primary = failure
            throw failure
        } finally {
            try {
                assertEquals(previous, session.editor.setQuickDocumentationOnMouseOver(previous))
            } catch (cleanup: Throwable) {
                if (primary == null) throw cleanup
                if (cleanup !== primary) primary.addSuppressed(cleanup)
            }
        }
    }

    private fun evidence(session: IdeTestSession, name: String): Properties =
        session.diagnostics.captureDocumentationInvocation(name)

    private fun assertContext(values: Properties, name: String, offset: Int) {
        assertEquals("0", values.getProperty("diagnostic.failureOperations"), values.toString())
        assertEquals("JAVA", values.getProperty("file.language"))
        assertEquals(offset.toString(), values.getProperty("caret.offset"))
        assertEquals(offset.toString(), values.getProperty("context.caretOffset"))
        for (key in listOf("context.projectMatches", "context.editorMatches", "context.fileMatches",
            "context.targets.present", "context.stable")) {
            assertEquals("true", values.getProperty(key), values.toString())
        }
        assertEquals(name, values.getProperty("canonical.name"))
        for (prefix in listOf("service", "context")) {
            assertEquals("1", values.getProperty(prefix + ".targetCount"), values.toString())
            val key = prefix + ".target.0"
            assertEquals("true", values.getProperty(key + ".canonicalEquivalent"), values.toString())
            assertEquals("true", values.getProperty(key + ".restored.present"))
            assertEquals("true", values.getProperty(key + ".restored.canonicalEquivalent"), values.toString())
            assertEquals(values.getProperty("canonical.file"), values.getProperty(key + ".psi.file"))
            assertEquals(values.getProperty("canonical.start"), values.getProperty(key + ".psi.start"))
            assertEquals(values.getProperty("canonical.end"), values.getProperty(key + ".psi.end"))
            assertEquals("true", values.getProperty(key + ".hint.present"))
            assertTrue(values.getProperty(key + ".hint").contains(name))
            assertEquals("true", values.getProperty(key + ".full.present"))
            assertTrue(values.getProperty(key + ".full.html").contains("$name documentation marker."),
                prefix + " must compute the actual fixture JavaDoc; " + values)
        }
    }

    private fun assertPopup(session: IdeTestSession, name: String) {
        val popup = session.editor.waitForDocumentationPopupContent(Duration.ofSeconds(20)) {
            it.text.contains("$name documentation marker.") || it.html.contains("$name documentation marker.")
        }
        assertTrue(popup.text.contains(name) || popup.html.contains(name))
        assertFalse(popup.text.contains("No documentation found."))
        assertFalse(popup.html.contains("No documentation found."))
    }

    private fun decode(encoded: String): Properties = Properties().apply {
        StringReader(encoded).use { load(it) }
    }
}
