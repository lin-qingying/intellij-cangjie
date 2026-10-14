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

import java.nio.file.Path

/** 编译宏库的参数集中构造，确保普通构建与调试构建共享同一调用协议。 */
internal object MacroCompilerArguments {
    fun compilePackage(packageDir: String, outputDir: Path, debugSymbols: Boolean): List<String> = buildList {
        add("-p")
        add(packageDir)
        add("--compile-macro")
        if (debugSymbols) {
            add("-g")
            add("-O0")
        }
        add("-o")
        add(outputDir.toString())
    }
}
