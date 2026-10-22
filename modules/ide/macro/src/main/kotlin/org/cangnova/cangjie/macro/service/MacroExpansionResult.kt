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

import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.registry.Registry
import org.cangnova.cangjie.macro.engine.MacroExpansionEngine

/** 将各宏引擎返回的换行符统一为 IntelliJ Document 接受的 LF 格式。 */
internal fun normalizeMacroLineSeparators(text: String): String =
    text.replace("\r\n", "\n").replace('\r', '\n')

/**
 * 宏展开结果
 *
 * 表示单个宏表达式的展开结果，包含展开后的代码文本、Token 列表和诊断信息
 */
data class MacroExpansionResult(
    /**
     * 源文件路径
     */
    val filePath: String,

    /**
     * 宏表达式在源文件中的起始偏移量
     */
    val startOffset: Int,

    /**
     * 宏表达式在源文件中的结束偏移量
     */
    val endOffset: Int,

    /**
     * 展开后的代码文本
     */
    val expandedText: String,

    /**
     * 宏名称（如 `@Derive`），从编译器输出的标记中解析
     */
    val macroName: String? = null,

    /**
     * 宏调用所在的源文件名（从编译器输出的标记中解析）
     */
    val sourceFileName: String? = null,

    /**
     * 展开后的 Token 列表
     */
    val tokens: List<MacroToken> = emptyList(),

    /**
     * 展开过程中的诊断信息
     */
    val diagnostics: List<MacroDiagnostic> = emptyList(),

    /**
     * 展开代码逐行对应的源位置锚点
     *
     * 与 [expandedText] 的行一一对应（第 i 项对应展开文本第 i 行）；
     * 编译器未输出行号前缀时为空列表。
     */
    val lineAnchors: List<MacroLineAnchor> = emptyList(),

    /**
     * 本次展开耗时（毫秒）
     *
     * 缓存命中时为 0（未发生实际展开），面板据此区分「引擎实时展开」与「缓存回放」。
     */
    val elapsedMs: Long = 0,

    /**
     * 展开结果的来源
     *
     * 使用 [MacroExpansionSource] 而非简单枚举，以支持携带引擎元信息。
     */
    val source: MacroExpansionSource,

    /** 与这份展开结果对应的完整宏调用源码，用于展开前后 diff。 */
    val sourceText: String? = null,

    /** 展开输入的 IntelliJ 文档修改戳；预览创建后可据此拒绝过期的源码导航。 */
    val sourceDocumentModificationStamp: Long? = null,
) {
    /** 展开文本各片段所属的宏层级；仅用于预览着色，不参与编译器语义。 */
    internal var sourceContributions: List<MacroExpansionContribution> = emptyList()

    /** cjc 执行宏时写入 stdout 的日志；不进入数据类构造器以保持既有 ABI。 */
    internal var compilerStdout: String? = null
}

/** 一段展开文本的宏来源，用于区分递归展开中不同宏生成的代码。 */
internal data class MacroExpansionContribution(
    val textRange: TextRange,
    val macroName: String,
    val expansionDepth: Int,
)

/** 通过数据类 copy 附加服务元数据时，保留不属于构造器的引擎结果信息。 */
internal fun MacroExpansionResult.withSourceDocumentModificationStamp(stamp: Long?): MacroExpansionResult =
    copy(sourceDocumentModificationStamp = stamp).also { copyTransientExpansionMetadataTo(it) }

/** 缓存命中需更新来源元数据，同时保留引擎返回的非构造器展开元信息。 */
internal fun MacroExpansionResult.asCachedResult(): MacroExpansionResult = copy(
    source = MacroExpansionSource.Cache((source as? MacroExpansionSource.Engine)?.engine)
).also { copyTransientExpansionMetadataTo(it) }

private fun MacroExpansionResult.copyTransientExpansionMetadataTo(target: MacroExpansionResult) {
    target.sourceContributions = sourceContributions
    target.compilerStdout = compilerStdout
}

/**
 * 宏 Token
 *
 * 表示宏展开后的单个 Token
 */
data class MacroToken(
    /**
     * Token 类型
     */
    val type: MacroTokenType,

    /**
     * Token 文本
     */
    val text: String,

    /**
     * Token 在展开后代码中的偏移量
     */
    val offset: Int,

    /**
     * Token 长度
     */
    val length: Int
)

/**
 * 宏 Token 类型
 */
enum class MacroTokenType {
    /** 标识符 */
    IDENTIFIER,
    /** 关键字 */
    KEYWORD,
    /** 字面量 */
    LITERAL,
    /** 运算符 */
    OPERATOR,
    /** 分隔符 */
    DELIMITER,
    /** 注释 */
    COMMENT,
    /** 空白 */
    WHITESPACE,
    /** 其他 */
    OTHER
}

/**
 * 宏展开诊断信息
 *
 * 诊断的来源有两处，字段按二者并集设计：
 * - 编译器 `diagReport` / 原生报错：带 [fileName] / [line] / [column]（指向**调用点**）与 [hint]；
 * - 引擎自报的粗粒度信息：只有 [message]（如非零退出码时抓到的 stderr）。
 *
 * 当编译器报告 `.macrocall` 展开代码错误时，[expandedOffset] / [expandedLength] 指向展开文本，
 * [callSiteLine] / [callSiteColumn] 则由逐行源锚点映回调用点。
 */
data class MacroDiagnostic(
    /**
     * 诊断级别
     */
    val level: DiagnosticLevel,

    /**
     * 诊断消息
     */
    val message: String,

    /**
     * 相关位置的偏移量（可选）
     */
    val offset: Int? = null,

    /**
     * 相关位置的长度（可选）
     */
    val length: Int? = null,

    /**
     * 辅助提示（`diagReport` 的 hint，编译器报错里 `^` 之后的那行）
     */
    val hint: String? = null,

    /**
     * 诊断所属源文件名（编译器报错的 `==> file:line:col:` 段）
     */
    val fileName: String? = null,

    /**
     * 诊断所在行号（1-based）
     */
    val line: Int? = null,

    /** cjc 诊断所在 UTF-8 字节列号（1-based）；映入 IntelliJ 文档前必须转换。 */
    val column: Int? = null,

    /** 展开文本中的错误偏移量；用于从调用点诊断动作直接定位展开结果。 */
    val expandedOffset: Int? = null,

    /** 展开文本中错误范围的长度。 */
    val expandedLength: Int? = null,

    /** 由展开行锚点映回调用方源码的行号（1-based）。 */
    val callSiteLine: Int? = null,

    /** 由展开行锚点映回调用方源码的 UTF-8 字节列号（1-based）。 */
    val callSiteColumn: Int? = null,

    /** 调用方源码中应标记的长度；无精确 token 信息时为 null。 */
    val callSiteLength: Int? = null,
)

/**
 * 展开代码行 → 源位置锚点
 *
 * `.macrocall` 里每一行都带 `/* line.col */` 前缀，指向该段展开代码在**源文件**中的位置。
 * 解析时前缀被剥离，锚点单独保留，供「展开块 → 调用点」的点击跳转使用。
 *
 * @param sourceLine 源文件行号（1-based）
 * @param sourceColumn cjc 源文件 UTF-8 字节列号（1-based）
 */
data class MacroLineAnchor(
    val sourceLine: Int,
    val sourceColumn: Int
)

/**
 * 诊断级别
 */
enum class DiagnosticLevel {
    /** 错误 */
    ERROR,
    /** 警告 */
    WARNING,
    /** 信息 */
    INFO
}

/**
 * 宏展开结果来源
 *
 * 使用 sealed class 而非枚举，允许引擎自身携带元信息（[MacroExpansionEngine]），
 * 遵循"由来源者自行实现相关信息"的设计原则。
 */
sealed class MacroExpansionSource {

    /**
     * 结果来自缓存
     *
     * 原始展开结果由某个引擎产生并被缓存，本次直接从缓存返回。
     *
     * @param originalEngine 产生原始结果的引擎，若缓存条目未记录则为 null
     */
    data class Cache(val originalEngine: MacroExpansionEngine? = null) : MacroExpansionSource() {
        override fun toString(): String = "Cache(${originalEngine?.displayName ?: "unknown"})"
    }

    /**
     * 结果来自特定引擎的实时展开
     *
     * @param engine 执行展开的引擎
     */
    data class Engine(val engine: MacroExpansionEngine) : MacroExpansionSource() {
        override fun toString(): String = "Engine(${engine.displayName})"
    }
}

/**
 * 展开结果来源（已废弃，请使用 [MacroExpansionSource]）
 *
 * 保留此枚举仅为兼容过渡期代码。新代码应使用 [MacroExpansionSource]。
 */
@Deprecated(
    message = "Use MacroExpansionSource instead",
    replaceWith = ReplaceWith("MacroExpansionSource", "org.cangnova.cangjie.macro.service.MacroExpansionSource")
)
enum class ExpansionSource {
    /** 通过编译器展开 */
    COMPILER,

    /** 来自缓存 */
    CACHE
}

/**
 * 宏展开选项
 *
 * 所有选项的默认值通过 IntelliJ Registry 键控制，用户可通过
 * `Help → Find Action → Registry` 调整：
 *
 * | Registry Key | 说明 |
 * |---|---|
 * | `cangjie.macro.expansion.recursive` | 是否递归展开嵌套宏 |
 * | `cangjie.macro.expansion.use.cache` | 是否使用缓存 |
 * | `cangjie.macro.expansion.timeout.ms` | 超时时间（毫秒） |
 * | `cangjie.macro.expansion.auto.compile` | 是否自动编译宏声明 |
 * | `cangjie.macro.expansion.force.recompile` | 是否强制重新编译 |
 */
data class MacroExpansionOptions(
    /**
     * 是否递归展开嵌套宏
     */
    val recursive: Boolean = Registry.`is`("cangjie.macro.expansion.recursive"),

    /**
     * 是否使用缓存
     */
    val useCache: Boolean = Registry.`is`("cangjie.macro.expansion.use.cache"),

    /**
     * 超时时间（毫秒），0 表示无超时
     */
    val timeoutMs: Long = Registry.intValue("cangjie.macro.expansion.timeout.ms").toLong(),

    /**
     * 是否在展开前自动编译宏声明
     *
     * 如果启用，在执行 `--debug-macro` 之前会先执行 `--compile-macro` 编译宏声明
     */
    val autoCompileMacros: Boolean = Registry.`is`("cangjie.macro.expansion.auto.compile"),

    /**
     * 是否强制重新编译宏（忽略缓存）
     *
     * 仅在 autoCompileMacros 为 true 时有效
     */
    val forceRecompile: Boolean = Registry.`is`("cangjie.macro.expansion.force.recompile"),

    /**
     * 本次请求是否绕过缓存读取，强制重新执行展开。
     *
     * 与 [forceRecompile] 不同：它只跳过一次缓存**读取**，展开成功后仍会写回缓存，
     * 因此后续预览可以直接复用这份新结果。用户的「重新展开」动作使用该标记。
     *
     * 该字段不参与缓存键计算，避免同一调用的强制刷新结果与普通结果落到两个条目。
     */
    val forceRefresh: Boolean = false,
) {
    companion object {
        /**
         * 从 Registry 读取当前默认选项
         */
        val DEFAULT get() = MacroExpansionOptions()

        /**
         * 从 Registry 读取默认选项，但禁用自动编译
         */
        val NO_AUTO_COMPILE get() = MacroExpansionOptions(autoCompileMacros = false)
    }
}
