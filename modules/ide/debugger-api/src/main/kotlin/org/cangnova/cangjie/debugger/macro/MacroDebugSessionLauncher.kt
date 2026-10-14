/*
 * Copyright 2026 LinQingYing. and contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package org.cangnova.cangjie.debugger.macro

import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project
import java.nio.file.Path

/**
 * 将宏作者调试请求交给具体调试器模块，避免宏 IDE 模块直接依赖 DAP 实现。
 *
 * 实现必须在返回前完成 attach 与 configurationDone；这样调用方可以在调试断点已注册后
 * 再向 LSPMacroServer 发送宏调用。调试会话停止时必须调用 [onSessionStopped]。
 */
interface MacroDebugSessionLauncher {
    suspend fun attachToMacroProcess(
        project: Project,
        processId: Long,
        executable: Path,
        workingDirectory: Path,
        onSessionStopped: () -> Unit,
    ): MacroDebugOutputSink

    companion object {
        val EP_NAME: ExtensionPointName<MacroDebugSessionLauncher> =
            ExtensionPointName.create("org.cangnova.cangjie.macroDebugSessionLauncher")
    }
}

/** 将宏服务进程中宏函数写入 stdout 的日志显示到当前调试会话。 */
fun interface MacroDebugOutputSink {
    fun publish(output: String)
}
