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

package org.cangnova.cangjie.project.model

/**
 * 依赖目标条件匹配（cfg 条件编译 + target 三元组）。
 *
 * 支持的声明形式：
 * - 纯三元组：`x86_64-w64-mingw32`（与当前 SDK 三元组完全一致才匹配）
 * - `cfg(windows)` / `cfg(unix)`
 * - `cfg(target_os = "linux")` / `cfg(target_arch = "x86_64")`
 * - 组合：`cfg(all(unix, target_arch = "aarch64"))`、`cfg(any(...))`、`cfg(not(...))`
 *
 * 纯 Kotlin 实现，不依赖平台 API，便于单测。
 */
object CjTargetCondition {

    private const val CFG_PREFIX = "cfg("

    /** 判断依赖声明 [raw] 是否匹配当前目标平台 [currentTriple]。声明为空视为无条件匹配。 */
    fun matches(raw: String?, currentTriple: String?): Boolean {
        if (raw.isNullOrBlank()) return true

        val expr = raw.trim()
        if (!expr.startsWith(CFG_PREFIX) || !expr.endsWith(")")) {
            if (currentTriple == null) return false
            return normalizeTriple(expr) == normalizeTriple(currentTriple)
        }

        if (currentTriple == null) return false
        return evaluate(expr.substring(CFG_PREFIX.length, expr.length - 1), currentTriple)
    }

    private fun evaluate(expr: String, triple: String): Boolean {
        val trimmed = expr.trim()

        when {
            isCall(trimmed, "not") -> {
                val args = splitArgs(callArguments(trimmed, "not"))
                return args.size == 1 && !evaluate(args[0], triple)
            }

            isCall(trimmed, "all") -> {
                val args = splitArgs(callArguments(trimmed, "all"))
                return args.isNotEmpty() && args.all { evaluate(it, triple) }
            }

            isCall(trimmed, "any") -> {
                val args = splitArgs(callArguments(trimmed, "any"))
                return args.any { evaluate(it, triple) }
            }
        }

        return evaluatePredicate(trimmed, triple)
    }

    private fun evaluatePredicate(predicate: String, triple: String): Boolean {
        val trimmed = predicate.trim()

        // key = "value" 形式
        val eqIndex = findAssignment(trimmed)
        if (eqIndex > 0) {
            val key = trimmed.substring(0, eqIndex).trim()
            val value = trimmed.substring(eqIndex + 1).trim().removeSurrounding("\"")
            return keyValueMatches(key, value, triple)
        }

        // key("value") 形式
        for (key in listOf("target_os", "target_arch")) {
            if (isCall(trimmed, key)) {
                val value = callArguments(trimmed, key).trim().removeSurrounding("\"")
                return keyValueMatches(key, value, triple)
            }
        }

        // 裸标志位：windows / unix
        return when (trimmed) {
            "windows" -> TripleInfo.of(normalizeTriple(triple))?.os == "windows"
            "unix" -> TripleInfo.of(normalizeTriple(triple))?.os in setOf("linux", "macos")
            else -> false
        }
    }

    private fun keyValueMatches(key: String, value: String, triple: String): Boolean {
        val info = TripleInfo.of(triple) ?: return false
        return when (key) {
            "target_os" -> value.equals(info.os, ignoreCase = true) ||
                (info.os == "macos" && value.equals("darwin", ignoreCase = true))
            "target_arch" -> value.equals(info.arch, ignoreCase = true)
            else -> false
        }
    }

    private fun isCall(expr: String, name: String): Boolean =
        expr.startsWith("$name(") && expr.endsWith(")")

    private fun callArguments(expr: String, name: String): String =
        expr.substring(name.length + 1, expr.length - 1)

    /** 在括号深度为 0（且不在引号内）的逗号处切分参数。 */
    private fun splitArgs(arguments: String): List<String> {
        val args = mutableListOf<String>()
        var depth = 0
        var inQuote = false
        val current = StringBuilder()
        arguments.forEach { ch ->
            when {
                ch == '"' -> {
                    inQuote = !inQuote
                    current.append(ch)
                }
                !inQuote && ch == '(' -> {
                    depth++
                    current.append(ch)
                }
                !inQuote && ch == ')' -> {
                    depth--
                    current.append(ch)
                }
                !inQuote && ch == ',' && depth == 0 -> {
                    args.add(current.toString().trim())
                    current.setLength(0)
                }
                else -> current.append(ch)
            }
        }
        if (current.isNotBlank()) args.add(current.toString().trim())
        return args
    }

    private fun findAssignment(expr: String): Int {
        var inQuote = false
        expr.forEachIndexed { index, ch ->
            when {
                ch == '"' -> inQuote = !inQuote
                !inQuote && ch == '=' -> {
                    // 排除 `==`
                    if (expr.getOrNull(index + 1) != '=') return index
                }
            }
        }
        return -1
    }

    private fun normalizeTriple(triple: String): String = triple.trim().lowercase()

    private data class TripleInfo(val arch: String, val os: String) {
        companion object {
            fun of(triple: String): TripleInfo? {
                val parts = triple.trim().lowercase().split('-').filter { it.isNotBlank() }
                if (parts.isEmpty()) return null
                val arch = parts[0]
                // arch-vendor-sys-abi；三段式为 arch-vendor-sys
                val sys = parts.getOrNull(2) ?: return null
                val os = when (sys) {
                    "windows", "mingw32", "mingw64", "cygwin" -> "windows"
                    "linux" -> "linux"
                    "darwin" -> "macos"
                    else -> sys
                }
                return TripleInfo(arch, os)
            }
        }
    }
}
