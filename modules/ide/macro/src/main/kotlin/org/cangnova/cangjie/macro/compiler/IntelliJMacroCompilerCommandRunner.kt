/*
 * Copyright 2026 LinQingYing. and contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.cangnova.cangjie.macro.compiler

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.CapturingProcessHandler
import org.cangnova.cangjie.frontend.pipeline.MacroCompilerCommand
import org.cangnova.cangjie.frontend.pipeline.MacroCompilerCommandResult
import org.cangnova.cangjie.frontend.pipeline.MacroCompilerCommandRunner
import java.nio.charset.StandardCharsets

/**
 * 在 IDEA 宏服务中通过平台进程 API 执行 cjc，并统一收集 stdout、stderr 和退出码。
 *
 * 编译器命令仍由 frontend orchestrator 构造；IDE 侧负责接入宿主进程生命周期，
 * 避免在图形 IDE 进程中直接用 JDK ProcessBuilder 启动控制台编译器。
 */
internal object IntelliJMacroCompilerCommandRunner : MacroCompilerCommandRunner {
    override fun run(command: MacroCompilerCommand): MacroCompilerCommandResult {
        require(command.arguments.isNotEmpty()) { "A macro compiler command must include its executable" }

        val commandLine = GeneralCommandLine().apply {
            exePath = command.arguments.first()
            addParameters(command.arguments.drop(1))
            workDirectory = command.workingDirectory
            charset = StandardCharsets.UTF_8
            environment.putAll(command.environment)
        }
        val output = CapturingProcessHandler(commandLine).runProcess()
        return MacroCompilerCommandResult(
            exitCode = output.exitCode,
            stdout = output.stdout,
            stderr = output.stderr,
        )
    }
}
