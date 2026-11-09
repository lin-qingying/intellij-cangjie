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
 * 参数名提示 provider（`providerId = cangjie.parameters.hints`）。
 *
 * 只开参数名开关：类型提示由 [CangJieTypeInlayHintsProvider] 承担，
 * 区间开闭性由 [CangJieValueInlayHintsProvider] 承担。
 */
class CangJieParameterNameInlayHintsProvider : CangJieSharedInlayHintsProvider() {
    override val options: CangJieInlayHintOptions = CangJieInlayHintOptions(
        showPropertyTypes = false,
        showLocalVariableTypes = false,
        showFunctionReturnTypes = false,
        showRangeValues = false,
        showLambdaReturns = false,
        showCallChainTypes = false,
        showAnnotationArgumentNames = false,
    )
}
