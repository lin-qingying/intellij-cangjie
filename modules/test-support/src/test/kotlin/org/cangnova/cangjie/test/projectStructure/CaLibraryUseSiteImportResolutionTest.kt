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

@file:OptIn(
    org.cangnova.cangjie.analysis.api.CaImplementationDetail::class,
    org.cangnova.cangjie.analysis.api.CaPlatformInterface::class,
    org.cangnova.cangjie.analysis.api.CaExperimentalApi::class,
)

package org.cangnova.cangjie.test.projectStructure

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import com.intellij.psi.util.PsiTreeUtil
import org.cangnova.cangjie.analysis.api.analyze
import org.cangnova.cangjie.analysis.api.platform.projectStructure.CaModuleProvider
import org.cangnova.cangjie.analysis.api.platform.projectStructure.CaResolutionScope
import org.cangnova.cangjie.analysis.api.platform.projectStructure.CaResolutionScopeProvider
import org.cangnova.cangjie.analysis.api.platform.projectStructure.CangJieProjectStructureProvider
import org.cangnova.cangjie.analysis.api.projectStructure.CaLibraryFallbackDependenciesModule
import org.cangnova.cangjie.analysis.api.projectStructure.CaLibraryModule
import org.cangnova.cangjie.analysis.api.projectStructure.CaLibrarySourceModule
import org.cangnova.cangjie.analysis.api.projectStructure.CaModule
import org.cangnova.cangjie.analysis.api.projectStructure.CaNotUnderContentRootModule
import org.cangnova.cangjie.analysis.api.symbols.CaSymbol
import org.cangnova.cangjie.projectStructure.CangJieIdeProjectStructureProvider
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjReferenceExpression
import org.cangnova.cangjie.test.projectStructureTest.AbstractCangJieAnalysisStructureTest
import org.cangnova.cangjie.toolchain.api.CjSdk
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 库 use-site 的可见性与模块图不变量回归测试。
 *
 * ## 背景
 *
 * Kotlin Analysis API 对"库依赖"的建模是 *不建模*：库模块的直接依赖恒为空，
 * 只挂一个 [CaLibraryFallbackDependenciesModule]；该 fallback 的内容范围 =
 * `ProjectScope.getLibrariesScope(project) ∩ ¬dependentLibrary.contentScope`
 * （`KaLibraryFallbackDependenciesModuleImpl`），依赖边恒为空。库的 use-site
 * 因此能看见项目里的其它库，而库间也不需要（也不应该）建精确依赖边。
 *
 * 仓颉 IDE 侧的 fallback 目前是 `roots = emptyList()`（内容范围恒空），
 * 且其依赖被反推成"被兜底的库自己"。库二进制 session 的 symbol provider 完全由
 * scope 驱动（`createProjectLibraryProvidersForScope`），于是库 use-site 的可见世界
 * 只剩"自身内容 + builtins"。
 *
 * ## 这条测试守的是什么（以及不守什么）
 *
 * **它不是缺陷复现。** 目前没有任何用户可见的 bug 报告与之对应；"库源码 import 全红"
 * 这一说法在当前实现下也不可能出现——库源码模块落到 `LLEmptyDiagnosticProvider`，
 * 该 use-site 根本不产出诊断。本类编码的是 **Kotlin Analysis API 的契约**：
 * 库的 use-site 应当通过 fallback 看见项目内其它库。当前实现与该契约不一致，
 * 于是这里有两个用例是红的。是否要为此改动生产代码，取决于是否要偿还这笔对位欠账，
 * 而不是取决于"有没有人踩到"。
 *
 * ## 刻意不覆盖什么
 *
 * **不在这里断言诊断。** 库源码模块（`CaLibrarySourceModule`）在 `LLResolutionFacadeService`
 * 里落到 `LLEmptyDiagnosticProvider`（只有 `CaSourceModule` / `CaDanglingFileModule` 才有
 * source diagnostic provider），这与上游 Kotlin 的策略一致。所以在库源码文件上收集诊断
 * 恒为空，任何"没有 UNRESOLVED"式断言都会恒真——这是假绿，不是验收。要验可见性，
 * 只能验模块图与解析作用域；符号级验收需要另一个 resolve 级探针，见 Step 1 计划。
 *
 * ## 预期状态（Step 0）
 *
 * | 用例 | 当前 | 修复后 |
 * |---|---|---|
 * | `testLibrarySourceUseSiteCanSeeSiblingLibrary` | RED | GREEN |
 * | `testLibrarySourceUseSiteStillSeesItselfAndBuiltins` | GREEN | GREEN |
 * | `testLibrarySourceUseSiteDoesNotSeeHostModuleSources` | GREEN | GREEN |
 * | `testLibraryFallbackHasNoDependencies` | RED | GREEN |
 * | `testOutsideContentRootFileDoesNotSeeProjectLibraries` | GREEN（负向断言） | GREEN |
 *
 * 注意第一条是**必要非充分**：它只证明"scope 里包含了兄弟库的内容"。scope 变大不等于
 * 符号一定拿得到（STUBS 的库 provider 对 `.cj` 有 `require(isCompiled)` 约束），
 * 所以 Step 1 完成后还需要一个 resolve 级断言，不能只看本类转绿。
 */
class CaLibraryUseSiteImportResolutionTest : AbstractCangJieAnalysisStructureTest() {

    private lateinit var sdk: CjSdk

    override fun setUp() {
        super.setUp()
        sdk = registerSlimSdk()
    }

    /**
     * 核心结构断言：库源码作为 use-site 时，解析作用域必须覆盖项目里的兄弟库。
     *
     * 两个库只由宿主模块共同声明（库自身没有、也不应该有精确依赖边），
     * 这正是 fallback 语义要覆盖的场景。
     */
    fun testLibrarySourceUseSiteCanSeeSiblingLibrary() {
        val host = createSourceModule("app")
        val alpha = installSourceLibrary(
            module = host,
            name = "alpha",
            sourceText = """
                package alpha

                import beta.*

                public func useBeta(): Int64 {
                    return betaValue()
                }
            """.trimIndent(),
        )
        val beta = installSourceLibrary(
            module = host,
            name = "beta",
            sourceText = """
                package beta

                public func betaValue(): Int64 {
                    return 7
                }
            """.trimIndent(),
        )

        // 先把夹具本身锁住：beta 的源码孪生必须真的进了宿主的依赖图，
        // 否则下面的作用域断言会以另一种原因失败（夹具没生效）。
        forceSnapshot()
        val hostDependencies = analysisDependenciesOf(host)
        assertTrue(
            hostDependencies.any { dependency ->
                dependency is CaLibrarySourceModule && dependency.libraryName == "beta"
            },
            "夹具失效：`beta` 的源码孪生没有进入宿主依赖图，实际依赖为：" +
                hostDependencies.map { it.moduleDescription },
        )

        val alphaModule = librarySourceModuleOf(alpha.sourceFile)
        val scope = resolutionScopeOf(alphaModule)

        assertTrue(
            scope.contains(beta.sourceFile),
            "库 `alpha` 的源码 use-site 必须能看见兄弟库 `beta`，否则库源码里的 `import beta.*` 必然无法解析。" +
                "当前解析作用域不包含 `${beta.sourceFile.path}`。" +
                "根因：fallback 的内容范围为空（roots = emptyList），且库二进制 session 的符号只来自 scope。",
        )
    }

    /**
     * 反向保护：修可见性时不能把"自身内容"或"builtins"一起丢掉。
     */
    fun testLibrarySourceUseSiteStillSeesItselfAndBuiltins() {
        val host = createSourceModule("app")
        val alpha = installSourceLibrary(
            module = host,
            name = "alpha",
            sourceText = "package alpha\n\npublic func own(): Int64 {\n    return 1\n}\n",
        )

        val scope = resolutionScopeOf(librarySourceModuleOf(alpha.sourceFile))

        assertTrue(
            scope.contains(alpha.sourceFile),
            "库源码模块的解析作用域必须包含它自己的源文件：${alpha.sourceFile.path}",
        )

        val builtinsFile = requireNotNull(
            cjoFilesIn(slimSdkStdlibRoot(sdk)).firstOrNull { file -> file.name == "std.cjo" }
        ) { "slim SDK 标准库根下应有 std.cjo，否则 builtins 可见性断言会空转。" }
        assertTrue(
            scope.contains(builtinsFile),
            "builtins 必须始终出现在任何模块的解析作用域中，缺失文件：${builtinsFile.path}",
        )
    }

    /**
     * 负例：库 use-site **不能**看见宿主项目的源码。
     *
     * Kotlin 的 fallback 只覆盖 libraries（`ProjectScope.getLibrariesScope` 不含 module content）。
     * 这条用于防止"把 fallback 实现成所有模块的并集"这类错误修复。
     */
    fun testLibrarySourceUseSiteDoesNotSeeHostModuleSources() {
        val host = createModuleInTmpDir("app") {
            listOf(FileWithText("app/main.cj", "package app\n"))
        }
        val hostFile = requireNotNull(
            ModuleRootManager.getInstance(host).sourceRoots.firstOrNull()
                ?.findFileByRelativePath("app/main.cj")
        ) { "无法定位宿主模块的源文件 app/main.cj" }

        val alpha = installSourceLibrary(
            module = host,
            name = "alpha",
            sourceText = "package alpha\n",
        )

        val scope = resolutionScopeOf(librarySourceModuleOf(alpha.sourceFile))

        assertTrue(
            !scope.contains(hostFile),
            "库 `alpha` 的 use-site 不应看见宿主模块的源码 `${hostFile.path}`：" +
                "fallback 只覆盖项目库，不覆盖 module content。若这里为真，说明 fallback 被实现成了" +
                "所有模块的并集。",
        )
    }

    /**
     * 模块图不变量：fallback 的依赖边必须为空。
     *
     * Kotlin 里 fallback 的全部依赖恒为 `emptyList()`，可见性完全由内容范围表达。
     * 当前实现给 fallback 反推出了"被兜底的库自己"，形成 `library → fallback → library` 二环。
     * 这条边对可见性没有因果作用（binary library session 不消费依赖边），但它是模型偏差，
     * 且会让任何按 Kotlin 语义展开 fallback 的改动立刻踩到环。
     */
    fun testLibraryFallbackHasNoDependencies() {
        val host = createSourceModule("app")
        val thirdPartyRoot = copyCjoOutsideSdk(sdk)
        val anchor = requireNotNull(cjoFilesIn(thirdPartyRoot).firstOrNull()) {
            "第三方库夹具必须产出至少一个 .cjo 锚点文件。"
        }
        addBinaryLibrary(host, "third-party", anchor)

        val libraryModule = binaryLibraryModuleOf(host, "third-party")
        val fallbacks = libraryModule.directRegularDependencies
            .filterIsInstance<CaLibraryFallbackDependenciesModule>()

        assertEquals(
            1,
            fallbacks.size,
            "库 `${libraryModule.libraryName}` 应当恰好挂一个 fallback 依赖，实际依赖为：" +
                libraryModule.directRegularDependencies.map { it.moduleDescription },
        )

        val fallback = fallbacks.single()
        assertEquals(
            emptyList(),
            fallback.directRegularDependencies,
            "fallback 的依赖边应当为空（Kotlin parity）。当前依赖为：" +
                fallback.directRegularDependencies.map { it.moduleDescription } +
                "。非空意味着存在 `library → fallback → library` 二环。",
        )
    }

    /**
     * 对照用例：content root 内、但不在任何 source root 里的 `.cj` 文件，看不见工程库。
     *
     * 这类文件会解析到 `CaNotUnderContentRootModule`。按 Kotlin 语义
     * （`KaNotUnderContentRootModuleImpl.directRegularDependencies` 恒为 `emptyList()`），
     * 它只看得见 builtins，不继承所属模块的库。
     *
     * 用例包含一个正对照：同一份 `beta` 库在模块源码里必须能解析。正对照是为了证明
     * 夹具有效——否则"外部文件解析不到"可能只是因为库根本没挂上。
     */
    fun testOutsideContentRootFileDoesNotSeeProjectLibraries() {
        val host = createModuleInTmpDir("app") {
            listOf(
                FileWithText(
                    "app/main.cj",
                    "package app\n\nimport beta.*\n\nmain(): Int64 {\n    return betaValue()\n}\n",
                ),
            )
        }
        installSourceLibrary(
            module = host,
            name = "beta",
            sourceText = """
                package beta

                public func betaValue(): Int64 {
                    return 7
                }
            """.trimIndent(),
        )

        // 正对照：模块源码里的引用必须解析成功。
        val mainFile = cjFileInSourceRoot(host, "app/main.cj")
        assertTrue(
            resolveSymbol(mainFile, "betaValue") != null,
            "正对照失败：宿主模块源码里的 `betaValue` 解析不到库 `beta`，说明夹具或库装配有问题，" +
                "下面的负断言将失去意义。",
        )

        // 被考察对象：不在任何 content root 内的 `.cj` 文件。
        // 注意不能用"模块 content root 内、source root 外"的位置：那里会被
        // `getSourceRootForFile` 认成模块源码，根本走不到 NotUnderContentRoot。
        val outsideDirectory = Files.createTempDirectory("cangjie-outside-content")
        val outsidePath = outsideDirectory.resolve("outside.cj")
        outsidePath.writeText(
            """
                package outside

                import beta.*

                main(): Int64 {
                    return betaValue()
                }
            """.trimIndent(),
        )

        val outsideVirtualFile = requireNotNull(
            LocalFileSystem.getInstance().refreshAndFindFileByNioFile(outsidePath)
        ) { "无法把 content root 之外的测试文件映射进 VFS：$outsidePath" }
        val outsideFile = requireNotNull(PsiManager.getInstance(project).findFile(outsideVirtualFile) as? CjFile) {
            "无法为 content root 之外的 `.cj` 文件创建 PSI：$outsidePath"
        }

        val outsideModule = runProjectStructureReadAction {
            projectStructureProvider().getModule(outsideFile, null)
        }
        assertTrue(
            outsideModule is CaNotUnderContentRootModule,
            "夹具失效：content root 之外的 `.cj` 文件应解析为 CaNotUnderContentRootModule，" +
                "实际为 `${outsideModule.moduleDescription}`。",
        )

        assertTrue(
            resolveSymbol(outsideFile, "betaValue") == null,
            "Kotlin 语义：`CaNotUnderContentRootModule` 不携带工程库依赖（" +
                "`KaNotUnderContentRootModuleImpl.directRegularDependencies` 恒为空），" +
                "所以 content root 内、source root 外的文件不应当看见库 `beta`。" +
                "若这里解析成功，说明有人给外部文件挂上了工程库依赖，需要确认那是不是有意为之。",
        )
    }

    // ---------------------------------------------------------------------
    // 夹具与查询
    // ---------------------------------------------------------------------

    /**
     * 取模块源码根下的仓颉 PSI 文件。
     */
    private fun cjFileInSourceRoot(module: Module, relativeToSourceRoot: String): CjFile {
        val sourceRoot = ModuleRootManager.getInstance(module).sourceRoots.firstOrNull()
            ?: error("模块 `${module.name}` 没有源根。")
        val virtualFile = requireNotNull(sourceRoot.findFileByRelativePath(relativeToSourceRoot)) {
            "模块 `${module.name}` 的源根下找不到 `$relativeToSourceRoot`。"
        }
        return requireNotNull(PsiManager.getInstance(project).findFile(virtualFile) as? CjFile) {
            "无法为 `${virtualFile.path}` 创建仓颉 PSI 文件。"
        }
    }

    /**
     * 在 [file] 里找到文本为 [referenceText] 的引用表达式并解析它。
     *
     * 分析 API 禁止在 EDT 上运行，且 lifetime owner 不能越过 analyze 块。
     */
    private fun resolveSymbol(file: CjFile, referenceText: String): CaSymbol? {
        val reference = PsiTreeUtil.findChildrenOfType(file, CjReferenceExpression::class.java)
            .firstOrNull { expression -> expression.text == referenceText }
            ?: error("夹具失效：在 `${file.name}` 里没有找到 `$referenceText` 的引用表达式。")

        return ApplicationManager.getApplication()
            .executeOnPooledThread<CaSymbol?> {
                ReadAction.compute<CaSymbol?, RuntimeException> {
                    analyze(file) { reference.resolveToSymbol() }
                }
            }.get()
    }

    /**
     * 安装一个"纯源码库"：classes 根与 sources 根是**兄弟目录**。
     *
     * 两者必须是兄弟而不是嵌套：`CaIdeModuleContentScope` 按祖先关系判断包含，
     * 若 sources 根嵌在 classes 根内，单靠 classes 根就能让"源码文件可见"的断言变绿，
     * 从而掩盖 fallback 内容范围是否真的修好。
     *
     * classes 根里刻意不放 `.cjo`，让 `addLibraryDependency` 走"源码孪生"分支——
     * 这与 cjpm 中心仓/Path 源码依赖在产物生成前的真实形态一致。
     */
    private fun installSourceLibrary(
        module: Module,
        name: String,
        sourceText: String,
    ): SourceLibrary {
        val binaryRoot = Files.createTempDirectory("cjpm-$name-bin")
        val sourceRoot = Files.createTempDirectory("cjpm-$name-src")
        val packageDir = sourceRoot.resolve(name)
        packageDir.createDirectories()
        packageDir.resolve("lib.cj").writeText(sourceText)

        module.addProjectLibrary(
            libraryName = name,
            classesRoot = createLocalDirectory(binaryRoot),
            sourcesRoot = createLocalDirectory(sourceRoot),
        )

        // 先让真实库索引完成，再验证库源码 use-site 的解析范围与正反对照。
        com.intellij.testFramework.IndexingTestUtil.waitUntilIndexesAreReady(project)

        val sourceFile = requireNotNull(createLocalDirectory(sourceRoot).findFileByRelativePath("$name/lib.cj")) {
            "无法在库 `$name` 的源码根下定位 `$name/lib.cj`。"
        }
        return SourceLibrary(name = name, sourceFile = sourceFile)
    }

    /**
     * 取库源码文件所属的 Analysis API 模块。
     *
     * 必须走 `getAssociatedCaModules`：库源码的 use-site 选择规则（`LibrarySourceFile` 候选）
     * 收敛在 project-structure 层，测试不应自己构造模块。
     */
    private fun librarySourceModuleOf(file: VirtualFile): CaLibrarySourceModule {
        val modules = runProjectStructureReadAction {
            projectStructureProvider().getAssociatedCaModules(file)
        }
        return modules.filterIsInstance<CaLibrarySourceModule>().singleOrNull()
            ?: error(
                "库源码文件 `${file.path}` 未解析到唯一的 CaLibrarySourceModule，实际为：" +
                    modules.map { it.moduleDescription },
            )
    }

    /**
     * 取指定模块的解析作用域。
     */
    private fun resolutionScopeOf(module: CaModule): CaResolutionScope =
        runProjectStructureReadAction {
            CaResolutionScopeProvider.getInstance(project).getResolutionScope(module)
        }

    /**
     * 取宿主模块依赖图中名为 [libraryName] 的库二进制模块。
     */
    private fun binaryLibraryModuleOf(hostModule: Module, libraryName: String): CaLibraryModule {
        forceSnapshot()
        val libraries = analysisDependenciesOf(hostModule).filterIsInstance<CaLibraryModule>()
        return libraries.singleOrNull { library -> library.libraryName == libraryName }
            ?: error(
                "宿主模块依赖图中没有名为 `$libraryName` 的库二进制模块，实际为：" +
                    libraries.map { it.libraryName },
            )
    }

    /**
     * 强制重建一次项目结构快照。
     *
     * 模块依赖是在 `buildSnapshot` 阶段刷新的；只取模块实例不会触发刷新，
     * 直接读 `directRegularDependencies` 会拿到上一轮的陈旧列表。
     */
    private fun forceSnapshot() {
        runProjectStructureReadAction { CaModuleProvider.getInstance(project).snapshot }
    }

    private fun projectStructureProvider(): CangJieIdeProjectStructureProvider =
        CangJieProjectStructureProvider.getInstance(project) as CangJieIdeProjectStructureProvider

    private data class SourceLibrary(
        val name: String,
        val sourceFile: VirtualFile,
    )
}
