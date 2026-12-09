package org.cangnova.build.intellij

import org.gradle.api.Action
import org.gradle.api.Task
import org.jetbrains.intellij.platform.gradle.tasks.TestIdeUiTask

/** 从测试任务本身读取已解析的平台路径；执行状态不引用项目或构建脚本。 */
class BindIdeUiPathAction : Action<Task> {
    override fun execute(task: Task) {
        val uiTask = task as TestIdeUiTask
        uiTask.systemProperty("cangjie.ui.test.ide.path", uiTask.platformPath.toString())
    }
}
