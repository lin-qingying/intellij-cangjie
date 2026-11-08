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

package org.cangnova.cangjie.cjpm.path

import com.intellij.DynamicBundle
import com.jetbrains.SystemUtils
import org.apache.groovy.util.SystemUtil
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import org.jetbrains.annotations.Nls
import org.jetbrains.annotations.NonNls
import org.jetbrains.annotations.PropertyKey

@NonNls
private const val PATH_BUNDLE = "messages.CjpmBundle"

/**
 * cjpm 路径解析诊断文案访问器，文案位于 `messages/CjpmBundle*.properties`（中英双语）。
 */
object CjpmPathBundle : DynamicBundle(PATH_BUNDLE) {
    @Nls
    @JvmStatic
    fun message(@NonNls @PropertyKey(resourceBundle = PATH_BUNDLE) key: String, vararg params: Any): String =
        getMessage(key, *params)
}

/**
 * cjpm 配置中路径字面量的统一解析入口（路径规范化层）。
 *
 * 对齐官方 cjpm 的路径语义：
 * 1. 展开 `${VAR}` 形式的环境变量引用，未定义的变量记录为诊断而非静默失败；
 * 2. 展开前缀 `~` 为用户主目录；
 * 3. 相对路径锚定到声明该路径的 cjpm.toml 所在目录（[resolve] 的 anchor 参数）；
 * 4. 对结果做 normalize，消除 `.`/`..` 与冗余分隔符。
 *
 * 注意：仅支持 `${VAR}` 带花括号的形式（与官方 cjpm 一致），裸 `$VAR` 不展开。
 */
object CjpmPathResolver {

    /** `${VAR}` 引用形式，变量名为字母/数字/下划线且不以数字开头。 */
    private val ENV_REFERENCE = Regex("""\$\{([A-Za-z_][A-Za-z0-9_]*)}""")

    /**
     * 解析路径字面量。
     *
     * @param raw cjpm.toml 中声明的原始字符串
     * @param anchor 相对路径的锚定目录（通常是 cjpm.toml 所在目录）
     * @param lookupEnv 环境变量查找函数，默认读进程环境；测试可注入
     * @return 解析结果：失败时 [ResolvedPath.path] 为 null 且 [ResolvedPath.issues] 非空
     */
    fun resolve(
        raw: String,
        anchor: Path,
        lookupEnv: (String) -> String? = System::getenv,
    ): ResolvedPath {
        if (raw.isBlank()) {
            return ResolvedPath(
                path = null,
                issues = listOf(PathResolutionIssue(PathIssueKind.EMPTY_PATH, emptyList(), raw)),
            )
        }

        val missingVariables = mutableListOf<String>()
        val expanded = ENV_REFERENCE.replace(raw) { match ->
            val name = match.groupValues[1]
            val value = lookupEnv(name)
            if (value == null) {
                missingVariables.add(name)
                match.value
            } else {
                value
            }
        }

        if (missingVariables.isNotEmpty()) {
            return ResolvedPath(
                path = null,
                issues = listOf(
                    PathResolutionIssue(PathIssueKind.UNDEFINED_ENV_VARIABLE, missingVariables, raw)
                ),
            )
        }

        val userHome = System.getProperty("user.home")
        val tildeExpanded = expandTilde(expanded, userHome)
        if (tildeExpanded == null) {
            return ResolvedPath(
                path = null,
                issues = listOf(
                    PathResolutionIssue(PathIssueKind.TILDE_EXPANSION_FAILED, emptyList(), raw)
                ),
            )
        }

        val parsed = runCatching { Paths.get(tildeExpanded) }.getOrNull()
        if (parsed == null) {
            return ResolvedPath(
                path = null,
                issues = listOf(PathResolutionIssue(PathIssueKind.INVALID_PATH, emptyList(), raw)),
            )
        }

        val resolved = if (parsed.isAbsolute) parsed else anchor.resolve(parsed)
        return ResolvedPath(path = resolved.normalize(), issues = emptyList())
    }

    /**
     * 便捷入口：解析成功返回规范化路径，失败返回 null。
     *
     * 调用方如需诊断信息请使用 [resolve]。
     */
    fun resolveOrNull(
        raw: String,
        anchor: Path,
        lookupEnv: (String) -> String? = System::getenv,
    ): Path? = resolve(raw, anchor, lookupEnv).path

    /**
     * 返回路径字面量中引用但环境未定义的 `${VAR}` 变量名（按出现顺序去重）。
     *
     * 供 cjpm.toml 内联检查使用，不做锚定与文件系统访问。
     */
    fun undefinedVariables(
        raw: String,
        lookupEnv: (String) -> String? = System::getenv,
    ): List<String> {
        val missing = mutableListOf<String>()
        ENV_REFERENCE.replace(raw) { match ->
            val name = match.groupValues[1]
            if (lookupEnv(name) == null && name !in missing) missing.add(name)
            match.value
        }
        return missing
    }

    private fun expandTilde(value: String, userHome: String?): String? {
        if (value != "~" && !value.startsWith("~/") && !value.startsWith("~\\")) return value
        if (userHome.isNullOrBlank()) return null
        return if (value == "~") userHome else userHome + value.substring(1)
    }
}

/**
 * 平台相关的二进制依赖库文件查找规则。
 *
 * 与 `.cjo` 同目录的库文件命名：
 * - Unix: `lib<包名>.so`（优先）或 `lib<包名>.a`
 * - Windows: `lib<包名>.a`、`lib<包名>.dll.a`（mingw 导入库）、`lib<包名>.lib`、
 *   `lib<包名>.dll`（stdx 动态库布局）、`<包名>.lib`、`<包名>.dll`
 */
object CjpmLibraryFileRules {

    private val isWindows: Boolean =
        System.getProperty("os.name")?.contains("windows", ignoreCase = true) == true

    /**
     * 在 `.cjo` 文件同目录查找对应的库文件。
     *
     * @return 库文件路径；未找到返回 null
     */
    fun find(cjoPath: Path): Path? {
        val cjoFileName = cjoPath.fileName?.toString() ?: return null
        if (!cjoFileName.endsWith(".cjo")) return null

        // pro0.xoo.cjo -> pro0.xoo
        val packageName = cjoFileName.substringBeforeLast(".cjo")
        val cjoDir = cjoPath.parent ?: return null

        return candidateNames(packageName)
            .map { cjoDir.resolve(it) }
            .firstOrNull { Files.exists(it) }
    }

    internal fun candidateNames(packageName: String): List<String> {
        val prefixed = "lib$packageName"
        return if (isWindows) {
            listOf(
                "$prefixed.a",
                "$prefixed.dll.a",
                "$prefixed.lib",
                "$prefixed.dll",
                "$prefixed.so",
                "$packageName.lib",
                "$packageName.dll",
            )
        } else {
            listOf("$prefixed.so", "$prefixed.a")
        }
    }
}

/** 路径解析产出：成功时 [path] 非空且 [issues] 为空；失败时反之。 */
data class ResolvedPath(
    val path: Path?,
    val issues: List<PathResolutionIssue>,
)

/**
 * 路径问题类型，携带对应的资源文件 key。
 *
 * 文案 key 定义在 `messages/CjpmBundle*.properties`。
 */
enum class PathIssueKind(
    @NonNls val messageKey: String,
) {
    /** 路径字面量为空。 */
    EMPTY_PATH("cjpm.path.resolution.error.empty"),

    /** 引用的环境变量未定义。 */
    UNDEFINED_ENV_VARIABLE("cjpm.path.resolution.error.undefined.env"),

    /** 无法确定用户主目录，`~` 展开失败。 */
    TILDE_EXPANSION_FAILED("cjpm.path.resolution.error.tilde"),

    /** 字符串不是合法路径。 */
    INVALID_PATH("cjpm.path.resolution.error.invalid"),
}

/** 单条路径诊断：携带结构化信息与可本地化文案。 */
data class PathResolutionIssue(
    val kind: PathIssueKind,
    /** 未定义的环境变量名列表，仅 [PathIssueKind.UNDEFINED_ENV_VARIABLE] 非空。 */
    val variables: List<String>,
    /** 原始路径字面量。 */
    val raw: String,
) {
    /** 渲染当前 IDE 语言环境的诊断文案。 */
    @Nls
    fun localizedMessage(): String = when (kind) {
        PathIssueKind.EMPTY_PATH -> CjpmPathBundle.message(kind.messageKey)
        PathIssueKind.UNDEFINED_ENV_VARIABLE ->
            CjpmPathBundle.message(kind.messageKey, variables.joinToString(", "), raw)

        PathIssueKind.TILDE_EXPANSION_FAILED, PathIssueKind.INVALID_PATH ->
            CjpmPathBundle.message(kind.messageKey, raw)
    }
}
