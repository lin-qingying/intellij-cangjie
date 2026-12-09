package org.cangnova.cangjie.test.ui

import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

/** 真实 IDE 中的项目与项目夹具 API。 */
class IdeProject internal constructor(private val session: IdeTestSession) {
    /** 在当前会话沙箱中创建项目夹具；项目目录由会话在关闭时清理。 */
    fun createFixture(name: String = "project"): IdeProjectFixture {
        val fixture = IdeProjectFixture.create(session, name)
        session.own(fixture)
        return fixture
    }

    /** 创建标准 CJPM 工程，使用随仓库提供的真实 CJO 标准库；无需本机编译器即可测试 IDE 分析。 */
    fun createCangJieFixture(name: String = "ui_test"): IdeProjectFixture = createFixture(name).also {
        it.initializeCangJie(name)
    }

    /** 启动同一测试会话并打开指定本地项目；测试 UI 流程时可改用 [IdeUi] 与 [IdeKeyboard]。 */
    fun open(path: String) = open(Path.of(path))

    /** 启动同一测试会话并打开指定本地项目。 */
    fun open(path: Path) {
        val projectPath = path.toAbsolutePath().normalize()
        require(Files.isDirectory(projectPath)) { "IDE project directory does not exist: $projectPath" }
        session.restart(projectPath)
        session.waits.projectOpened()
    }

    /** 等待当前 IDEA 工程结束索引，供依赖索引的真实编辑器操作使用。 */
    fun waitForSmartMode(timeout: Duration = Duration.ofMinutes(2)) {
        val hook = session.driver.service(RemoteUiTestHookService::class)
        session.waits.until("project smart mode", timeout) { hook.isProjectSmart() }
    }

    /** 关闭当前项目并回到 IDEA 欢迎界面。 */
    fun close() {
        session.restart(null)
    }
}
