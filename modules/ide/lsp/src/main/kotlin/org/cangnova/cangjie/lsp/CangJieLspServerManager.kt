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
 *
 * The use of this source code is governed by the Apache License 2.0,
 * which allows users to freely use, modify, and distribute the code,
 * provided they adhere to the terms of the license.
 *
 * The software is provided "as-is", and the authors are not responsible for
 * any damages or issues arising from its use.
 *
 */

package org.cangnova.cangjie.lsp

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.execution.ExecutionException
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.components.Service
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.SystemInfo
import com.intellij.util.io.systemIndependentPath
import org.cangnova.cangjie.toolchain.api.CjProjectSdkConfig
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * 仓颉语言 LSP 服务器管理器
 * 负责配置和启动 LSP 服务器进程
 */
@Service(Service.Level.PROJECT)
class CangJieLspServerManager(private val project: Project) {

    companion object {
        private const val OFFICIAL_LSP_SERVER_NAME: String = "LSPServer"
        private const val SDK_LSP_DIRECTORY: String = "tools/bin"
        private const val LOG_DIR: String = ".idea/log"
        private const val NOTIFICATION_GROUP: String = "CangJie LSP"

        fun getInstance(project: Project): CangJieLspServerManager {
            return project.getService(CangJieLspServerManager::class.java)
        }
    }

    /**
     * 创建日志目录
     */
    private fun ensureLogDirectory(): Path {
        val basePath = project.basePath
            ?: throw IllegalStateException("项目缺少基础路径（basePath），无法创建 LSP 日志目录")
        val logPath = Paths.get(basePath, LOG_DIR)
        if (!Files.exists(logPath)) {
            Files.createDirectories(logPath)
        }
        return logPath
    }

    /** 官方服务器随仓颉 SDK 发布，并依赖 SDK 中的工具和运行时库。 */
    private fun getOfficialLspServerPath(): Path {
        val sdk = CjProjectSdkConfig.getInstance(project).getProjectSdk()
            ?: throw IllegalStateException("项目未配置仓颉 SDK")
        val executableName = if (SystemInfo.isWindows) "$OFFICIAL_LSP_SERVER_NAME.exe" else OFFICIAL_LSP_SERVER_NAME
        val serverPath = Paths.get(sdk.homePath.systemIndependentPath, SDK_LSP_DIRECTORY, executableName)
        check(Files.isRegularFile(serverPath)) {
            "仓颉 SDK 中缺少官方语言服务器：$serverPath"
        }
        return serverPath
    }

    /** 启动 SDK 内的官方仓颉 LSPServer，并保留其所需的 SDK 环境。 */
    fun getCommandLine(): GeneralCommandLine {
        return try {
            val logPath = ensureLogDirectory()
            val sdk = checkNotNull(CjProjectSdkConfig.getInstance(project).getProjectSdk())
            val serverPath = getOfficialLspServerPath()

            GeneralCommandLine().apply {
                withParentEnvironmentType(GeneralCommandLine.ParentEnvironmentType.CONSOLE)
                withCharset(Charsets.UTF_8)
                exePath = serverPath.toString()
                addParameter("--enable-log=true")
                addParameter("--log-path=${logPath.toAbsolutePath()}")
                setWorkDirectory(sdk.homePath.systemIndependentPath)
                withEnvironment(sdk.getEnvironment())
            }
        } catch (failure: Exception) {
            reportStartupFailure("官方仓颉 LSPServer 无法启动。", failure)
            throw ExecutionException("官方仓颉 LSPServer 无法启动。", failure)
        }
    }

    /** 启动失败时保留 LSP 选择，并向用户显示具体原因。 */
    fun reportStartupFailure(message: String, cause: Throwable? = null) {
        NotificationGroupManager.getInstance()
            .getNotificationGroup(NOTIFICATION_GROUP)
            .createNotification(
                "仓颉 LSP 启动失败",
                cause?.message?.takeIf(String::isNotBlank) ?: message,
                NotificationType.ERROR,
            )
            .notify(project)
    }
}

/**
 * 扩展函数:替换路径分隔符为系统特定格式
 */
fun String.replacePathBySystem(): String {
    return if (SystemInfo.isWindows) {
        this.replace("/", "\\")
    } else {
        this
    }
}
