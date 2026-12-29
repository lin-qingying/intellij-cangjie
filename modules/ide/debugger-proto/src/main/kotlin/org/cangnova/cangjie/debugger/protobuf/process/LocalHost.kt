/*
 * Copyright 2025 LinQingYing. and contributors.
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
 *
 * The use of this source code is governed by the Apache License 2.0,
 * which allows users to freely use, modify, and distribute the code,
 * provided they adhere to the terms of the license.
 *
 * The software is provided "as-is", and the authors are not responsible for
 * any damages or issues arising from its use.
 *
 */

package org.cangnova.cangjie.debugger.protobuf.process

import com.intellij.execution.ExecutionException
import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.process.*


import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.util.SystemInfo
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.registry.Registry
import com.intellij.util.Alarm
import com.intellij.util.io.BaseOutputReader.Options
import com.intellij.util.system.OS
import org.cangnova.cangjie.debugger.protobuf.messages.ProtoDebuggerBundle

import org.cangnova.cangjie.debugger.protobuf.pty.NamedPipe
import org.cangnova.cangjie.debugger.protobuf.util.sudo
import org.cangnova.cangjie.debugger.protobuf.util.sudoCommand


import java.io.File
import java.io.IOException
import java.nio.file.Path
import java.nio.file.Paths


/**
 * 本地主机实现
 *
 * 在本地机器上执行所有操作的 HostMachine 实现
 */
object LocalHost : HostMachine {

    private val LOG = Logger.getInstance(LocalHost::class.java)
    private const val SUDO_KILL_DELAY_MS = 1000

    // ==================== 主机特性 ====================

    override val isRemote: Boolean = false
    override val hasRemoteFS: Boolean = false
    override val os: OS = currentOS
    override val hostId: String = "__localhost__"

    // ==================== 进程管理 ====================

    override fun createProcessBuilder(): ProcessBuilder = object : ProcessBuilder() {
        override fun build(
            cmd: GeneralCommandLine,
            parameters: Parameters
        ): BaseProcessHandler<*> {
            // Note: External console support temporarily disabled due to internal API usage
            // TODO: Find public API alternative for WinRunnerMediator.withExternalConsole

            val handler = when {
                parameters.isElevated -> createElevatedProcessHandler(cmd)
                else -> createStandardProcessHandler(cmd, parameters)
            }

            // 设置 PTY 标志
            if (handler is OSProcessHandler) {
                RunProcessUtil.setHasPty(handler, parameters.isPty)
            }

            return handler
        }


        private fun createStandardProcessHandler(
            cmd: GeneralCommandLine,
            params: ProcessBuilder.Parameters
        ): BaseProcessHandler<*> = when {
            params.isEmulateTerminal -> TerminalEmulatorHandler(cmd)
            params.isColored -> ColoredHandler(cmd, params)
            params.isCapturedOutput -> CapturingHandler(cmd, params)
            else -> StandardHandler(cmd, params)
        }

        private fun createElevatedProcessHandler(cmd: GeneralCommandLine): BaseProcessHandler<*> {
            return if (Registry.`is`("cidr.elevation.daemon.enabled", true)) {
                ElevationService.getInstance().createProcessHandler(cmd)
            } else {
                createSudoProcessHandler(cmd)
            }
        }

        private fun createSudoProcessHandler(cmd: GeneralCommandLine): OSProcessHandler {
            val sudoCmd = try {
                sudoCommand(cmd, ProtoDebuggerBundle.message("proto.sudo.prompt"))
            } catch (e: IOException) {
                throw ExecutionException(
                    ProtoDebuggerBundle.message("proto.sudo.error", cmd),
                    e
                )
            }

            return when {
                SystemInfo.isWindows -> OSProcessHandler(sudoCmd)
                else -> SudoProcessHandler(sudoCmd)
            }
        }
    }

    override fun destroyProcess(handler: BaseProcessHandler<*>) {
        handler.destroyProcess()
    }

    override fun killProcessTree(handler: BaseProcessHandler<*>) {
        OSProcessUtil.killProcessTree(handler.process)
    }

    override fun getProcessList(): List<ProcessInfo> =
        OSProcessUtil.getProcessList().toList()

    override fun sendSignal(signal: Int, message: String): Int {
        require(os != OS.Windows) {
            "Not supported for Windows OS, use winbreak instead"
        }
        require(signal > 0) { "进程 ID 必须为正数，禁止通过进程组发送信号：$signal" }
        // POSIX kill 接受系统的完整信号名称集合；通过公开进程 API 调用，不复制各系统信号数字表。
        val output = CapturingProcessHandler(
            GeneralCommandLine("/bin/kill", "-s", message.removePrefix("SIG"), signal.toString()),
        ).runProcess()
        // 保留原接口的 libc kill 返回约定：成功为 0，失败为 -1。
        return if (output.exitCode == 0) 0 else -1
    }

    // ==================== 文件系统操作 ====================

    override fun getPath(first: String, vararg more: String): Path =
        Paths.get(first, *more)

    override fun toCanonicalPath(paths: List<String>, resolveSymlink: Boolean): Array<String> =
        paths.map { FileUtil.toCanonicalPath(it, resolveSymlink) }.toTypedArray()

    override fun getTempDirectory(): Path =
        Paths.get(FileUtil.getTempDirectory())

    override fun createTempDirectory(prefix: String, suffix: String?): Path =
        FileUtil.createTempDirectory(prefix, suffix).toPath()

    override fun openNamedPipe(): NamedPipe {
        throw UnsupportedOperationException("Named pipes not supported on local host")
    }

    override fun resolvePath(path: Path): File = path.toFile()

    override fun resolvePath(file: File): File = file

    override fun resolveAndCache(paths: List<String>): List<String> = paths

    override fun waitForFilesSync() {
        ApplicationManager.getApplication().assertIsNonDispatchThread()
    }


    // ==================== 进程处理器实现 ====================

    /**
     * 标准进程处理器
     */
    private class StandardHandler(
        cmd: GeneralCommandLine,
        private val params: ProcessBuilder.Parameters
    ) : OSProcessHandler(cmd) {

        override fun readerOptions(): Options =
            buildReaderOptions(params, super.readerOptions())
    }

    /**
     * 捕获输出的进程处理器
     */
    private class CapturingHandler(
        cmd: GeneralCommandLine,
        private val params: ProcessBuilder.Parameters
    ) : CapturingProcessHandler(cmd) {

        override fun readerOptions(): Options =
            buildReaderOptions(params, super.readerOptions())
    }

    /**
     * 彩色输出的进程处理器
     */
    private class ColoredHandler(
        cmd: GeneralCommandLine,
        private val params: ProcessBuilder.Parameters
    ) : ColoredProcessHandler(cmd) {

        override fun readerOptions(): Options =
            buildReaderOptions(params, super.readerOptions())
    }

    /**
     * 终端模拟器处理器
     */
    private class TerminalEmulatorHandler(
        cmd: GeneralCommandLine
    ) : OSProcessHandler(cmd) {

        override fun readerOptions(): Options =
            Options.forTerminalPtyProcess()
    }

    /**
     * Sudo 进程处理器
     *
     * 处理需要提升权限的进程，支持延迟 sudo terminate
     */
    private class SudoProcessHandler(
        cmd: GeneralCommandLine
    ) : KillableProcessHandler(cmd) {

        private val sudoKillAlarm = Alarm()

        override fun doDestroyProcess() {
            scheduleSudoKill()
            super.doDestroyProcess()
        }

        override fun killProcess() {
            scheduleSudoKill()
            super.killProcess()
        }

        override fun onOSProcessTerminated(exitCode: Int) {
            sudoKillAlarm.cancelAllRequests()
            super.onOSProcessTerminated(exitCode)
        }

        private fun scheduleSudoKill() {
            sudoKillAlarm.addRequest(
                { runSudoKill(process) },
                SUDO_KILL_DELAY_MS,
                ModalityState.any()
            )
        }

        private fun runSudoKill(process: Process) {
            if (!process.isAlive) return

            try {
                val killCmd = GeneralCommandLine("terminate", process.pid().toString())
                sudo(killCmd, ProtoDebuggerBundle.message("proto.sudo.prompt"))
            } catch (e: IOException) {
                LOG.error("Failed to terminate process ${process.pid()}", e)
            }
        }
    }

    // ==================== 辅助函数 ====================

    /**
     * 构建读取器选项
     */
    private fun buildReaderOptions(params: ProcessBuilder.Parameters, base: Options): Options {
        var options = base

        if (params.isPty) {
            options = Options.forTerminalPtyProcess()
        }

//        if (params.isSplitToLines) {
//            options = options.withSeparateOutputForStderr(true)
//        }

        return options
    }
}
