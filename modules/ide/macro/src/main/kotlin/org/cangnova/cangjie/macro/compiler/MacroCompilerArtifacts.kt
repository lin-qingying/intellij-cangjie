/*
 * Copyright 2026 LinQingYing. and contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package org.cangnova.cangjie.macro.compiler

import java.nio.file.Files
import java.nio.file.Path

/**
 * 从 CJC 宏编译输出目录枚举宏动态库及其配套 CJO 文件。
 */
internal object MacroCompilerArtifacts {
    private val macroLibrarySuffixes = setOf(".dll", ".so", ".dylib")

    fun findIn(outputDirectory: Path): List<Path> {
        val files = Files.list(outputDirectory).use { paths ->
            paths.filter { Files.isRegularFile(it) }.toList()
        }
        val macroLibraries = files.filter { path ->
            val fileName = path.fileName.toString()
            fileName.startsWith("lib-macro_") && macroLibrarySuffixes.any { suffix ->
                fileName.endsWith(suffix, ignoreCase = true)
            }
        }
        val macroCjoNames = macroLibraries.mapTo(mutableSetOf()) { library ->
            library.fileName.toString()
                .removePrefix("lib-macro_")
                .substringBeforeLast('.') + ".cjo"
        }

        return files
            .filter { path -> path in macroLibraries || path.fileName.toString() in macroCjoNames }
            .sortedBy { it.fileName.toString() }
    }

    fun hasCompleteMacroArtifacts(outputDirectory: Path): Boolean {
        val files = Files.list(outputDirectory).use { paths ->
            paths.filter(Files::isRegularFile).toList()
        }
        val macroLibraries = files.filter { path ->
            val fileName = path.fileName.toString()
            fileName.startsWith("lib-macro_") && macroLibrarySuffixes.any { suffix ->
                fileName.endsWith(suffix, ignoreCase = true)
            }
        }

        return macroLibraries.isNotEmpty() && macroLibraries.all { library ->
            val cjoName = library.fileName.toString()
                .removePrefix("lib-macro_")
                .substringBeforeLast('.') + ".cjo"
            files.any { it.fileName.toString() == cjoName }
        }
    }
}
