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
 * 链式调用提示 provider（`providerId = cangjie.call.chains.hints`）。
 *
 * 只承载「多行链每个环节的结果类型」一项，因此没有逐项开关，只受 provider 级开关控制。
 * 其余种类由 [CangJieTypeInlayHintsProvider]、[CangJieParameterNameInlayHintsProvider]、
 * [CangJieValueInlayHintsProvider]、[CangJieLambdaInlayHintsProvider] 承担。
 */
class CangJieCallChainInlayHintsProvider : CangJieSharedInlayHintsProvider() {
    override val options: CangJieInlayHintOptions = CangJieInlayHintOptions(
        showPropertyTypes = false,
        showLocalVariableTypes = false,
        showFunctionReturnTypes = false,
        showParameterNames = false,
        showRangeValues = false,
        showLambdaReturns = false,
        showAnnotationArgumentNames = false,
    )
}
