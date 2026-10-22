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

package org.cangnova.cangjie.macro.service

import com.intellij.openapi.components.Service
import com.intellij.openapi.Disposable
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import kotlinx.coroutines.CancellationException
import org.cangnova.cangjie.debugger.macro.MacroDebugSessionLauncher
import org.cangnova.cangjie.macro.cache.MacroExpansionCache
import org.cangnova.cangjie.macro.messages.CangJieMacroBundle
import org.cangnova.cangjie.psi.CjMacroExpression
import org.cangnova.cangjie.result.CjResult
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap

/** 按展开请求所需能力，从已确认可用的候选引擎中选择提供者。 */
internal fun selectProviderForOptions(
    configuredProvider: MacroExpansionProvider,
    availableAlternatives: List<MacroExpansionProvider>,
    options: MacroExpansionOptions,
): MacroExpansionProvider? {
    if (!options.recursive || configuredProvider.engine.supportsRecursiveExpansion) return configuredProvider
    return availableAlternatives.firstOrNull { it.engine.supportsRecursiveExpansion }
}

/**
 * 宏展开服务实现
 *
 * 通过 [org.cangnova.cangjie.macro.service.MacroExpansionProviderFactory] 扩展点管理宏展开引擎，支持动态注册任意数量的引擎。
 *
 * ## 引擎选择策略
 *
 * 1. 读取 [MacroExpansionSettings.preferredEngineId] 中保存的用户偏好
 * 2. 若有偏好且对应引擎可用 → 使用该引擎
 * 3. 若无偏好或偏好引擎不可用 → 使用标记了 [org.cangnova.cangjie.macro.service.MacroExpansionProviderFactory.isDefault] 的引擎
 * 4. 默认引擎失败时，自动回退到其他任意可用引擎
 *
 * ## 注册新引擎
 *
 * 实现 [org.cangnova.cangjie.macro.service.MacroExpansionProviderFactory] 并通过以下方式注册：
 *
 * ```xml
 * <extensions defaultExtensionNs="org.cangnova.cangjie">
 *     <macroExpansionProviderFactory
 *         implementation="com.example.MyProviderFactory"/>
 * </extensions>
 * ```
 *
 * 注册后，用户可在设置中选择或通过 [MacroExpansionSettings] 编程切换。
 */
@Service(Service.Level.PROJECT)
internal class MacroExpansionServiceImpl(private val project: Project) : MacroExpansionService, Disposable {

    private val logger = Logger.getInstance(MacroExpansionServiceImpl::class.java)

    private val cache = MacroExpansionCache.getInstance(project)

    /**
     * 已实例化的提供者缓存（按引擎 ID 索引）
     *
     * 懒创建：每个工厂首次被选中时调用 [org.cangnova.cangjie.macro.service.MacroExpansionProviderFactory.createProvider]。
     * 由于服务是项目级单例，此 Map 的生命周期与项目一致。
     */
    private val providerCache = ConcurrentHashMap<String, MacroExpansionProvider>()

    /** 最近宏展开请求仅保留有限数量，不保留调用源码或生成文本。 */
    private val recentRequests = MacroExpansionRequestHistory()

    /** 同一文件版本、选项和操作的并发展开共享一次 provider 执行。 */
    private val singleRequestDeduplicator = MacroExpansionRequestDeduplicator<
        MacroExpansionRequestKey,
        CjResult<MacroExpansionResult, MacroExpansionError>,
    >()
    private val fileRequestDeduplicator = MacroExpansionRequestDeduplicator<
        MacroExpansionRequestKey,
        CjResult<List<MacroExpansionResult>, MacroExpansionError>,
    >()

    /** 所有注册的工厂（从 EP 获取） */
    private val factories: List<MacroExpansionProviderFactory>
        get() = MacroExpansionProviderFactory.EP_NAME.extensionList

    /** 获取或创建提供者实例 */
    private fun getOrCreateProvider(factory: MacroExpansionProviderFactory): MacroExpansionProvider {
        return providerCache.computeIfAbsent(factory.engineId) { factory.createProvider(project) }
    }

    /**
     * 获取默认引擎提供者
     *
     * 查找第一个标记了 [org.cangnova.cangjie.macro.service.MacroExpansionProviderFactory.isDefault] 的工厂（按注册顺序）。
     * 若无默认工厂，则使用第一个注册的工厂。
     * 若无任何工厂注册，则抛出异常（插件配置错误）。
     */
    private fun getDefaultProvider(): MacroExpansionProvider {
        val defaultFactory = factories.firstOrNull { it.isDefault }
            ?: factories.firstOrNull()
            ?: error("未注册任何宏展开提供者工厂。请检查 macroExpansionProviderFactory 扩展点配置。")
        return getOrCreateProvider(defaultFactory)
    }

    /**
     * 根据用户持久化配置和引擎可用性选择主提供者
     *
     * 优先级：用户偏好（可用）→ 默认引擎
     */
    private fun selectProvider(): MacroExpansionProvider {
        val preferredId = MacroExpansionSettings.getInstance(project).preferredEngineId

        if (preferredId.isNotBlank()) {
            val preferredFactory = factories.firstOrNull { it.engineId == preferredId }
            if (preferredFactory != null) {
                val provider = getOrCreateProvider(preferredFactory)
                if (provider.isAvailable(project)) {
                    return provider
                }
                logger.warn("首选引擎 '$preferredId' 当前不可用，回退到默认引擎")
            } else {
                logger.warn("首选引擎 '$preferredId' 未注册（可能插件未加载），回退到默认引擎")
            }
        }

        return getDefaultProvider()
    }

    /** 只选择明确实现宏函数级调试契约且当前可用的 provider。 */
    private fun selectMacroFunctionDebugProvider(): MacroFunctionDebugProvider? {
        if (MacroDebugSessionLauncher.EP_NAME.extensionList.size != 1) return null
        val preferredId = MacroExpansionSettings.getInstance(project).preferredEngineId
        val orderedFactories = buildList {
            factories.firstOrNull { it.engineId == preferredId }?.let(::add)
            factories.filterNot { it.engineId == preferredId }.forEach(::add)
        }
        return orderedFactories.asSequence()
            .map(::getOrCreateProvider)
            .mapNotNull { provider ->
                (provider as? MacroFunctionDebugProvider)?.takeIf {
                    provider.engine.supportsMacroFunctionDebugging && provider.isAvailable(project)
                }
            }
            .firstOrNull()
    }

    override suspend fun expandMacro(
        macroExpression: CjMacroExpression,
        options: MacroExpansionOptions,
    ): CjResult<MacroExpansionResult, MacroExpansionError> {
        val file = macroExpression.containingFile?.virtualFile
            ?: return CjResult.Err(
                MacroExpansionError.InvalidMacroExpression(CangJieMacroBundle.message("macro.error.expression.no.file"))
            )
        return expandMacroAtOffset(file, macroExpression.textOffset, options)
    }

    override suspend fun expandMacroAtOffset(
        file: VirtualFile,
        offset: Int,
        options: MacroExpansionOptions,
    ): CjResult<MacroExpansionResult, MacroExpansionError> {
        val startedAt = Instant.now()
        val startedNanos = System.nanoTime()
        val sourceDocumentModificationStamp = cache.documentModificationStamp(file)
        val preferredEngineId = MacroExpansionSettings.getInstance(project).preferredEngineId
        if (options.useCache && !options.forceRecompile && !options.forceRefresh) {
            cache.get(file, offset, options, preferredEngineId)?.let { cached ->
                logger.debug("缓存命中: ${file.path}:$offset")
                val result = cached.asCachedResult()
                recordRequest("single", file, options, startedAt, startedNanos, listOf(result), cacheHit = true)
                return CjResult.Ok(result)
            }
        }

        val sharedResult = try {
            singleRequestDeduplicator.execute(requestKey("single", file, options, offset)) {
                executeWithFallback(options) { provider ->
                    provider.expandMacroAtOffset(project, file, offset, options)
                }
            }
        } catch (canceled: CancellationException) {
            recordRequest("single", file, options, startedAt, startedNanos, canceled = true)
            throw canceled
        } catch (canceled: ProcessCanceledException) {
            recordRequest("single", file, options, startedAt, startedNanos, canceled = true)
            throw canceled
        } catch (failure: Exception) {
            recordRequest("single", file, options, startedAt, startedNanos, unexpectedFailure = failure)
            throw failure
        }

        val providerResult = sharedResult.value
        val result = when (providerResult) {
            is CjResult.Ok -> CjResult.Ok(
                providerResult.ok.withSourceDocumentModificationStamp(sourceDocumentModificationStamp),
            )
            is CjResult.Err -> providerResult
        }
        when (result) {
            is CjResult.Ok -> recordRequest(
                "single", file, options, startedAt, startedNanos,
                listOf(result.ok), coalesced = sharedResult.joinedExistingRequest
            )
            is CjResult.Err -> recordRequest(
                "single", file, options, startedAt, startedNanos,
                error = result.err, coalesced = sharedResult.joinedExistingRequest
            )
        }

        if (result is CjResult.Ok &&
            options.useCache &&
            cache.documentModificationStamp(file) == sourceDocumentModificationStamp
        ) {
            cache.put(file, offset, result.ok, options, preferredEngineId)
        }
        return result
    }

    override suspend fun expandAllMacrosInFile(
        file: VirtualFile,
        options: MacroExpansionOptions,
    ): CjResult<List<MacroExpansionResult>, MacroExpansionError> {
        val startedAt = Instant.now()
        val startedNanos = System.nanoTime()
        val sourceDocumentModificationStamp = cache.documentModificationStamp(file)
        val preferredEngineId = MacroExpansionSettings.getInstance(project).preferredEngineId
        if (options.useCache && !options.forceRecompile && !options.forceRefresh) {
            cache.getForFile(file, options, preferredEngineId)?.let { cached ->
                logger.debug("文件缓存命中: ${file.path}")
                val results = cached.map { r ->
                    r.asCachedResult()
                }
                recordRequest("file", file, options, startedAt, startedNanos, results, cacheHit = true)
                return CjResult.Ok(results)
            }
        }

        val sharedResult = try {
            fileRequestDeduplicator.execute(requestKey("file", file, options)) {
                executeWithFallback(options) { provider ->
                    provider.expandAllMacrosInFile(project, file, options)
                }
            }
        } catch (canceled: CancellationException) {
            recordRequest("file", file, options, startedAt, startedNanos, canceled = true)
            throw canceled
        } catch (canceled: ProcessCanceledException) {
            recordRequest("file", file, options, startedAt, startedNanos, canceled = true)
            throw canceled
        } catch (failure: Exception) {
            recordRequest("file", file, options, startedAt, startedNanos, unexpectedFailure = failure)
            throw failure
        }

        val providerResult = sharedResult.value
        val result = when (providerResult) {
            is CjResult.Ok -> CjResult.Ok(
                providerResult.ok.map { expansion ->
                    expansion.withSourceDocumentModificationStamp(sourceDocumentModificationStamp)
                },
            )
            is CjResult.Err -> providerResult
        }
        when (result) {
            is CjResult.Ok -> recordRequest(
                "file", file, options, startedAt, startedNanos,
                result.ok, coalesced = sharedResult.joinedExistingRequest
            )
            is CjResult.Err -> recordRequest(
                "file", file, options, startedAt, startedNanos,
                error = result.err, coalesced = sharedResult.joinedExistingRequest
            )
        }

        if (result is CjResult.Ok &&
            options.useCache &&
            cache.documentModificationStamp(file) == sourceDocumentModificationStamp
        ) {
            cache.putForFile(file, result.ok, options, preferredEngineId)
        }
        return result
    }

    override fun isAvailable(): Boolean {
        return factories.any { factory ->
            getOrCreateProvider(factory).isAvailable(project)
        }
    }

    override fun isMacroFunctionDebugAvailable(): Boolean = selectMacroFunctionDebugProvider() != null

    override suspend fun debugMacroAtOffset(
        file: VirtualFile,
        offset: Int,
        options: MacroExpansionOptions,
    ): CjResult<Unit, MacroExpansionError> {
        val provider = selectMacroFunctionDebugProvider()
            ?: return CjResult.Err(
                MacroExpansionError.EngineCapabilityUnavailable(
                    CangJieMacroBundle.message("macro.capability.function.debugging"),
                    CangJieMacroBundle.message("macro.engine.lspMacroServer.name"),
                ),
            )
        return provider.debugMacroAtOffset(project, file, offset, options)
    }

    override fun clearCache() = cache.clearAll()

    override fun clearCacheForFile(file: VirtualFile) = cache.invalidateCacheForFile(file)

    override fun dispose() {
        providerCache.values.filterIsInstance<Disposable>().forEach(Disposable::dispose)
        providerCache.clear()
    }

    /**
     * 执行展开操作，并先满足请求声明的引擎能力，再按失败策略回退
     *
     * 能力选择：
     * - 递归请求要求引擎能递归展开并返回嵌套来源区间；配置引擎不具备该能力时，
     *   选择首个可用且具备能力的引擎。
     * - 没有可用的能力匹配引擎时返回能力缺失错误，不把单层结果伪装成递归结果。
     *
     * 失败回退条件：
     * - 用户**未**显式选择引擎（使用默认引擎）
     * - 主引擎返回 [MacroExpansionError.CompilerUnavailable]、
     *   [MacroExpansionError.InternalError] 或 [MacroExpansionError.Timeout]
     *
     * 失败回退只会尝试满足本次请求能力要求的引擎。显式引擎偏好仍约束一般失败回退，
     * 但不会让不支持递归的引擎假称满足递归请求。
     */
    private suspend fun <T> executeWithFallback(
        options: MacroExpansionOptions,
        action: suspend (MacroExpansionProvider) -> CjResult<T, MacroExpansionError>,
    ): CjResult<T, MacroExpansionError> {
        val configuredPrimary = selectProvider()
        val alternatives = if (options.recursive && !configuredPrimary.engine.supportsRecursiveExpansion) {
            factories.asSequence()
                .filter { it.engineId != configuredPrimary.engine.id }
                .map(::getOrCreateProvider)
                .filter { it.engine.supportsRecursiveExpansion && it.isAvailable(project) }
                .toList()
        } else {
            emptyList()
        }
        val primary = selectProviderForOptions(configuredPrimary, alternatives, options)
            ?: return CjResult.Err(
                MacroExpansionError.EngineCapabilityUnavailable(
                    CangJieMacroBundle.message("macro.capability.recursive.expansion"),
                    configuredPrimary.name,
                ),
            )
        if (primary !== configuredPrimary) {
            logger.info(
                "${configuredPrimary.name} does not support recursive macro expansion; " +
                    "using ${primary.name} for this request",
            )
        }
        if (!primary.isAvailable(project)) {
            return CjResult.Err(MacroExpansionError.CompilerUnavailable(CangJieMacroBundle.message("macro.error.provider.unavailable", primary.name)))
        }

        val primaryResult = action(primary)

        // 用户显式选择了引擎时，尊重用户选择，不自动切换到其他引擎
        val hasExplicitPreference = MacroExpansionSettings.getInstance(project).preferredEngineId.isNotBlank()
        if (!hasExplicitPreference && primaryResult is CjResult.Err && shouldFallback(primaryResult.err)) {
            // 依次尝试其他可用引擎（排除已失败的主引擎）
            val fallbackProvider = factories
                .filter { it.engineId != primary.engine.id }
                .map { getOrCreateProvider(it) }
                .firstOrNull {
                    (!options.recursive || it.engine.supportsRecursiveExpansion) && it.isAvailable(project)
                }

            if (fallbackProvider != null) {
                logger.warn(
                    "${primary.name} 失败 (${primaryResult.err.message})，" +
                        "尝试备用引擎 ${fallbackProvider.name}"
                )
                return action(fallbackProvider)
            }
        }

        return primaryResult
    }

    /** 判断是否应该触发回退 */
    private fun shouldFallback(error: MacroExpansionError): Boolean = when (error) {
        is MacroExpansionError.CompilerUnavailable,
        is MacroExpansionError.InternalError,
        is MacroExpansionError.Timeout -> true
        else -> false
    }

    /**
     * 获取当前服务诊断信息
     */
    override fun getDiagnostics(): MacroExpansionDiagnostics {
        val activeEngineId = selectProvider().engine.id
        val allEngines = factories.map { factory ->
            val provider = getOrCreateProvider(factory)
            MacroEngineStatus(
                engineId = factory.engineId,
                available = provider.isAvailable(project),
                isDefault = factory.isDefault,
                isActive = factory.engineId == activeEngineId,
            )
        }
        val cacheStats = cache.getStats()
        return MacroExpansionDiagnostics(
            capturedAt = Instant.now(),
            engines = allEngines,
            cacheStats = MacroCacheStatus(
                singleMacroEntries = cacheStats.singleMacroCacheSize,
                fileEntries = cacheStats.fileCacheSize,
            ),
            recentRequests = recentRequests.snapshot(),
        )
    }

    private fun requestKey(
        operation: String,
        file: VirtualFile,
        options: MacroExpansionOptions,
        offset: Int? = null,
    ): MacroExpansionRequestKey = MacroExpansionRequestKey(
        operation = operation,
        filePath = file.path,
        modificationStamp = file.modificationStamp,
        documentModificationStamp = cache.documentModificationStamp(file),
        offset = offset,
        options = options,
        preferredEngineId = MacroExpansionSettings.getInstance(project).preferredEngineId,
    )

    private fun recordRequest(
        operation: String,
        file: VirtualFile,
        options: MacroExpansionOptions,
        startedAt: Instant,
        startedNanos: Long,
        results: List<MacroExpansionResult> = emptyList(),
        error: MacroExpansionError? = null,
        unexpectedFailure: Throwable? = null,
        cacheHit: Boolean = false,
        canceled: Boolean = false,
        coalesced: Boolean = false,
    ) {
        val source = results.firstOrNull()?.source
        val engineId = when (source) {
            is MacroExpansionSource.Engine -> source.engine.id
            is MacroExpansionSource.Cache -> source.originalEngine?.id
            null -> null
        }
        val log = MacroExpansionRequestLog(
            startedAt = startedAt,
            operation = operation,
            filePath = file.path,
            durationMs = ((System.nanoTime() - startedNanos) / 1_000_000).coerceAtLeast(0),
            outcome = when {
                canceled -> MacroExpansionRequestLog.Outcome.CANCELED
                cacheHit -> MacroExpansionRequestLog.Outcome.CACHE_HIT
                coalesced -> MacroExpansionRequestLog.Outcome.COALESCED
                error != null || unexpectedFailure != null -> MacroExpansionRequestLog.Outcome.FAILURE
                else -> MacroExpansionRequestLog.Outcome.SUCCESS
            },
            engineId = engineId,
            macroCount = results.size,
            recursive = options.recursive,
            timeoutMs = options.timeoutMs,
            failureKind = error?.failureKind
                ?: unexpectedFailure?.let { MacroFailureKind.UNKNOWN },
            failureMessage = error?.message ?: unexpectedFailure?.let { failure ->
                "${failure::class.simpleName}: ${failure.message.orEmpty()}"
            },
        )
        recentRequests.add(log)
    }

    private data class MacroExpansionRequestKey(
        val operation: String,
        val filePath: String,
        val modificationStamp: Long,
        val documentModificationStamp: Long,
        val offset: Int?,
        val options: MacroExpansionOptions,
        val preferredEngineId: String,
    )
}
