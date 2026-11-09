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
 * lambda 提示 provider（`providerId = cangjie.lambdas.hints`）。
 *
 * 目前只承载「隐式返回类型」一项：lambda 的返回值是函数体末表达式，源码既不写 `return`
 * 也不写类型。类型与参数名分别由 [CangJieTypeInlayHintsProvider]、
 * [CangJieParameterNameInlayHintsProvider] 承担，值提示由 [CangJieValueInlayHintsProvider] 承担。
 */
class CangJieLambdaInlayHintsProvider : CangJieSharedInlayHintsProvider() {
    override val options: CangJieInlayHintOptions = CangJieInlayHintOptions(
        showPropertyTypes = false,
        showLocalVariableTypes = false,
        showFunctionReturnTypes = false,
        showParameterNames = false,
        showRangeValues = false,
        showCallChainTypes = false,
        showAnnotationArgumentNames = false,
    )
}
