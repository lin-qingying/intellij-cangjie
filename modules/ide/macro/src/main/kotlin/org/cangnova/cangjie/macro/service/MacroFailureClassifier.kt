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

/**
 * 宏展开失败分类
 *
 * 每一类对应一条**可操作**的诊断与一组 quick fix（见
 * [org.cangnova.cangjie.macro.ui.MacroFailureNotification]）：
 * 分类的意义在于「用户看到失败后知道下一步点哪里」，而不是把失败信息再包装一遍。
 */
enum class MacroFailureKind {
    /** 宏包未编译：编译器找不到 `macro package`，或调用方未先编译宏包。 */
    MACRO_PACKAGE_NOT_COMPILED,

    /** 宏动态库缺失或加载失败：`lib-macro_*` 不存在、平台不匹配、依赖库找不到。 */
    MACRO_LIB_UNAVAILABLE,

    /** 宏函数执行期异常（panic / assert 失败 / 用户代码抛错）。 */
    MACRO_PANIC,

    /** 执行超时：编译器进程未在超时内结束。 */
    EXECUTION_TIMEOUT,

    /** 引擎不可用：编译器/SDK 缺失，或所选引擎当前不可用。 */
    ENGINE_UNAVAILABLE,

    /** SDK 未配置或无效。 */
    SDK_NOT_CONFIGURED,

    /** 结果解析失败：编译器输出的 `.macrocall` 无法解析。 */
    PARSE_ERROR,

    /** 未归类。 */
    UNKNOWN,
}

/**
 * 从编译器输出归类宏展开失败
 *
 * 判据全部来自编译器 stderr/输出文本的**已知特征串**（来源：官方文档
 * `Macro/compiling_error_reporting_and_debugging.md` 与仓颉编译器既有报错），
 * 不做任何启发式猜测：匹配不到就归 [MacroFailureKind.UNKNOWN]，
 * 由调用方按「未分类」保守处理。
 *
 * 纯函数：不依赖 IntelliJ 平台，可直接单测。
 */
object MacroFailureClassifier {

    /**
     * 分类优先级：动态库 → 宏包 → panic → 超时。
     *
     * 顺序有意固定：一次失败里常同时出现多条线索（例如「宏包未编译」的报错后面
     * 紧跟一条加载动态库失败），此时**更贴近根因**的那条应当胜出——动态库加载失败
     * 说明宏包已经编译过，只是产物不可用。
     */
    private val RULES: List<Pair<MacroFailureKind, List<Regex>>> = listOf(
        MacroFailureKind.MACRO_LIB_UNAVAILABLE to listOf(
            Regex("""lib-macro_[\w-]*\.(dll|so|dylib)"""),
            Regex("""cannot open shared object file""", RegexOption.IGNORE_CASE),
            Regex("""(failed to load|unable to load|cannot load)\s+(the\s+)?(shared\s+)?(library|module|dll)""", RegexOption.IGNORE_CASE),
            Regex("""找不到指定的模块"""),
            Regex("""动态库"""),
            Regex("""LoadLibrary""", RegexOption.IGNORE_CASE),
            Regex("""dlopen""", RegexOption.IGNORE_CASE),
        ),
        MacroFailureKind.MACRO_PACKAGE_NOT_COMPILED to listOf(
            Regex("""can ?not find package '([^']+)'""", RegexOption.IGNORE_CASE),
            Regex("""cannot find package""", RegexOption.IGNORE_CASE),
            Regex("""undeclared macro""", RegexOption.IGNORE_CASE),
            Regex("""macro\s+package\s+not\s+found""", RegexOption.IGNORE_CASE),
            Regex("""failed to find macro""", RegexOption.IGNORE_CASE),
        ),
        MacroFailureKind.MACRO_PANIC to listOf(
            Regex("""^\s*panic:""", setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE)),
            Regex("""\bpanic\b""", RegexOption.IGNORE_CASE),
            Regex("""assertion failed""", RegexOption.IGNORE_CASE),
            Regex("""assert(ion)?\s+error""", RegexOption.IGNORE_CASE),
            Regex("""Cangjie runtime error""", RegexOption.IGNORE_CASE),
        ),
        MacroFailureKind.EXECUTION_TIMEOUT to listOf(
            Regex("""timed?\s*out""", RegexOption.IGNORE_CASE),
            Regex("""timeout""", RegexOption.IGNORE_CASE),
            Regex("""超时"""),
        ),
    )

    /**
     * 按输出文本归类。
     *
     * @param output 编译器 stderr / stdout 原始文本
     */
    fun classifyOutput(output: String?): MacroFailureKind {
        val text = output?.trim().orEmpty()
        if (text.isEmpty()) return MacroFailureKind.UNKNOWN
        for ((kind, patterns) in RULES) {
            if (patterns.any { it.containsMatchIn(text) }) return kind
        }
        return MacroFailureKind.UNKNOWN
    }

    /**
     * 归类「进程退出码 + 输出」组合。
     *
     * 非零退出码但没有可识别线索时归 [MacroFailureKind.UNKNOWN]：不做
     * 「非零即编译失败」这类会把超时/环境问题误报成源码问题的推断。
     */
    fun classifyProcessFailure(exitCode: Int, output: String?): MacroFailureKind =
        classifyOutput(output)

    /**
     * 提取宏包名（若能识别），供 quick fix 与提示文案使用。
     */
    fun extractPackageName(output: String?): String? {
        val text = output ?: return null
        return Regex("""can ?not find package '([^']+)'""", RegexOption.IGNORE_CASE)
            .find(text)?.groupValues?.getOrNull(1)
            ?.takeIf { it.isNotBlank() }
    }
}
