package org.cangnova.cangjie.test.ui

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.event.KeyEvent
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.Base64

/** 从真实声明光标与使用光标核验模式叶子的文档、导航和搜索。 */
@IdeUiTest(startupTimeoutSeconds = 300)
class CangJiePatternBindingUiTest {
    @Test
    fun tupleAndEnumLeavesRetainDocumentationAndNavigation(session: IdeTestSession) {
        openSourcePatternFixture(session)
        session.editor.setQuickDocumentationOnMouseOver(true)
        val source = session.editor.text()

        val bindings = listOf(
            "tupleCount" to "Int64",
            "tupleLabel" to "String",
            "payloadCount" to "Int64",
        )
        for ((name, type) in bindings) {
            val otherNames = bindings.map { it.first }.filter { it != name }
            val declarationOffset = source.indexOf(name)
            val usageOffset = source.lastIndexOf(name)
            assertTrue(declarationOffset >= 0 && usageOffset > declarationOffset)

            for (offset in listOf(declarationOffset, usageOffset)) {
                session.editor.moveCaretToOffset(offset + name.length / 2)
                session.editor.hoverAtCaret()
                assertBindingDocumentation(session, name, type, otherNames, "$name-$offset-hover")
                closeDocumentation(session)

                session.editor.focus()
                session.editor.invokeAction("QuickJavaDoc")
                assertBindingDocumentation(session, name, type, otherNames, "$name-$offset-action")
                closeDocumentation(session)
            }

            session.editor.focus()
            session.editor.moveCaretToOffset(usageOffset + name.length / 2)
            session.editor.invokeAction("GotoDeclaration")
            session.waits.until("navigate to $name declaration", Duration.ofSeconds(20)) {
                val state = session.editor.state()
                state.filePath.endsWith("main.cj") &&
                    state.caretOffset in declarationOffset until declarationOffset + name.length
            }
            assertEquals(source, session.editor.text())
            session.diagnostics.captureUiHierarchy("$name-declaration-navigation")
        }
    }

    /** 从源码声明光标运行 Find Usages，并核对同名局部变量不进入搜索结果。 */
    @Test
    fun sourceTupleFindUsagesExcludesShadowedBinding(session: IdeTestSession) {
        openSourcePatternFixture(session)
        val source = session.editor.text()
        session.editor.moveCaretToOffset(source.indexOf("tupleCount") + "tupleCount".length / 2)
        assertFindUsages(
            session, source, listOf("tupleCount"),
            listOf("println(tupleCount)", "println(tupleCount + 1)"),
            "source-tuple-find-usages",
        )
    }

    private fun openSourcePatternFixture(session: IdeTestSession) {
        val fixture = session.project.createCangJieFixture("pattern_ui")
        fixture.writeFile("src/main.cj", """
            package pattern_ui

            let (tupleCount, tupleLabel) = (9, "tuple")

            func show(value: ?Int64): Unit {
                match (value) {
                    case Some(payloadCount) => println(payloadCount)
                    case None => ()
                }
            }

            func shadow(): Int64 {
                let tupleCount: Int64 = 100
                return tupleCount
            }

            main(): Int64 {
                println(tupleCount)
                println(tupleCount + 1)
                println(tupleLabel)
                show(Some(12))
                return shadow()
            }
        """.trimIndent() + "\n")
        fixture.open()
        session.editor.openFile("src/main.cj")
    }

    /** 复用官方 CJO，核验两个 import alias 共同导航、渲染并搜索同一个二进制叶子。 */
    @Test
    fun binaryAliasesRetainDocumentationNavigationAndUsages(session: IdeTestSession) {
        val fixture = session.project.createCangJieFixture("binary_pattern_ui")
        val binaryName = "goal.patterns.library.cjo"
        val stdlib = Path.of(checkNotNull(System.getProperty("cangjie.ui.test.stdlib.dir")))
        val binaryFixture = stdlib.parent.parent.resolve("cjo-wire/$binaryName.b64")
        val bytes = Base64.getDecoder().decode(Files.readString(binaryFixture, Charsets.UTF_8).trim())
        val fixtureModuleDirectory = Files.walk(fixture.root.resolve(".ui-sdk/modules")).use { files ->
            files.filter { it.fileName.toString() == "std.cjo" }.toList().single().parent
        }
        Files.write(fixtureModuleDirectory.resolve(binaryName), bytes)
        fixture.writeFile("src/main.cj", """
            package binary_pattern_ui

            import goal.patterns.library.firstGlobal as firstAlias
            import goal.patterns.library.firstGlobal as secondAlias

            func shadow(): Int64 {
                let firstAlias: Int64 = 100
                return firstAlias
            }

            main(): Int64 {
                println(firstAlias)
                println(secondAlias)
                println(shadow())
                return 0
            }
        """.trimIndent() + "\n")
        fixture.open(installedSdkHome = null)
        session.editor.openFile("src/main.cj")
        session.editor.setQuickDocumentationOnMouseOver(true)
        val source = session.editor.text()
        val otherNames = listOf("secondGlobal", "globalLimit")

        for (alias in listOf("firstAlias", "secondAlias")) {
            session.editor.openFile("src/main.cj")
            val usageOffset = source.indexOf("println($alias)") + "println(".length
            session.editor.moveCaretToOffset(usageOffset + alias.length / 2)
            session.editor.hoverAtCaret()
            assertBindingDocumentation(session, "firstGlobal", "Int64", otherNames, "$alias-use-hover")
            closeDocumentation(session)
            session.editor.focus()
            session.editor.invokeAction("QuickJavaDoc")
            assertBindingDocumentation(session, "firstGlobal", "Int64", otherNames, "$alias-use-action")
            closeDocumentation(session)

            session.editor.focus()
            session.editor.invokeAction("GotoDeclaration")
            session.waits.until("navigate $alias to official CJO", Duration.ofSeconds(20)) {
                session.editor.state().filePath.endsWith(binaryName)
            }
            val decompiled = session.editor.text()
            val state = session.editor.state()
            assertEquals("firstGlobal", decompiled.substring(state.caretOffset).takeWhile {
                it.isLetterOrDigit() || it == '_'
            })
            session.diagnostics.captureUiHierarchy("$alias-binary-navigation")
            session.editor.hoverAtCaret()
            assertBindingDocumentation(session, "firstGlobal", "Int64", otherNames, "$alias-binary-hover")
            closeDocumentation(session)
        }

        session.editor.focus()
        assertFindUsages(
            session, source, listOf("firstAlias", "secondAlias"),
            listOf(
                "import goal.patterns.library.firstGlobal as firstAlias",
                "import goal.patterns.library.firstGlobal as secondAlias",
                "println(firstAlias)",
                "println(secondAlias)",
            ),
            "binary-alias-find-usages",
        )
    }

    /** 只核对搜索树的结果行，避免编辑器预览中的同名文本干扰断言。 */
    private fun assertFindUsages(
        session: IdeTestSession,
        source: String,
        names: List<String>,
        expectedUses: List<String>,
        evidenceName: String,
    ) {
        val sourceLines = source.lines()
        val expectedUsageLines = expectedUses.map { expected -> sourceLines.indexOfFirst { it.trim() == expected } + 1 }
        assertTrue(expectedUsageLines.all { it > 0 })
        // 平台在索引期间会拒绝 FindUsages 并弹出提示，触发前需等待项目进入 smart mode。
        session.project.waitForSmartMode()
        session.editor.invokeAction("FindUsages")
        val usages = session.ui.toolWindow("Find")
        usages.waitForVisible(Duration.ofSeconds(30))
        // 搜索树还包含显示绑定名称的标题行。只有带源码行号的节点才是实际使用位置。
        val usageLinePrefix = Regex("^\\s*(\\d+)\\s+")
        var resultRows = emptyList<String>()
        try {
            session.waits.until("exact Find Usages rows for ${names.joinToString()}", Duration.ofSeconds(30)) {
                resultRows = usages.treePaths().map { it.last() }.filter { row -> names.any(row::contains) }
                val actualLines = resultRows.mapNotNull { row -> usageLinePrefix.find(row)?.groupValues?.get(1)?.toInt() }
                actualLines.sorted() == expectedUsageLines.sorted()
            }
        } catch (failure: AssertionError) {
            throw AssertionError("Expected usage source lines $expectedUsageLines; actual tree rows=$resultRows", failure)
        }
        session.diagnostics.captureUiHierarchy(evidenceName)
    }

    /** 文档正文必须同时包含当前叶子名字与其独立类型。 */
    private fun assertBindingDocumentation(
        session: IdeTestSession,
        name: String,
        type: String,
        otherNames: List<String>,
        evidenceName: String,
    ) {
        try {
            session.editor.waitForDocumentationPopupContent(Duration.ofSeconds(20)) {
                val content = "${it.text}\n${it.html}"
                content.contains(name) && content.contains(type) && otherNames.none(content::contains)
            }
        } catch (failure: AssertionError) {
            session.diagnostics.captureDocumentationFailure(evidenceName, failure)
            throw failure
        }
        // 保存实际弹窗的 Swing DOM；声明位、使用位和触发方式各自拥有验收证据。
        session.diagnostics.captureUiHierarchy(evidenceName)
    }

    private fun closeDocumentation(session: IdeTestSession) {
        session.keyboard.press(KeyEvent.VK_ESCAPE)
        session.editor.waitForDocumentationPopupHidden()
        session.editor.movePointerAwayFromEditor()
    }
}
