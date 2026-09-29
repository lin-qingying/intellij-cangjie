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
@file:JvmName("LanguageVersionSettingsProviderUtils")
package org.cangnova.cangjie.ide.base.analysisApiPlatform.projectStructure

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceOrNull
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectRootModificationTracker
import com.intellij.openapi.util.Key
import com.intellij.psi.PsiElement
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import org.cangnova.cangjie.AnalysisFlag
import org.cangnova.cangjie.AnalysisFlags
import org.cangnova.cangjie.LanguageFeature
import org.cangnova.cangjie.LanguageVersion
import org.cangnova.cangjie.LanguageVersionSettings
import org.cangnova.cangjie.LanguageVersionSettingsImpl
import org.cangnova.cangjie.analysis.api.projectStructure.CaDanglingFileModule
import org.cangnova.cangjie.analysis.api.projectStructure.CaLibraryModule
import org.cangnova.cangjie.analysis.api.projectStructure.CaModule
import org.cangnova.cangjie.analysis.api.projectStructure.CaSourceModule
import org.cangnova.cangjie.facet.CangJieFacetModificationTracker
import org.cangnova.cangjie.facet.CangJieFacetSettingsProvider
import org.cangnova.cangjie.projectStructure.getCaModule
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly

private typealias LanguageFeatureMap = Map<LanguageFeature, LanguageFeature.State>
private typealias AnalysisFlagMap = Map<AnalysisFlag<*>, Any>

private val LANGUAGE_VERSION_SETTINGS = Key.create<LanguageVersionSettings>("LANGUAGE_VERSION_SETTINGS")

@TestOnly
@ApiStatus.Internal
fun <T> Module.withLanguageVersionSettings(value: LanguageVersionSettings, body: () -> T): T = try {
    putUserData(LANGUAGE_VERSION_SETTINGS, value)
    body()
} finally {
    putUserData(LANGUAGE_VERSION_SETTINGS, null)
}

val Module.languageVersionSettings: LanguageVersionSettings
    get() = LanguageVersionSettingsProvider.getInstance(project).get(this)

val Project.languageVersionSettings: LanguageVersionSettings
    get() = LanguageVersionSettingsProvider.getInstance(this).commonSettings

val PsiElement.languageVersionSettings: LanguageVersionSettings
    get() {
        return runReadAction {
            getCaModule(this.project, useSiteModule = null).languageVersionSettings
        }
    }

val CaModule.languageVersionSettings: LanguageVersionSettings
    get() = when (this) {
        is CaDanglingFileModule -> contextModule.languageVersionSettings
        is CaSourceModule -> languageVersionSettings
        is CaLibraryModule -> LanguageVersionSettingsProvider.getInstance(project).librarySettings
        else -> project.languageVersionSettings
    }

/**
 * 项目级仓颉语言版本设置提供器。
 *
 * 对位 Kotlin `org.jetbrains.kotlin.idea.base.projectStructure.LanguageVersionSettingsProvider`：
 * 1. 项目级设置（common / library）在编译器设置变更后失效重建；
 * 2. 模块级设置优先取显式配置（测试注入或 facet 设置），缺省回退项目级设置。
 *
 * 仓颉当前没有 Kotlin 的 compiler-arguments / JVM target 配置面，
 * 因此项目级计算只承载语言版本与 IDE 专用分析开关。
 */
@Service(Service.Level.PROJECT)
class LanguageVersionSettingsProvider(private val project: Project) : Disposable {
    init {
        project.messageBus.connect(this)
            .subscribe(CangJieCompilerSettingsListener.TOPIC, object : CangJieCompilerSettingsListener {
                override fun <T> settingsChanged(oldSettings: T?, newSettings: T?) {
                    _commonSettings = null
                    _librarySettings = null
                }
            })
    }

    companion object {
        fun getInstance(project: Project): LanguageVersionSettingsProvider = project.service()
    }

    @Volatile
    private var _commonSettings: LanguageVersionSettings? = null

    @Volatile
    private var _librarySettings: LanguageVersionSettings? = null

    val commonSettings: LanguageVersionSettings
        get() {
            _commonSettings?.let { return it }
            return computeProjectLanguageVersionSettings(useCommonFacetSettings = false).also { _commonSettings = it }
        }

    val librarySettings: LanguageVersionSettings
        get() {
            _librarySettings?.let { return it }
            return computeProjectLanguageVersionSettings(useCommonFacetSettings = true).also { _librarySettings = it }
        }

    fun get(module: Module): LanguageVersionSettings {
        return getSelf(module) ?: commonSettings
    }

    private fun getSelf(module: Module): LanguageVersionSettings? {
        return module.getUserData(LANGUAGE_VERSION_SETTINGS) ?: CachedValuesManager.getManager(project).getCachedValue(module) {
            CachedValueProvider.Result.create(
                computeModuleLanguageVersionSettings(module),
                CangJieCompilerSettingsTracker.getInstance(project),
                ProjectRootModificationTracker.getInstance(project),
                CangJieFacetModificationTracker.getInstance(project),
            )
        }
    }

    @Suppress("UNUSED_PARAMETER")
    private fun computeProjectLanguageVersionSettings(useCommonFacetSettings: Boolean): LanguageVersionSettings {
        val languageVersion = DefaultCangJieLanguageVersionProvider.getInstance()?.getDefaultLanguageVersion()
            ?: LanguageVersion.LATEST_STABLE

        // 仓颉 facet 当前不承载 analysisFlags / languageFeatures，
        // 因此项目级设置只合并 IDE 专用分析开关。
        val analysisFlags: AnalysisFlagMap = getIdeSpecificAnalysisFlags()
        val languageFeatures: LanguageFeatureMap = emptyMap()

        return LanguageVersionSettingsImpl(languageVersion, analysisFlags, languageFeatures)
    }

    private fun computeModuleLanguageVersionSettings(module: Module): LanguageVersionSettings? {
        val facetSettingsProvider = CangJieFacetSettingsProvider.getInstance(project) ?: return null
        if (facetSettingsProvider.getSettings(module) == null) {
            return null
        }

        val facetSettings = facetSettingsProvider.getInitializedSettings(module)
        if (facetSettings.useProjectSettings) {
            return null
        }

        // 仓颉 facet 没有 Kotlin 那套 languageLevel / apiLevel / mergedCompilerArguments，
        // 模块级显式设置暂无承载面，统一回退到项目级设置。
        return null
    }

    private fun getIdeSpecificAnalysisFlags(): AnalysisFlagMap {
        return LinkedHashMap<AnalysisFlag<*>, Any>().apply {
            set(AnalysisFlags.ideMode, true)
        }
    }

    override fun dispose() {}
}

internal interface DefaultCangJieLanguageVersionProvider {
    fun getDefaultLanguageVersion(): LanguageVersion

    companion object {
        fun getInstance(): DefaultCangJieLanguageVersionProvider? =
            serviceOrNull<DefaultCangJieLanguageVersionProvider>()
    }
}

internal class DefaultCangJieLanguageVersionProviderWithLatestVersion : DefaultCangJieLanguageVersionProvider {
    override fun getDefaultLanguageVersion(): LanguageVersion = LanguageVersion.LATEST_STABLE
}
