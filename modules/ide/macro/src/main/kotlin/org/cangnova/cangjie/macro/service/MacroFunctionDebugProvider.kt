/*
 * Copyright 2026 LinQingYing. and contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package org.cangnova.cangjie.macro.service

import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import org.cangnova.cangjie.result.CjResult

/** 宏函数级调试能力；只有能在调用前 attach 并保活执行进程的引擎才实现此接口。 */
interface MacroFunctionDebugProvider {
    suspend fun debugMacroAtOffset(
        project: Project,
        file: VirtualFile,
        offset: Int,
        options: MacroExpansionOptions,
    ): CjResult<Unit, MacroExpansionError>
}
