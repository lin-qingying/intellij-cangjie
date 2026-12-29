package org.cangnova.cangjie.ide.references

import com.intellij.codeInspection.InspectionManager
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.libraries.LibraryTablesRegistrar
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiPolyVariantReference
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.psi.stubs.StubIndex
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.IndexingTestUtil
import org.cangnova.cangjie.analysis.decompiled.psi.CangJieBinaryFileStubBuilder
import org.cangnova.cangjie.ide.base.index.CangJieStubIndexKeys
import org.cangnova.cangjie.ide.inspections.CangJieUnusedSymbolInspection
import org.cangnova.cangjie.psi.CjDeclaration
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjMacroDeclaration
import org.cangnova.cangjie.psi.CjMacroExpression
import org.cangnova.cangjie.psi.stubs.CangJieStubVersions
import org.cangnova.cangjie.psi.stubs.elements.CjFileElementType
import org.cangnova.cangjie.psi.stubs.elements.StubIndexService
import org.cangnova.cangjie.test.projectStructureTest.AbstractCangJieAnalysisStructureTest
import org.cangnova.cangjie.toolchain.api.CjProjectSdkConfig
import org.cangnova.cangjie.toolchain.api.CjSdkRegistry
import org.cangnova.cangjie.utils.runReadActionInSmartMode
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class CjMacroNavigationAndUsagesRegressionTest : AbstractCangJieAnalysisStructureTest() {

    fun testStubVersionCouplesHostStubIndexVersion() {
        val hostVersion = CangJieStubIndexKeys.VERSION
        assertTrue(hostVersion > 0, "宿主 StubIndexKeys.VERSION 必须为正整数")
        assertEquals(hostVersion, StubIndexService.getInstance().stubIndexVersion)
        assertEquals(
            CangJieStubVersions.SOURCE_STUB_VERSION + hostVersion,
            CjFileElementType.INSTANCE.stubVersion,
            "源码 CjFileElementType.stubVersion 必须联动宿主 StubIndexKeys.VERSION，防止二级 StubIndex 清空后存量文件不重索引",
        )
        assertEquals(
            CangJieStubVersions.BUILTIN_STUB_VERSION + hostVersion,
            CangJieBinaryFileStubBuilder().stubVersion,
            "二进制 .cjo stub builder 版本必须联动宿主 StubIndexKeys.VERSION",
        )
    }

    fun testMacroNavigationFindUsagesAndUnusedWithoutMacroBuildCjo() {
        val module = createModuleInTmpDir("cjprobe526live-nocjo") {
            listOf(
                FileWithText(
                    "macros/emit.cj",
                    """
                    macro package cjprobe526live.macros

                    import std.ast.*

                    public macro EmitMarker(input: Tokens): Tokens {
                        quote(42)
                    }
                    """.trimIndent(),
                ),
                FileWithText(
                    "main.cj",
                    """
                    package cjprobe526live
                    import std.core
                    import std.collection.*
                    import cjprobe526live.macros.*

                    main(): Int64 {
                        core.
                        println(1)
                        println(@EmitMarker())
                        return 1
                    }
                    """.trimIndent(),
                ),
            )
        }
        IndexingTestUtil.waitUntilIndexesAreReady(project)

        val sourceRoot = ModuleRootManager.getInstance(module).sourceRoots.single()
        val emitFile = assertNotNull(PsiManager.getInstance(project).findFile(sourceRoot.findFileByRelativePath("macros/emit.cj")!!) as? CjFile)
        val mainFile = assertNotNull(PsiManager.getInstance(project).findFile(sourceRoot.findFileByRelativePath("main.cj")!!) as? CjFile)
        val emitMarker = assertNotNull(PsiTreeUtil.findChildOfType(emitFile, CjMacroDeclaration::class.java))
        val macroExpr = assertNotNull(PsiTreeUtil.findChildOfType(mainFile, CjMacroExpression::class.java))
        val callee = assertNotNull(macroExpr.referenceExpression)

        val ref = assertNotNull(mainFile.findReferenceAt(callee.textOffset + 2))
        val resolvedTargets = (ref as PsiPolyVariantReference).multiResolve(false).mapNotNull { it.element }
        val singleTarget = ref.resolve()
        val projectUsages = ReferencesSearch.search(emitMarker, GlobalSearchScope.projectScope(project), false).findAll()
        val unusedProblems = ApplicationManager.getApplication().executeOnPooledThread(Callable {
            project.runReadActionInSmartMode {
                CangJieUnusedSymbolInspection()
                    .checkFile(emitFile, InspectionManager.getInstance(project), true)
                    .orEmpty()
                    .toList()
            }
        }).get(30, TimeUnit.SECONDS)

        assertEquals(listOf(emitMarker), resolvedTargets)
        assertSame(emitMarker, singleTarget)
        assertTrue(projectUsages.any { it.element == callee })
        assertFalse(
            unusedProblems.any { it.psiElement == emitMarker.nameIdentifier },
            "EmitMarker 不应被标为未使用，实际=${unusedProblems.map { it.descriptionTemplate }}",
        )
    }

    fun testMacroNavigationFindUsagesAndUnusedWithMacroBuildCjoAndRealSdk() {
        val sdkPath = Path.of(requireNotNull(System.getenv("CANGJIE_HOME")?.takeIf(String::isNotBlank)) {
            "真实宏导航测试需要 CANGJIE_HOME 指向完整官方 SDK"
        }).toAbsolutePath().normalize()
        val registry = CjSdkRegistry.getInstance()
        val existingSdk = registry.getSdkByPath(sdkPath)
        val registeredSdk = existingSdk ?: registry.registerSdkPath(sdkPath)
        assertNotNull(registeredSdk, "Configured official SDK must be valid: $sdkPath")
        CjProjectSdkConfig.getInstance(project).setProjectSdkId(registeredSdk.id)

        try {
            val module = createModuleInTmpDir("cjprobe526live-cjo") {
                listOf(
                    FileWithText(
                        "macros/emit.cj",
                        """
                        macro package cjprobe526live.macros

                        import std.ast.*

                        public macro EmitMarker(input: Tokens): Tokens {
                            quote(42)
                        }
                        """.trimIndent(),
                    ),
                    FileWithText(
                        "main.cj",
                        """
                        package cjprobe526live
                        import std.core
                        import std.collection.*
                        import std.unittest.testmacro.*
                        import cjprobe526live.macros.*

                        @Test
                        class SmokeCase {}

                        @Test[tag]
                        class AttrSmokeCase {}

                        main(): Int64 {
                            core.
                            println(1)
                            println(@EmitMarker())
                            return 1
                        }
                        """.trimIndent(),
                    ),
                )
            }

            val stdlibDir = registeredSdk.stdlibPath
            val stdlibVFile = assertNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(stdlibDir))
            ApplicationManager.getApplication().runWriteAction {
                val table = LibraryTablesRegistrar.getInstance().getLibraryTable(project)
                val lib = table.createLibrary("stdlib-real-sdk-test")
                val model = lib.modifiableModel
                model.addRoot(stdlibVFile, OrderRootType.CLASSES)
                model.commit()
                ModuleRootModificationUtil.addDependency(module, lib)
            }

            val sourceRootPath = Path.of(ModuleRootManager.getInstance(module).sourceRoots.single().path)
            val targetCjo = sourceRootPath.resolve(".macro-build/cjprobe526live_macros/hash1/cjprobe526live.macros.cjo")
            Files.createDirectories(targetCjo.parent)
            // 使用本测试的宏源码生成真实 CJO，消除开发机预构建文件依赖。
            val compiler = ProcessBuilder(
                registeredSdk.getExecutable("cjc").toString(),
                "-p", sourceRootPath.resolve("macros").toString(),
                "--compile-macro", "-o", targetCjo.parent.toString(),
            ).apply {
                directory(targetCjo.parent.toFile())
                redirectErrorStream(true)
                environment().putAll(registeredSdk.getEnvironment())
            }.start()
            val output = CompletableFuture.supplyAsync {
                compiler.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            }
            if (!compiler.waitFor(60, TimeUnit.SECONDS)) {
                compiler.destroyForcibly()
                assertTrue(compiler.waitFor(5, TimeUnit.SECONDS), "超时的宏编译器必须终止")
                error("宏导航测试编译 CJO 超时：${output.get(5, TimeUnit.SECONDS)}")
            }
            assertEquals(0, compiler.exitValue(), "宏源码编译失败：${output.get(5, TimeUnit.SECONDS)}")
            assertTrue(Files.isRegularFile(targetCjo), "cjc 必须生成导航测试需要的 $targetCjo")
            LocalFileSystem.getInstance().refreshAndFindFileByNioFile(targetCjo)
            ModuleRootManager.getInstance(module).sourceRoots.single().refresh(false, true)
            IndexingTestUtil.waitUntilIndexesAreReady(project)

            val sourceRoot = ModuleRootManager.getInstance(module).sourceRoots.single()
            val emitFile = assertNotNull(PsiManager.getInstance(project).findFile(sourceRoot.findFileByRelativePath("macros/emit.cj")!!) as? CjFile)
            val mainFile = assertNotNull(PsiManager.getInstance(project).findFile(sourceRoot.findFileByRelativePath("main.cj")!!) as? CjFile)
            val emitMarker = assertNotNull(PsiTreeUtil.findChildOfType(emitFile, CjMacroDeclaration::class.java))
            val macroExprs = PsiTreeUtil.findChildrenOfType(mainFile, CjMacroExpression::class.java).toList()
            val emitMacroExpr = assertNotNull(macroExprs.firstOrNull { it.shortName?.asString() == "EmitMarker" })
            val testMacroExpr = assertNotNull(macroExprs.firstOrNull { it.shortName?.asString() == "Test" && it.attr == null })
            val attrTestMacroExpr = assertNotNull(macroExprs.firstOrNull { it.shortName?.asString() == "Test" && it.attr != null })
            val callee = assertNotNull(emitMacroExpr.referenceExpression)

            val ref = assertNotNull(mainFile.findReferenceAt(callee.textOffset + 2))
            val resolvedTargets = (ref as PsiPolyVariantReference).multiResolve(false).mapNotNull { it.element }
            val singleTarget = ref.resolve()
            val projectUsages = ReferencesSearch.search(emitMarker, GlobalSearchScope.projectScope(project), false).findAll()
            val unusedProblems = ApplicationManager.getApplication().executeOnPooledThread(Callable {
                project.runReadActionInSmartMode {
                    CangJieUnusedSymbolInspection()
                        .checkFile(emitFile, InspectionManager.getInstance(project), true)
                        .orEmpty()
                        .toList()
                }
            }).get(30, TimeUnit.SECONDS)

            assertEquals(
                listOf(emitMarker),
                resolvedTargets,
                "存在 .macro-build/*.cjo 时，multiResolve 必须唯一解析到源码 EmitMarker，实际=${resolvedTargets.map { "${it::class.simpleName}@${it.containingFile?.virtualFile?.path}" }}",
            )
            assertSame(emitMarker, singleTarget, "ref.resolve() 必须返回源码 EmitMarker")
            assertTrue(projectUsages.any { it.element == callee })
            assertFalse(
                unusedProblems.any { it.psiElement == emitMarker.nameIdentifier },
                "存在 .macro-build/*.cjo 时 EmitMarker 仍不应被标为未使用，实际=${unusedProblems.map { it.descriptionTemplate }}",
            )

            // 验证标准库二进制宏包 std.unittest.testmacro.cjo 已反序列化进 TOP_LEVEL_MACRO 索引且可从 @Test 跳转。
            val indexedTestMacros = StubIndex.getElements(
                CangJieStubIndexKeys.TOP_LEVEL_MACRO,
                "Test",
                project,
                GlobalSearchScope.allScope(project),
                CjDeclaration::class.java,
            ).filterIsInstance<CjMacroDeclaration>()
            assertTrue(
                indexedTestMacros.any { it.containingCjFile.isCompiled && it.fqName?.asString() == "std.unittest.testmacro.Test" },
                "std.unittest.testmacro.cjo 中的 Test 宏必须写入 TOP_LEVEL_MACRO 索引，实际=${indexedTestMacros.map { "${it.fqName}@${it.containingCjFile.virtualFile?.path}" }}",
            )
            val testCallee = assertNotNull(testMacroExpr.referenceExpression)
            val testRef = assertNotNull(mainFile.findReferenceAt(testCallee.textOffset + 1))
            val testTarget = assertNotNull(
                testRef.resolve() as? CjMacroDeclaration,
                "@Test 必须解析到反编译的 CjMacroDeclaration，实际=${testRef.resolve()}",
            )
            assertEquals("std.unittest.testmacro.Test", testTarget.fqName?.asString())
            assertEquals(1, testTarget.valueParameters.size, "@Test 无属性调用应唯一解析到 1 参数宏重载")
            assertTrue(testTarget.containingCjFile.isCompiled)
            assertTrue(
                testTarget.containingCjFile.packageDirective?.isMacroPackage == true,
                "反编译宏包文件的 packageDirective.isMacroPackage 必须为 true",
            )

            val attrTestCallee = assertNotNull(attrTestMacroExpr.referenceExpression)
            val attrTestRef = assertNotNull(mainFile.findReferenceAt(attrTestCallee.textOffset + 1))
            val attrTestTarget = assertNotNull(
                attrTestRef.resolve() as? CjMacroDeclaration,
                "@Test[tag] 必须解析到反编译的 2 参数 CjMacroDeclaration，实际=${attrTestRef.resolve()}",
            )
            assertEquals("std.unittest.testmacro.Test", attrTestTarget.fqName?.asString())
            assertEquals(2, attrTestTarget.valueParameters.size, "@Test[tag] 属性宏调用应唯一解析到 2 参数宏重载")
        } finally {
            if (existingSdk == null) {
                registry.unregisterSdk(registeredSdk.id)
            }
        }
    }
}
