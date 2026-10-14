/*
 * Copyright 2026 LinQingYing. and contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package org.cangnova.cangjie.debugger.runconfig

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.executors.DefaultDebugExecutor
import com.intellij.execution.runners.ExecutionEnvironmentBuilder
import com.intellij.execution.ui.ConsoleViewContentType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.execution.RunManager
import com.intellij.xdebugger.XDebugProcess
import com.intellij.xdebugger.XDebugProcessStarter
import com.intellij.xdebugger.XDebugSession
import com.intellij.xdebugger.XDebugSessionListener
import com.intellij.xdebugger.XDebuggerManager
import org.cangnova.cangjie.debugger.RunParameters
import org.cangnova.cangjie.debugger.dap.provider.DapDebuggerProvider
import org.cangnova.cangjie.debugger.dap.ui.DapDebugProcess
import org.cangnova.cangjie.debugger.macro.MacroDebugSessionLauncher
import org.cangnova.cangjie.debugger.macro.MacroDebugOutputSink
import org.cangnova.cangjie.run.CangJieProgramRunConfiguration
import org.cangnova.cangjie.run.CangJieProgramRunConfigurationType
import java.nio.file.Path

/** 由运行配置模块创建真实 IntelliJ 执行环境，并在宏调用前等待 DAP attach 完成。 */
class DapMacroDebugSessionLauncher : MacroDebugSessionLauncher {
    override suspend fun attachToMacroProcess(
        project: Project,
        processId: Long,
        executable: Path,
        workingDirectory: Path,
        onSessionStopped: () -> Unit,
    ): MacroDebugOutputSink {
        DapDebuggerProvider.ensureReady().getOrElse { throw it }
        val executor = DefaultDebugExecutor.getDebugExecutorInstance()
        var macroDebugProcess: DapDebugProcess? = null
        var createdSession: XDebugSession? = null
        ApplicationManager.getApplication().invokeAndWait {
            val settings = RunManager.getInstance(project).createConfiguration(
                "Debug CangJie Macro Function",
                CangJieProgramRunConfigurationType.instance.factory,
            )
            val configuration = settings.configuration as CangJieProgramRunConfiguration
            val environment = ExecutionEnvironmentBuilder.create(executor, configuration).build()
            createdSession = XDebuggerManager.getInstance(project).startSession(
                environment,
                object : XDebugProcessStarter() {
                    override fun start(session: XDebugSession): XDebugProcess {
                        session.addSessionListener(object : XDebugSessionListener {
                            override fun sessionStopped() = onSessionStopped()
                        })
                        val runParameters = RunParameters(
                            program = executable.fileName.toString(),
                            runExecutable = GeneralCommandLine().apply {
                                exePath = executable.toString()
                                workDirectory = workingDirectory.toFile()
                                this.environment.putAll(DapDebuggerProvider.getEnvironmentVariables(project))
                            },
                            state = null,
                            debuggerProvider = DapDebuggerProvider,
                            attachProcessId = processId,
                        )
                        return DapDebugProcess(runParameters, session).also {
                            macroDebugProcess = it
                            it.startInitialization()
                        }
                    }
                },
            )
        }
        val session = checkNotNull(createdSession) { "IntelliJ 未创建宏函数调试会话" }
        try {
            checkNotNull(macroDebugProcess) { "DAP 宏调试进程未创建" }.awaitConfigurationDone()
        } catch (failure: Throwable) {
            ApplicationManager.getApplication().invokeLater { session.stop() }
            throw failure
        }
        return MacroDebugOutputSink { output ->
            ApplicationManager.getApplication().invokeLater {
                if (!project.isDisposed) {
                    session.consoleView?.print(output, ConsoleViewContentType.NORMAL_OUTPUT)
                }
            }
        }
    }
}
