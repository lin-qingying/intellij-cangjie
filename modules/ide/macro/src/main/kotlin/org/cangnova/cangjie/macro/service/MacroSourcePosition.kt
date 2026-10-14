/*
 * Copyright 2026 LinQingYing. and contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 */

package org.cangnova.cangjie.macro.service

/**
 * 在仓颉编译器的 UTF-8 字节列与 IntelliJ 的 UTF-16 文档列之间转换。
 *
 * cjc 的 `Position.column` 是 1-based UTF-8 字节列；IntelliJ PSI/TextRange 使用 UTF-16 偏移。
 * 对落在多字节字符内部的列按该字符起点定位，对超出行尾的列夹到行尾。
 */
internal object MacroSourcePosition {
    fun utf16ColumnFromUtf8ByteColumn(line: CharSequence, byteColumn: Int): Int {
        require(byteColumn >= 1) { "Byte columns are 1-based." }
        var remainingBytes = byteColumn - 1
        var charOffset = 0
        while (charOffset < line.length) {
            if (remainingBytes == 0) return charOffset + 1

            val codePoint = Character.codePointAt(line, charOffset)
            val byteLength = utf8Length(codePoint)
            if (remainingBytes < byteLength) return charOffset + 1

            remainingBytes -= byteLength
            charOffset += Character.charCount(codePoint)
        }
        return line.length + 1
    }

    fun utf8ByteColumnFromUtf16Column(line: CharSequence, utf16Column: Int): Int {
        require(utf16Column >= 1) { "UTF-16 columns are 1-based." }
        val targetOffset = (utf16Column - 1).coerceAtMost(line.length)
        var charOffset = 0
        var byteOffset = 0
        while (charOffset < targetOffset) {
            val codePoint = Character.codePointAt(line, charOffset)
            val charLength = Character.charCount(codePoint)
            if (charOffset + charLength > targetOffset) break
            byteOffset += utf8Length(codePoint)
            charOffset += charLength
        }
        return byteOffset + 1
    }

    private fun utf8Length(codePoint: Int): Int = when {
        codePoint <= 0x7F -> 1
        codePoint <= 0x7FF -> 2
        codePoint <= 0xFFFF -> 3
        else -> 4
    }
}

/** 只允许仍对应展开输入版本的预览结果执行源位置导航。 */
internal class MacroSourceSnapshotValidity(expectedModificationStamp: Long?) {
    @Volatile
    private var baselineModificationStamp: Long? = expectedModificationStamp

    @Volatile
    var isStale: Boolean = false
        private set

    fun observe(modificationStamp: Long?) {
        if (modificationStamp == null) return
        val baseline = baselineModificationStamp
        if (baseline == null) {
            baselineModificationStamp = modificationStamp
        } else if (baseline != modificationStamp) {
            isStale = true
        }
    }

    fun markStale() {
        isStale = true
    }
}
