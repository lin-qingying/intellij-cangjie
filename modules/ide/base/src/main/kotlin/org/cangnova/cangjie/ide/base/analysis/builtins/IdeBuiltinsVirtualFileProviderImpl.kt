package org.cangnova.cangjie.ide.base.analysis.builtins

import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.search.GlobalSearchScope
import org.cangnova.cangjie.analysis.decompiled.psi.BuiltinsVirtualFileProviderBaseImpl
import org.cangnova.cangjie.toolchain.api.CjProjectSdkConfig
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.pathString

/**
 * IDE 插件侧的 builtins root 提供者。
 *
 * Kotlin IDEA 插件在插件层提供 `IdeBuiltInsVirtualFileProviderImpl`，
 * 仓颉这里同样由 IDE 插件层负责把 toolchain 的标准库根暴露给 Analysis API /
 * decompiled / low-level CFIR，而不是继续沿用 CLI 环境变量语义。
 */
class IdeBuiltinsVirtualFileProviderImpl : BuiltinsVirtualFileProviderBaseImpl() {
    /**
     * stdlib 根解析缓存，键是 SDK 身份而非工程。
     *
     * 解析一次根要走 SDK 服务查找、`CjSdk.stdlibPath` 里的 `Files.exists` 与 VFS 查找；
     * 而 `isInBuiltinRoot` 在依赖图重建时会被逐个 `.cjo` 高频调用，且依赖图重建落在
     * 每次按键的写动作尾部（快照按 PSI 修改计数失效）。不缓存的话一次按键能把同样的
     * 磁盘 stat 重复上百次，表现为输入卡顿。
     *
     * 键只含 `sdkId` 与 `homePath` 两个廉价字段：读 SDK 实例是一次 map 查找，
     * 不触碰磁盘，因此命中缓存时完全不产生 I/O。同一 SDK 在多个工程间共享同一条目，
     * 也不会把工程对象留在这张应用级表里。切换 SDK 或改动 SDK home 都会换键并重新解析。
     */
    private val stdlibRootCache = ConcurrentHashMap<StdlibRootCacheKey, VirtualFile>()

    override fun getBuiltinRootVirtualFiles(): Set<VirtualFile> {
        return ProjectManager.getInstance().openProjects
            .asSequence()
            .filter { project -> !project.isDisposed }
            .mapNotNull(::resolveStdlibRoot)
            .toCollection(linkedSetOf())
    }

    override fun getBuiltinRootVirtualFiles(project: Project): Set<VirtualFile> {
        if (project.isDisposed) return emptySet()
        return listOfNotNull(resolveStdlibRoot(project)).toCollection(linkedSetOf())
    }

    override fun createBuiltinsScope(project: Project): GlobalSearchScope {
        val projectRoots = getBuiltinVirtualFiles(project)
        return GlobalSearchScope.filesScope(project, projectRoots)
    }

    private fun resolveStdlibRoot(project: Project): VirtualFile? {
        // SDK 有效性先于缓存命中判定；失效 SDK 不能继续贡献先前缓存的 builtins 根。
        val sdk = CjProjectSdkConfig.getInstance(project).getProjectSdk()?.takeIf { it.isValid } ?: return null
        val cacheKey = StdlibRootCacheKey(sdk.id, sdk.homePath)
        stdlibRootCache[cacheKey]?.let { cached ->
            if (cached.isValid) return cached
            stdlibRootCache.remove(cacheKey, cached)
        }

        val path = sdk.stdlibPathOrNull?.pathString ?: return null
        // 解析失败不写缓存：SDK 目录刚落地时 VFS 可能尚未就绪，缓存 null 会把一次性的
        // 未就绪固化成永久缺失。代价只是重复一次失败解析，而成功路径才是热路径。
        val root = resolveLocalRootVirtualFile(path) ?: run {
            logger<IdeBuiltinsVirtualFileProviderImpl>().warn(
                "Cannot resolve stdlib path from toolchain `${sdk.name}`: $path",
            )
            return null
        }
        stdlibRootCache[cacheKey] = root
        return root
    }

    private data class StdlibRootCacheKey(val sdkId: String, val homePath: Path)
}
