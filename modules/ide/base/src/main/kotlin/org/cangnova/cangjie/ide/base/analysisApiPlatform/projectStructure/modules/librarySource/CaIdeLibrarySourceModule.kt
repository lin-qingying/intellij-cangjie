package org.cangnova.cangjie.ide.base.analysisApiPlatform.projectStructure.modules.librarySource

import com.intellij.platform.workspace.jps.entities.LibraryRootTypeId
import com.intellij.psi.PsiFileSystemItem
import org.cangnova.cangjie.ide.base.analysisApiPlatform.projectStructure.modules.library.CaIdeLibraryModule

/**
 * IDE 中的库源码模块。
 *
 * 库源码不是普通项目源码，它必须通过 [binaryLibraryModule] 与真实库产物绑定，
 * 否则 low-level resolve 会把“查看库源码”误判为“项目源码 use-site”。
 */
internal class CaIdeLibrarySourceModule(
    binaryLibraryModule: CaIdeLibraryModule,
) : CaIdeLibrarySourceModuleBase(
    binaryLibraryModule = binaryLibraryModule,
) {
    /**
     * 仅缓存非空且仍然有效的源码根：冷启动阶段 VFS 尚未加载完库源码目录时 `computeRoots`
     * 可能短暂返回空列表，不能用 `by lazy` 把该中间态永久固化到模块实例上。
     */
    @Volatile
    private var cachedSourceRoots: List<PsiFileSystemItem>? = null

    override val sourceRoots: List<PsiFileSystemItem>
        get() {
            cachedSourceRoots?.let { cached ->
                if (cached.all { it.isValid }) return cached
            }
            val computed = binaryLibraryModule.computeRoots(LibraryRootTypeId.SOURCES)
            if (computed.isNotEmpty()) {
                cachedSourceRoots = computed
            }
            return computed
        }

    override val stableModuleName: String
        get() = "ide-library-source:${binaryLibraryModule.entityId.presentableName}"

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        return other is CaIdeLibrarySourceModule && binaryLibraryModule == other.binaryLibraryModule
    }

    override fun hashCode(): Int {
        return binaryLibraryModule.hashCode()
    }
}
