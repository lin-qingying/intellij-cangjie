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

package org.cangnova.cangjie.ide.hints

import org.cangnova.cangjie.codeinsight.hints.CangJieInlayHintOptions

/**
 * 注解实参名提示 provider（`providerId = cangjie.annotations.hints`）。
 *
 * 只承载「注解位置实参对应的形参名」一项。调用点参数名由
 * [CangJieParameterNameInlayHintsProvider] 承担，两者刻意分成两个 provider：
 * 注解里的实参往往远离声明，用户可能只想要其中一类。
 */
class CangJieAnnotationInlayHintsProvider : CangJieSharedInlayHintsProvider() {
    override val options: CangJieInlayHintOptions = CangJieInlayHintOptions(
        showPropertyTypes = false,
        showLocalVariableTypes = false,
        showFunctionReturnTypes = false,
        showParameterNames = false,
        showRangeValues = false,
        showLambdaReturns = false,
        showCallChainTypes = false,
    )
}
