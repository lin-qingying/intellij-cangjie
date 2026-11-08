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

package org.cangnova.cangjie.cjpm.config.toml

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.dataformat.toml.TomlFactory
import com.fasterxml.jackson.module.kotlin.registerKotlinModule
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.vfs.VirtualFile
import org.cangnova.cangjie.cjpm.project.model.toml.CjpmTomlConfig
import java.io.File
import java.io.InputStream
import java.nio.file.Path

val TOML_MAPPER = ObjectMapper(TomlFactory()).apply {
    registerKotlinModule()
    configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
}

/**
 * CJPM TOML 配置文件解析器
 */
object CjpmTomlParser {
    private val LOG = logger<CjpmTomlParser>()

    /**
     * 从文件解析 TOML 配置
     *
     * @param file TOML 配置文件
     * @return CJPM TOML 配置对象
     * @throws com.fasterxml.jackson.core.JsonProcessingException 当解析失败时抛出
     */
    fun parse(file: File): CjpmTomlConfig {
        return parse(file.readText(Charsets.UTF_8))
    }

    /**
     * 从路径解析 TOML 配置
     *
     * @param path TOML 配置文件路径
     * @return CJPM TOML 配置对象
     * @throws com.fasterxml.jackson.core.JsonProcessingException 当解析失败时抛出
     */
    fun parse(path: Path): CjpmTomlConfig {
        return parse(path.toFile())
    }

    /**
     * 从字符串解析 TOML 配置
     *
     * @param content TOML 配置内容
     * @return CJPM TOML 配置对象
     * @throws com.fasterxml.jackson.core.JsonProcessingException 当解析失败时抛出
     */
    fun parse(content: String): CjpmTomlConfig {
        return TOML_MAPPER.readValue(normalizeTomlStructure(content), CjpmTomlConfig::class.java)
    }

    /**
     * 从输入流解析 TOML 配置
     *
     * @param input TOML 配置输入流
     * @return CJPM TOML 配置对象
     * @throws com.fasterxml.jackson.core.JsonProcessingException 当解析失败时抛出
     * @throws java.io.IOException 当读取输入流失败时抛出
     */
    fun parse(input: InputStream): CjpmTomlConfig {
        return parse(input.bufferedReader(Charsets.UTF_8).readText())
    }

    /**
     * 从 VirtualFile 解析 TOML 配置
     *
     * @param file TOML 配置文件
     * @return CJPM TOML 配置对象，解析失败时返回 null
     */
    fun parse(file: VirtualFile): CjpmTomlConfig? {
        return try {
            val content = String(file.contentsToByteArray(), Charsets.UTF_8)
            parse(content)
        } catch (e: Exception) {
            LOG.warn("Failed to parse cjpm.toml: ${file.path} - ${e.message}", e)
            null
        }
    }

    /**
     * 将 TOML 配置对象序列化为字符串
     *
     * @param config CJPM TOML 配置对象
     * @return TOML 格式的字符串
     * @throws com.fasterxml.jackson.core.JsonProcessingException 当序列化失败时抛出
     */
    fun writeToString(config: CjpmTomlConfig): String {
        return TOML_MAPPER.writeValueAsString(config)
    }

    /**
     * 将 TOML 配置对象写入文件
     *
     * @param config CJPM TOML 配置对象
     * @param file 目标文件
     * @throws com.fasterxml.jackson.core.JsonProcessingException 当序列化失败时抛出
     * @throws java.io.IOException 当写入文件失败时抛出
     */
    fun writeToFile(config: CjpmTomlConfig, file: File) {
        TOML_MAPPER.writeValue(file, config)
    }
}

/** TOML 表头：`[a.b]` / `[[a.b]]` / `[a."b c"]` 等，仅含表头允许的字符 */
private val TOML_HEADER_REGEX = Regex("""^\[{1,2}\s*[A-Za-z0-9_.\-"'\s]+\s*]{1,2}$""")

/**
 * 规范化 cjpm 生态中常见的"表头挤行"格式。
 *
 * 实测 cjpm 1.x 生态（中心仓包清单、cjpm.lock）会把表头挤在上一行末尾：
 * - 注释吞表头：`# ... license information.[package]`
 * - 值/数组后接表头：`version = 0[requires]`、`exclude = [...][package.x]`
 * - 表头连写：`[dependencies][package]`
 *
 * 标准 TOML 解析器会把上述情况整体当作注释或非法值，导致整份配置解析失败
 * （中心仓依赖因此全部丢失）。这里在行尾表头前补换行，恢复合法结构。
 */
internal fun normalizeTomlStructure(content: String): String {
    if (!content.contains('[')) return content

    val out = StringBuilder(content.length + 64)
    content.lineSequence().forEach { line ->
        val headerStart = findTrailingHeaderStart(line)
        if (headerStart > 0) {
            out.append(line.substring(0, headerStart).trimEnd()).append('\n')
            out.append(line.substring(headerStart).trim())
        } else {
            out.append(line)
        }
        out.append('\n')
    }
    return out.toString()
}

/**
 * 找出行尾表头的起始 `[` 位置；不存在返回 -1。
 *
 * 判定：行尾（去除行尾空白后）是 `]`，向前找到配对的 `[`，其内容必须是合法表头，
 * 且表头前的非空白字符不能是 `=`、`,`、`{`（值上下文）、`#`（注释）、`[`（嵌套）。
 *
 * 整行注释分两种情况：
 * - 注释内容**本身就是一个表头**（`# [dependencies]`）→ 这是被注释掉的表，不得激活；
 * - 注释文字吞掉了表头（`# ... license information.[package]`，中心仓 stdx 清单实测存在）
 *   → 必须拆分，否则整个模块配置丢失。
 */
private fun findTrailingHeaderStart(line: String): Int {
    val trimmed = line.trimEnd()
    val end = trimmed.length - 1
    if (end <= 0 || trimmed[end] != ']') return -1

    val trimmedStart = trimmed.trimStart()
    if (trimmedStart.startsWith("#")) {
        val commentText = trimmedStart.removePrefix("#").trim()
        // 注释内容只有表头 → 被注释掉的表，保持注释
        if (TOML_HEADER_REGEX.matches(commentText)) return -1
    }

    var i = end - 1
    while (i >= 0) {
        when (trimmed[i]) {
            '[' -> break
            ']' -> return -1 // 形如 `][`: 结尾可能是数组的 `]`，交给更外层继续判断
            else -> i--
        }
    }
    if (i <= 0) return -1

    val header = trimmed.substring(i, end + 1)
    if (!TOML_HEADER_REGEX.matches(header)) return -1

    var before = i - 1
    while (before >= 0 && trimmed[before].isWhitespace()) before--
    if (before < 0) return -1

    return when (trimmed[before]) {
        '=', ',', '{', '#', '[' -> -1
        ']' -> i // `[...][table]`：数组结束后接表头
        else -> i // 标量值后接表头（如 `version = 0[requires]`）
    }
} 