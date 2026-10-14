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
 */

package org.cangnova.cangjie.macro.compiler

import org.cangnova.cangjie.cjpm.toml.CjpmMacroDebugOption

/** CJPM `compile-option` 的宏调试开关；只处理独立的编译器参数 token。 */
internal object MacroDebugBuildOption {
    const val OPTION = CjpmMacroDebugOption.OPTION

    fun isEnabled(options: String): Boolean = CjpmMacroDebugOption.isEnabled(options)

    fun toggleTomlLiteral(literalText: String): String? =
        CjpmMacroDebugOption.updateTomlLiteralForToggle(literalText)
}
