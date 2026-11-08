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

package org.cangnova.cangjie.cjpm.config.toml

import org.cangnova.cangjie.cjpm.project.model.toml.BinDependenciesConfig
import org.cangnova.cangjie.cjpm.project.model.toml.CjpmTomlConfig
import org.cangnova.cangjie.cjpm.project.model.toml.CjpmTomlMerger
import org.cangnova.cangjie.cjpm.project.model.toml.CompileMacros
import org.cangnova.cangjie.cjpm.project.model.toml.DependencyConfig

/** cjpm 构建模式，用于选择 target 段内的 debug/release 子配置。 */
enum class CjpmBuildMode {
    DEBUG,
    RELEASE,
}

/**
 * 单个目标平台合成后的有效配置视图（L0 配置合成层的输出）。
 *
 * 合成优先级（低 -> 高）：全局 `[dependencies]` -> `[target.<triple>]` -> 段内 debug/release 子配置。
 * 后者优先级更高：同名源码依赖被覆盖，二进制依赖 path/package 列表拼接去重。
 */
data class CjpmEffectiveTargetConfig(
    /** 目标平台三元组；null 表示该 manifest 未声明对应 target 段。 */
    val targetTriple: String?,
    /** 全局 + 平台段合并后的源码依赖。 */
    val dependencies: Map<String, DependencyConfig>,
    /** 全局 + 平台段合并后的测试依赖。 */
    val testDependencies: Map<String, DependencyConfig>,
    /** 平台段二进制依赖（path-option / package-option）；全局无此配置。 */
    val binDependencies: BinDependenciesConfig?,
    val compileOption: String?,
    val overrideCompileOption: String?,
    val linkOption: String?,
    val compileMacrosForTarget: CompileMacros?,
)

/**
 * 有效配置构建器：把 manifest 的全局配置与 `[target.<triple>]` 段合成为
 * [CjpmEffectiveTargetConfig]，供依赖解析与 LSP 初始化参数生成消费。
 *
 * 下游不应再直接读 `config.target[...]`，统一走本构建器（L2 多目标平台的唯一入口）。
 */
object CjpmEffectiveConfigBuilder {

    /**
     * 合成指定目标平台的有效配置。
     *
     * @param config 已解析的 cjpm.toml 配置
     * @param targetTriple 目标平台三元组（如 `x86_64-w64-mingw32`）；null 或未声明段时仅使用全局配置
     * @param buildMode 构建模式；非 null 时额外并入 target 段的 debug/release 子配置
     */
    fun forTarget(
        config: CjpmTomlConfig,
        targetTriple: String?,
        buildMode: CjpmBuildMode? = null,
    ): CjpmEffectiveTargetConfig {
        val targetConfig = targetTriple?.let { config.target[it] }
        val modeConfig = when (buildMode) {
            CjpmBuildMode.DEBUG -> targetConfig?.debug
            CjpmBuildMode.RELEASE -> targetConfig?.release
            null -> null
        }

        // 合成顺序：target 段 -> debug/release 子配置（后者优先级更高）
        val mergedTarget = when {
            targetConfig == null -> null
            modeConfig == null -> targetConfig
            else -> CjpmTomlMerger.mergeTargetConfig(targetConfig, modeConfig)
        }

        return CjpmEffectiveTargetConfig(
            targetTriple = targetTriple?.takeIf { mergedTarget != null },
            dependencies = CjpmTomlMerger.mergeDependencies(config.dependencies, mergedTarget?.dependencies.orEmpty()),
            testDependencies = CjpmTomlMerger.mergeDependencies(
                config.testDependencies,
                mergedTarget?.testDependencies.orEmpty()
            ),
            binDependencies = mergedTarget?.binDependencies,
            compileOption = mergedTarget?.compileOption,
            overrideCompileOption = mergedTarget?.overrideCompileOption,
            linkOption = mergedTarget?.linkOption,
            compileMacrosForTarget = mergedTarget?.compileMacrosForTarget,
        )
    }
}
