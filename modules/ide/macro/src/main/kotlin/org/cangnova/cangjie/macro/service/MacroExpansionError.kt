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

package org.cangnova.cangjie.macro.service

import org.cangnova.cangjie.macro.messages.CangJieMacroBundle

/**
 * 宏展开错误
 *
 * 表示宏展开过程中发生的各种错误
 *
 * 每个子类通过 [failureKind] 给出**可操作**的失败分类（见 [MacroFailureKind]）：
 * 分类决定 IDE 侧弹什么诊断、给哪几个 quick fix，而不是把错误信息再复述一遍。
 */
sealed class MacroExpansionError(
    override val message: String,
    override val cause: Throwable? = null
) : Exception(message, cause) {

    /**
     * 失败分类。
     *
     * 默认 [MacroFailureKind.UNKNOWN]：只有能**从既有输出判据**归类的子类才覆写，
     * 不为了「有分类」而把未知失败硬塞进某一类。
     */
    open val failureKind: MacroFailureKind get() = MacroFailureKind.UNKNOWN

    /**
     * 宏未找到
     */
    class MacroNotFound(
        val macroName: String
    ) : MacroExpansionError(CangJieMacroBundle.message("macro.error.not.found", macroName))

    /**
     * 宏展开失败
     */
    class ExpansionFailed(
        val macroName: String,
        val reason: String,
        cause: Throwable? = null
    ) : MacroExpansionError(CangJieMacroBundle.message("macro.error.expansion.failed", macroName, reason), cause) {
        override val failureKind: MacroFailureKind =
            MacroFailureClassifier.classifyOutput(reason)
    }

    /**
     * 编译器不可用
     */
    class CompilerUnavailable(
        val reason: String
    ) : MacroExpansionError(CangJieMacroBundle.message("macro.error.compiler.unavailable", reason)) {
        override val failureKind: MacroFailureKind get() = MacroFailureKind.ENGINE_UNAVAILABLE
    }

    /** 当前可用引擎均不具备请求所需的宏展开能力。 */
    class EngineCapabilityUnavailable(
        val capability: String,
        val engineName: String,
    ) : MacroExpansionError(
        CangJieMacroBundle.message("macro.error.engine.capability.unavailable", capability, engineName),
    ) {
        override val failureKind: MacroFailureKind get() = MacroFailureKind.ENGINE_UNAVAILABLE
    }

    /**
     * SDK 未配置
     */
    class SdkNotConfigured : MacroExpansionError(CangJieMacroBundle.message("macro.error.sdk.not.configured")) {
        override val failureKind: MacroFailureKind get() = MacroFailureKind.SDK_NOT_CONFIGURED
    }

    /**
     * 超时
     */
    class Timeout(
        val timeoutMs: Long
    ) : MacroExpansionError(CangJieMacroBundle.message("macro.error.timeout", timeoutMs)) {
        override val failureKind: MacroFailureKind get() = MacroFailureKind.EXECUTION_TIMEOUT
    }

    /**
     * 解析错误
     */
    class ParseError(
        val details: String,
        cause: Throwable? = null
    ) : MacroExpansionError(CangJieMacroBundle.message("macro.error.parse.error", details), cause) {
        override val failureKind: MacroFailureKind get() = MacroFailureKind.PARSE_ERROR
    }

    /**
     * 文件未找到
     */
    class FileNotFound(
        val filePath: String
    ) : MacroExpansionError(CangJieMacroBundle.message("macro.error.file.not.found", filePath))

    /**
     * 无效的宏表达式
     */
    class InvalidMacroExpression(
        val details: String
    ) : MacroExpansionError(CangJieMacroBundle.message("macro.error.invalid.expression", details))

    /**
     * 进程执行错误
     */
    class ProcessExecutionError(
        val commandLine: String,
        val exitCode: Int,
        val stderr: String,
        cause: Throwable? = null
    ) : MacroExpansionError(CangJieMacroBundle.message("macro.error.process.execution", exitCode, stderr), cause) {
        /** 宏执行写入 stdout 的内容，在没有展开结果时仍供作者查看。 */
        internal var stdout: String? = null

        /** 退出码本身不提供线索，分类看编译器输出。 */
        override val failureKind: MacroFailureKind =
            MacroFailureClassifier.classifyProcessFailure(exitCode, stderr)
    }

    /**
     * 内部错误
     */
    class InternalError(
        val details: String,
        cause: Throwable? = null
    ) : MacroExpansionError(CangJieMacroBundle.message("macro.error.internal", details), cause)

    /**
     * 不支持的操作
     */
    class UnsupportedOperation(
        val operation: String
    ) : MacroExpansionError(CangJieMacroBundle.message("macro.error.unsupported.operation", operation))
}
