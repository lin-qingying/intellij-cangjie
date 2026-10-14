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

package org.cangnova.cangjie.macro.ui

import com.intellij.notification.Notification
import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vfs.VirtualFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.cangnova.cangjie.macro.messages.CangJieMacroBundle
import org.cangnova.cangjie.macro.service.MacroCompilationOptions
import org.cangnova.cangjie.macro.service.MacroCompilationService
import org.cangnova.cangjie.macro.service.MacroExpansionError
import org.cangnova.cangjie.macro.service.MacroExpansionProviderFactory
import org.cangnova.cangjie.macro.service.MacroExpansionService
import org.cangnova.cangjie.macro.service.MacroExpansionSettings
import org.cangnova.cangjie.macro.service.MacroFailureKind
import org.cangnova.cangjie.result.CjResult

/**
 * 宏展开失败的分类诊断与 quick fix（规格 §4：`#20` / `#21`）
 *
 * 一个失败只会产出**一条**通知：标题按 [MacroFailureKind] 分类，正文给出该类的
 * 处置建议，动作区给出这一类真正能点的修复。没有对应修复的类别不给动作——
 * 摆一个点了没用的按钮比不给按钮更糟。
 *
 * 各分类的动作集合：
 *
 * | 分类 | 动作 |
 * |---|---|
 * | 宏包未编译 | 编译宏包、重试 |
 * | 动态库缺失/加载失败 | 编译宏包、切换引擎、重试 |
 * | 宏函数 panic | 重试 |
 * | 执行超时 | 延长超时、切换引擎、重试 |
 * | 引擎不可用 | 切换引擎、重试 |
 * | SDK 未配置 | （无：需要在项目设置里配 SDK，给按钮只会误导） |
 * | 结果解析失败 / 未分类 | 重试 |
 */
object MacroFailureNotification {

    private val logger = Logger.getInstance(MacroFailureNotification::class.java)

    private const val NOTIFICATION_GROUP_ID = "CangJie Macro"

    /** 超时翻倍的上限：10 分钟。超过这个量级已经不是「再等等」能解决的问题。 */
    private const val MAX_TIMEOUT_MS = 10 * 60 * 1000

    /**
     * 报告一次失败。
     *
     * @param project 项目
     * @param error 失败本体（分类取 [MacroExpansionError.failureKind]）
     * @param file 触发失败的源文件（用于缓存失效与重试；可为空）
     * @param retry 重试回调：由调用方给出「重新跑一遍刚才那次展开」的动作
     */
    fun report(
        project: Project,
        error: MacroExpansionError,
        file: VirtualFile? = null,
        retry: (() -> Unit)? = null,
    ) {
        val kind = error.failureKind
        val notification = NotificationGroupManager.getInstance()
            .getNotificationGroup(NOTIFICATION_GROUP_ID)
            .createNotification(
                CangJieMacroBundle.message("macro.failure.title", CangJieMacroBundle.message(kind.titleKey())),
                error.message,
                NotificationType.ERROR
            )

        (error as? MacroExpansionError.ProcessExecutionError)?.stdout
            ?.takeIf(String::isNotBlank)
            ?.let { stdout ->
                notification.addAction(
                    makeAction("macro.failure.action.view.logs") { _, projectArg ->
                        showMacroExecutionLog(projectArg, stdout)
                    }
                )
            }

        val actions = if (error is MacroExpansionError.EngineCapabilityUnavailable) {
            emptyList()
        } else {
            actionsFor(kind)
        }
        for (action in actions) {
            when (action) {
                FailureAction.COMPILE_MACROS -> notification.addAction(
                    makeAction("macro.failure.action.compile.macros") { _, projectArg ->
                        compileMacroPackages(projectArg, file, retry)
                    }
                )

                FailureAction.RETRY -> if (retry != null) {
                    notification.addAction(
                        makeAction("macro.failure.action.retry") { _, _ -> retry() }
                    )
                }

                FailureAction.SWITCH_ENGINE -> notification.addAction(
                    makeAction("macro.failure.action.switch.engine") { _, projectArg ->
                        switchEngine(projectArg)?.let { retry?.invoke() }
                    }
                )

                FailureAction.EXTEND_TIMEOUT -> notification.addAction(
                    makeAction("macro.failure.action.extend.timeout") { _, _ ->
                        extendTimeout()
                        retry?.invoke()
                    }
                )
            }
        }

        notification.notify(project)
    }

    private enum class FailureAction { COMPILE_MACROS, RETRY, SWITCH_ENGINE, EXTEND_TIMEOUT }

    private fun actionsFor(kind: MacroFailureKind): List<FailureAction> = when (kind) {
        MacroFailureKind.MACRO_PACKAGE_NOT_COMPILED ->
            listOf(FailureAction.COMPILE_MACROS, FailureAction.RETRY)

        MacroFailureKind.MACRO_LIB_UNAVAILABLE ->
            listOf(FailureAction.COMPILE_MACROS, FailureAction.SWITCH_ENGINE, FailureAction.RETRY)

        MacroFailureKind.MACRO_PANIC ->
            listOf(FailureAction.RETRY)

        MacroFailureKind.EXECUTION_TIMEOUT ->
            listOf(FailureAction.EXTEND_TIMEOUT, FailureAction.SWITCH_ENGINE, FailureAction.RETRY)

        MacroFailureKind.ENGINE_UNAVAILABLE ->
            listOf(FailureAction.SWITCH_ENGINE, FailureAction.RETRY)

        MacroFailureKind.SDK_NOT_CONFIGURED -> emptyList()

        MacroFailureKind.PARSE_ERROR, MacroFailureKind.UNKNOWN ->
            listOf(FailureAction.RETRY)
    }

    private fun MacroFailureKind.titleKey(): String = when (this) {
        MacroFailureKind.MACRO_PACKAGE_NOT_COMPILED -> "macro.failure.kind.package.not.compiled"
        MacroFailureKind.MACRO_LIB_UNAVAILABLE -> "macro.failure.kind.lib.unavailable"
        MacroFailureKind.MACRO_PANIC -> "macro.failure.kind.panic"
        MacroFailureKind.EXECUTION_TIMEOUT -> "macro.failure.kind.timeout"
        MacroFailureKind.ENGINE_UNAVAILABLE -> "macro.failure.kind.engine.unavailable"
        MacroFailureKind.SDK_NOT_CONFIGURED -> "macro.failure.kind.sdk"
        MacroFailureKind.PARSE_ERROR -> "macro.failure.kind.parse"
        MacroFailureKind.UNKNOWN -> "macro.failure.kind.unknown"
    }

    private fun makeAction(
        textKey: String,
        handler: (AnActionEvent, Project) -> Unit
    ): NotificationAction = object : NotificationAction(CangJieMacroBundle.message(textKey)) {
        override fun actionPerformed(e: AnActionEvent, notification: Notification) {
            val project = e.project ?: return
            notification.expire()
            handler(e, project)
        }
    }

    /**
     * 编译项目内所有宏包，成功后清缓存并重试一次。
     *
     * 用 `forceRecompile = true`：本条失败已经说明「按缓存判断的产物不可用」，
     * 再走一次缓存判定只会得到同样的结论。
     */
    private fun compileMacroPackages(project: Project, file: VirtualFile?, retry: (() -> Unit)?) {
        val service = MacroCompilationService.getInstance(project)
        if (!service.isAvailable()) {
            notifyInfo(project, CangJieMacroBundle.message("macro.failure.compile.unavailable"))
            return
        }

        CoroutineScope(Dispatchers.IO).launch {
            val result = runCatching {
                service.compileAllMacrosInProject(MacroCompilationOptions(forceRecompile = true))
            }.getOrNull()

            val success = result is CjResult.Ok
            if (success) {
                // 编译产物已变，旧展开结果一律不再可信。
                val expansionService = MacroExpansionService.getInstance(project)
                if (file != null) {
                    expansionService.clearCacheForFile(file)
                } else {
                    expansionService.clearCache()
                }
            }

            ApplicationManager.getApplication().invokeLater {
                if (success) {
                    notifyInfo(project, CangJieMacroBundle.message("macro.failure.compile.succeeded"))
                    retry?.invoke()
                } else {
                    notifyInfo(project, CangJieMacroBundle.message("macro.failure.compile.failed"))
                }
            }
        }
    }

    /**
     * 切到另一个可用引擎并把它记为用户偏好。
     *
     * 只在存在**其他可用引擎**时切换；否则返回 null，让用户看到「没有可切换的引擎」
     * 而不是一个静默无变化的动作。
     */
    private fun switchEngine(project: Project): String? {
        val settings = MacroExpansionSettings.getInstance(project)
        val current = MacroExpansionService.getInstance(project)
            .getDiagnostics()
            .engines
            .singleOrNull { it.isActive }
            ?.engineId

        if (current == null) {
            notifyInfo(project, CangJieMacroBundle.message("macro.failure.switch.engine.none"))
            return null
        }

        val candidates = MacroExpansionProviderFactory.EP_NAME.extensionList
            .filter { it.engineId != current }
            .filter { factory ->
                runCatching { factory.createProvider(project).isAvailable(project) }.getOrDefault(false)
            }

        val target = candidates.firstOrNull()
        if (target == null) {
            notifyInfo(project, CangJieMacroBundle.message("macro.failure.switch.engine.none"))
            return null
        }

        settings.preferredEngineId = target.engineId
        logger.info("宏展开引擎已切换为 '${target.engineId}'")
        notifyInfo(
            project,
            CangJieMacroBundle.message("macro.failure.switch.engine.done", target.engineId)
        )
        return target.engineId
    }

    /**
     * 超时翻倍（上限 [MAX_TIMEOUT_MS]）。
     *
     * 改的是 Registry 键，与设置页/展开选项读的是同一处，不引入第二份超时真相。
     */
    private fun extendTimeout() {
        val key = "cangjie.macro.expansion.timeout.ms"
        val current = Registry.intValue(key).toLong().takeIf { it > 0 }
            ?: MacroExpansionOptionsDefaults.TIMEOUT_MS
        val next = (current * 2).coerceAtMost(MAX_TIMEOUT_MS.toLong())
        Registry.get(key).setValue(next.toInt())
        logger.info("宏展开超时已调整为 ${next}ms")
    }

    private fun notifyInfo(project: Project, message: String) {
        NotificationGroupManager.getInstance()
            .getNotificationGroup(NOTIFICATION_GROUP_ID)
            .createNotification(message, NotificationType.INFORMATION)
            .notify(project)
    }

    /** 超时兜底：Registry 被改成 0（无超时）时的基准值，与 `cangjie-macro.xml` 的默认值一致。 */
    private object MacroExpansionOptionsDefaults {
        const val TIMEOUT_MS = 10_000L
    }
}
