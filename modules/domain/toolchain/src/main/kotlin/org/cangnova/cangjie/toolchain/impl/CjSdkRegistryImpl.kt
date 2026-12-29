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

package org.cangnova.cangjie.toolchain.impl

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.util.SystemInfo
import com.intellij.util.text.SemVer
import org.cangnova.cangjie.toolchain.CangJieSdkVersion
import org.cangnova.cangjie.toolchain.api.CjSdk
import org.cangnova.cangjie.toolchain.api.CjSdkDetector
import org.cangnova.cangjie.toolchain.api.CjSdkRegistry
import org.cangnova.cangjie.toolchain.utils.SdkVersionParser
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * 已探测 SDK 元数据的持久化缓存，避免服务冷启动 `loadState()` 阶段同步启动 `cjc --version` 子进程。
 *
 * 通过 `cjc` 可执行文件的修改时间与文件大小作为轻量指纹校验：指纹一致时直接零进程恢复完整 [CjSdk]；
 * 指纹缺失或变化时先返回可用占位实例，再在后台线程池异步刷新版本并落盘。
 */
internal data class CjSdkMetadataState(
    var name: String = "",
    var versionText: String = "",
    var targetPlatform: String = "",
    var type: String? = null,
    var cjcLastModifiedMillis: Long = -1L,
    var cjcFileSize: Long = -1L,
) {
    fun matchesFingerprint(fingerprint: CjcBinaryFingerprint): Boolean =
        cjcLastModifiedMillis == fingerprint.lastModifiedMillis &&
            cjcFileSize == fingerprint.fileSize

    fun toSdkVersion(): CangJieSdkVersion? {
        if (versionText.isBlank() || targetPlatform.isBlank()) return null
        val semVer = SemVer.parseFromText(versionText) ?: return null
        return CangJieSdkVersion(
            semver = semVer,
            targetPlatform = targetPlatform,
            type = type?.takeIf(String::isNotBlank),
        )
    }
}

internal data class CjcBinaryFingerprint(
    val lastModifiedMillis: Long,
    val fileSize: Long,
)

/**
 * SDK 注册中心的持久化状态
 */
internal data class CjSdkRegistryState(
    /**
     * 已注册的 SDK 路径列表
     * 存储格式: Map<SDK ID, SDK 根路径>
     */
    var sdkPaths: MutableMap<String, String> = mutableMapOf(),

    /**
     * SDK 自定义名称
     * 存储格式: Map<SDK ID, 自定义名称>
     */
    var customNames: MutableMap<String, String> = mutableMapOf(),

    /**
     * SDK 已探测版本与二进制指纹缓存
     * 存储格式: Map<SDK ID, 元数据缓存>
     */
    var sdkMetadata: MutableMap<String, CjSdkMetadataState> = mutableMapOf(),
)

/**
 * SDK 注册中心的默认实现
 *
 * 使用 IntelliJ Platform 的持久化机制存储 SDK 信息。
 *
 * 架构约束：`loadState()` 可能在可取消读动作（例如启动期恢复 `.cjo` 编辑器）内由首次
 * `getService(CjSdkRegistry)` 触发，因此绝不在 `loadState()` 中同步启动 `cjc --version` 外部进程；
 * 已缓存指纹命中时直接零子进程恢复，缺失或陈旧时先发布可用 SDK 路径并在后台线程异步探测版本。
 */
@State(
    name = "CangJieSdkRegistry",
    storages = [Storage("cangjie-sdks.xml")]
)
internal class CjSdkRegistryImpl internal constructor(
    private val detectorProvider: () -> CjSdkDetector,
    private val backgroundExecutor: (() -> Unit) -> Unit,
) : CjSdkRegistry, PersistentStateComponent<CjSdkRegistryState> {

    @Suppress("unused")
    constructor() : this(
        detectorProvider = { CjSdkDetector.getInstance() ?: error("No SDK detector registered") },
        backgroundExecutor = ::executeInBackground,
    )

    private val stateLock = Any()
    private var state = CjSdkRegistryState()
    private val sdkCache = ConcurrentHashMap<String, CjSdk>()
    private val pendingRefreshes = ConcurrentHashMap<String, CompletableFuture<Unit>>()
    private val detector: CjSdkDetector
        get() = detectorProvider()

    override fun getState(): CjSdkRegistryState = synchronized(stateLock) {
        CjSdkRegistryState(
            sdkPaths = LinkedHashMap(state.sdkPaths),
            customNames = LinkedHashMap(state.customNames),
            sdkMetadata = state.sdkMetadata.mapValuesTo(LinkedHashMap()) { (_, meta) -> meta.copy() },
        )
    }

    override fun loadState(state: CjSdkRegistryState) {
        synchronized(stateLock) {
            this.state = CjSdkRegistryState(
                sdkPaths = LinkedHashMap(state.sdkPaths),
                customNames = LinkedHashMap(state.customNames),
                sdkMetadata = state.sdkMetadata.mapValuesTo(LinkedHashMap()) { (_, meta) -> meta.copy() },
            )
        }
        restoreSdksFromStateWithoutSubprocess()
    }

    override fun getAllSdks(): List<CjSdk> {
        awaitPendingRefreshesIfSafe(null)
        return sdkCache.values.toList()
    }

    override fun getSdk(id: String): CjSdk? {
        awaitPendingRefreshesIfSafe(id)
        return sdkCache[id]
    }

    override fun getSdkByPath(homePath: Path): CjSdk? {
        awaitPendingRefreshesIfSafe(null)
        val normalizedPath = homePath.toAbsolutePath().normalize().toString()
        return sdkCache.values.find {
            it.homePath.toAbsolutePath().normalize().toString() == normalizedPath
        }
    }

    override fun registerSdk(sdk: CjSdk): Boolean {
        if (sdkCache.putIfAbsent(sdk.id, sdk) != null) {
            return false
        }

        val metadata = buildMetadataState(sdk)
        synchronized(stateLock) {
            state.sdkPaths[sdk.id] = sdk.homePath.toString()
            if (metadata != null) {
                state.sdkMetadata[sdk.id] = metadata
            }
        }
        return true
    }

    override fun registerSdkPath(homePath: Path, customName: String?): CjSdk? {
        // 检查是否已注册；若历史缓存中的条目尚未解析出版本或曾因冷启动探测失败而失效，则主动重探自愈。
        val existingSdk = getSdkByPath(homePath)
        if (existingSdk != null) {
            if (existingSdk.isValid && existingSdk.version != null) {
                return existingSdk
            }
            return refreshSdk(existingSdk.id) ?: existingSdk
        }

        // 创建 SDK 实例
        val sdk = detector.createSdk(homePath, customName) ?: return null

        // 注册 SDK
        if (!registerSdk(sdk)) {
            return null
        }

        // 保存自定义名称
        if (customName != null) {
            synchronized(stateLock) {
                state.customNames[sdk.id] = customName
            }
        }

        return sdk
    }

    override fun unregisterSdk(id: String): Boolean {
        pendingRefreshes.remove(id)?.complete(Unit)
        if (sdkCache.remove(id) == null) {
            return false
        }

        synchronized(stateLock) {
            state.sdkPaths.remove(id)
            state.customNames.remove(id)
            state.sdkMetadata.remove(id)
        }
        return true
    }

    override fun isSdkRegistered(id: String): Boolean {
        return sdkCache.containsKey(id)
    }

    override fun isSdkPathRegistered(homePath: Path): Boolean {
        return getSdkByPath(homePath) != null
    }

    override fun refreshAllSdks() {
        reloadSdksFromState()
    }

    override fun refreshSdk(id: String): CjSdk? {
        val (pathStr, customName) = synchronized(stateLock) {
            state.sdkPaths[id] to state.customNames[id]
        }
        if (pathStr == null) return null
        val homePath = Paths.get(pathStr)

        val detected = detector.createSdk(homePath, customName) ?: return null
        val sdk = if (detected.id == id) detected else detected.copy(id = id)
        val metadata = buildMetadataState(sdk)
        synchronized(stateLock) {
            if (state.sdkPaths[id] == pathStr) {
                sdkCache[id] = sdk
                if (metadata != null) {
                    state.sdkMetadata[id] = metadata
                } else {
                    state.sdkMetadata.remove(id)
                }
            }
        }
        return sdk
    }

    /**
     * 零外部进程地从持久化状态恢复 SDK 缓存，并对缺少元数据或二进制指纹已变化的条目触发后台异步探测。
     */
    private fun restoreSdksFromStateWithoutSubprocess() {
        val snapshot = synchronized(stateLock) {
            Triple(
                state.sdkPaths.toMap(),
                state.customNames.toMap(),
                state.sdkMetadata.mapValues { (_, meta) -> meta.copy() },
            )
        }
        val (paths, names, metadataMap) = snapshot
        val rebuilt = LinkedHashMap<String, CjSdk>(paths.size)
        val staleEntries = ArrayList<StaleSdkEntry>()

        for ((id, pathStr) in paths) {
            try {
                val homePath = Paths.get(pathStr)
                if (!detector.isValidSdk(homePath)) continue

                val customName = names[id]
                val cachedMeta = metadataMap[id]
                val cachedVersion = cachedMeta?.toSdkVersion()
                val fingerprint = readCjcBinaryFingerprint(homePath)
                val cacheHit = cachedMeta != null &&
                    cachedVersion != null &&
                    fingerprint != null &&
                    cachedMeta.matchesFingerprint(fingerprint)

                val displayName = customName
                    ?: cachedMeta?.name?.takeIf(String::isNotBlank)
                    ?: cachedVersion?.let(SdkVersionParser::generateSdkName)
                    ?: id

                rebuilt[id] = CjSdk(
                    id = id,
                    name = displayName,
                    homePath = homePath,
                    version = cachedVersion,
                    isValid = true,
                )

                if (!cacheHit) {
                    staleEntries.add(StaleSdkEntry(id = id, pathStr = pathStr, homePath = homePath, customName = customName))
                }
            } catch (e: ProcessCanceledException) {
                throw e
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // 忽略无效的路径
            }
        }

        sdkCache.keys.retainAll(rebuilt.keys)
        sdkCache.putAll(rebuilt)

        // 清理已不存在 SDK 的挂起探测任务
        val activeIds = rebuilt.keys
        pendingRefreshes.entries.removeIf { (id, future) ->
            if (id !in activeIds) {
                future.complete(Unit)
                true
            } else {
                false
            }
        }

        if (staleEntries.isNotEmpty()) {
            scheduleBackgroundProbe(staleEntries)
        }
    }

    private fun scheduleBackgroundProbe(staleEntries: List<StaleSdkEntry>) {
        // 每个陈旧 SDK 独立派发后台任务并行探测，避免多个冷启动 SDK 串行累加超时。
        for (entry in staleEntries) {
            val future = CompletableFuture<Unit>()
            pendingRefreshes.put(entry.id, future)?.complete(Unit)

            backgroundExecutor {
                try {
                    val stillRegistered = synchronized(stateLock) {
                        state.sdkPaths[entry.id] == entry.pathStr
                    }
                    if (!stillRegistered) return@backgroundExecutor

                    val detected = detector.createSdk(entry.homePath, entry.customName) ?: return@backgroundExecutor
                    if (!detected.isValid || detected.version == null) {
                        // 若 SDK 目录与 cjc 可执行文件仍有效，说明大概率是冷启动瞬时超时或启动期瞬态故障：
                        // 绝不用 `isValid = false / Unknown` 覆盖毒化缓存，保留现有条目等待后续显式刷新自愈。
                        if (detector.isValidSdk(entry.homePath)) {
                            LOG.warn(
                                "Background version probe failed for structurally valid SDK '${entry.id}' " +
                                    "at ${entry.homePath}; keeping existing cache entry without poisoning",
                            )
                            return@backgroundExecutor
                        }
                    }

                    val refreshed = if (detected.id == entry.id) detected else detected.copy(id = entry.id)
                    val metadata = buildMetadataState(refreshed)
                    synchronized(stateLock) {
                        if (state.sdkPaths[entry.id] == entry.pathStr) {
                            sdkCache[entry.id] = refreshed
                            if (metadata != null) {
                                state.sdkMetadata[entry.id] = metadata
                            }
                        }
                    }
                } catch (e: Exception) {
                    LOG.warn("Background version probe raised exception for SDK '${entry.id}' at ${entry.homePath}", e)
                } finally {
                    future.complete(Unit)
                    pendingRefreshes.remove(entry.id, future)
                }
            }
        }
    }

    /**
     * 在安全上下文（非 EDT、非读动作）中短时等待首次后台探测完成，使项目同步/依赖解析拿到精确版本；
     * 在 EDT 或读动作中绝不阻塞，直接返回已就绪的缓存实例。
     */
    private fun awaitPendingRefreshesIfSafe(targetId: String?) {
        if (pendingRefreshes.isEmpty()) return
        val app = ApplicationManager.getApplication() ?: return
        if (app.isDispatchThread || app.isReadAccessAllowed) return

        val futures = if (targetId != null) {
            listOfNotNull(pendingRefreshes[targetId])
        } else {
            pendingRefreshes.values.toList()
        }
        if (futures.isEmpty()) return

        val deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(BACKGROUND_PROBE_AWAIT_TIMEOUT_SECONDS)
        for (future in futures) {
            while (!future.isDone && System.nanoTime() < deadlineNanos) {
                ProgressManager.checkCanceled()
                try {
                    future.get(20L, TimeUnit.MILLISECONDS)
                } catch (_: TimeoutException) {
                    // 继续轮询以响应取消信号
                } catch (_: Exception) {
                    break
                }
            }
        }
    }

    /**
     * 从持久化状态重新加载所有 SDK（显式刷新路径）：先在本地 Map 构建新快照再增量同步，避免 clear() 造成并发读空窗口。
     */
    private fun reloadSdksFromState() {
        val snapshot = synchronized(stateLock) {
            state.sdkPaths.toMap() to state.customNames.toMap()
        }
        val (paths, names) = snapshot
        val rebuilt = LinkedHashMap<String, CjSdk>(paths.size)
        val rebuiltMetadata = LinkedHashMap<String, CjSdkMetadataState>(paths.size)

        for ((id, pathStr) in paths) {
            try {
                val homePath = Paths.get(pathStr)
                val customName = names[id]
                detector.createSdk(homePath, customName)?.let { detected ->
                    val sdk = if (detected.id == id) detected else detected.copy(id = id)
                    rebuilt[id] = sdk
                    buildMetadataState(sdk)?.let { rebuiltMetadata[id] = it }
                }
            } catch (e: ProcessCanceledException) {
                throw e
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // 忽略无效的路径
            }
        }
        sdkCache.keys.retainAll(rebuilt.keys)
        sdkCache.putAll(rebuilt)
        synchronized(stateLock) {
            rebuiltMetadata.forEach { (id, meta) ->
                if (state.sdkPaths[id] == paths[id]) {
                    state.sdkMetadata[id] = meta
                }
            }
        }
    }

    private fun buildMetadataState(sdk: CjSdk): CjSdkMetadataState? {
        val version = sdk.version ?: return null
        val fingerprint = readCjcBinaryFingerprint(sdk.homePath) ?: return null
        return CjSdkMetadataState(
            name = sdk.name,
            versionText = version.semver.parsedVersion,
            targetPlatform = version.targetPlatform,
            type = version.type,
            cjcLastModifiedMillis = fingerprint.lastModifiedMillis,
            cjcFileSize = fingerprint.fileSize,
        )
    }

    private data class StaleSdkEntry(
        val id: String,
        val pathStr: String,
        val homePath: Path,
        val customName: String?,
    )

    internal companion object {
        private val LOG = logger<CjSdkRegistryImpl>()
        private const val BACKGROUND_PROBE_AWAIT_TIMEOUT_SECONDS: Long = 16L

        internal fun readCjcBinaryFingerprint(homePath: Path): CjcBinaryFingerprint? {
            val executableName = if (SystemInfo.isWindows) "cjc.exe" else "cjc"
            val cjcPath = homePath.resolve("bin").resolve(executableName)
            return try {
                val attrs = Files.readAttributes(cjcPath, BasicFileAttributes::class.java)
                if (!attrs.isRegularFile) {
                    null
                } else {
                    CjcBinaryFingerprint(
                        lastModifiedMillis = attrs.lastModifiedTime().toMillis(),
                        fileSize = attrs.size(),
                    )
                }
            } catch (_: Exception) {
                null
            }
        }

        private fun executeInBackground(task: () -> Unit) {
            val app = ApplicationManager.getApplication()
            if (app != null) {
                app.executeOnPooledThread(task)
            } else {
                CompletableFuture.runAsync(task)
            }
        }
    }
}
