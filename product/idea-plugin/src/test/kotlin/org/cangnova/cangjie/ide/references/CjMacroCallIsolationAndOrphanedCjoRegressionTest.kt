@file:OptIn(
    org.cangnova.cangjie.analysis.api.CaExperimentalApi::class,
    org.cangnova.cangjie.analysis.api.CaPlatformInterface::class,
)

package org.cangnova.cangjie.ide.references

import com.intellij.codeInsight.daemon.impl.HighlightVisitor
import com.intellij.codeInspection.InspectionManager
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.libraries.LibraryTablesRegistrar
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.PsiManager
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.IndexingTestUtil
import org.cangnova.cangjie.analysis.api.analyze
import org.cangnova.cangjie.analysis.api.components.CaDiagnosticCheckerFilter
import org.cangnova.cangjie.analysis.api.platform.declarations.createDeclarationProvider
import org.cangnova.cangjie.ide.inspections.CangJieUnusedSymbolInspection
import org.cangnova.cangjie.name.ClassId
import org.cangnova.cangjie.name.FqName
import org.cangnova.cangjie.name.Name
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.stubs.elements.CjFileElementType
import org.cangnova.cangjie.test.projectStructureTest.AbstractCangJieAnalysisStructureTest
import org.cangnova.cangjie.utils.runReadActionInSmartMode
import java.nio.file.Files
import java.util.concurrent.Callable
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 回归锁：
 * 1. 源码库或工程目录中残存的 `.cj.macrocall` / `.macrocall` 调试展开产物绝不能建 Stub、
 *    不能进入声明/包提供器、也不能破坏跨包传递超类型（如 `TlsSocket <: TlsConnection <: StreamingSocket`）；
 * 2. `.macrocall` 文件在编辑器中可正常高亮与设断点，但不运行源码语义诊断。
 */
class CjMacroCallIsolationAndOrphanedCjoRegressionTest : AbstractCangJieAnalysisStructureTest() {

    fun testMacroCallOutputInSourceLibraryDoesNotBreakTransitiveSupertypeResolution() {
        val libRoot = Files.createTempDirectory("cangjie-macrocall-isolation-lib")
        try {
            val baseFile = libRoot.resolve("src/base/net/streaming_socket.cj")
            val commonSource = libRoot.resolve("src/ext/tls/common/tls_common.cj")
            val commonMacroCall = libRoot.resolve("src/ext/tls/common/tls_common.cj.macrocall")
            val tlsSocketFile = libRoot.resolve("src/ext/tls/tls_socket.cj")

            baseFile.parent.createDirectories()
            baseFile.writeText(
                """
                package base.net

                public interface StreamingSocket {
                    func read(): Int64
                }
                """.trimIndent(),
            )

            val commonText =
                """
                package ext.tls.common

                import base.net.StreamingSocket

                public interface TlsConnection <: StreamingSocket {
                    func handshake(): Unit
                }
                """.trimIndent()
            commonSource.parent.createDirectories()
            commonSource.writeText(commonText)
            // 模拟编译器 --debug-macro 在源码库旁落盘的展开副本（与 tls_common.cj 声明同名接口）
            commonMacroCall.writeText(
                "/* ===== Emitted by MacroCall @Derive in tls_common.cj:1:1 ===== */\n$commonText",
            )

            tlsSocketFile.parent.createDirectories()
            tlsSocketFile.writeText(
                """
                package ext.tls

                import ext.tls.common.*

                public class TlsSocket <: TlsConnection {
                    public func read(): Int64 { 0 }
                    public func handshake(): Unit {}
                }
                """.trimIndent(),
            )

            val appModule = createModuleInTmpDir("macrocall-isolation-app") {
                listOf(
                    FileWithText(
                        "app/connection.cj",
                        """
                        package app

                        import base.net.StreamingSocket

                        public class AppConnection {
                            private var _socket: StreamingSocket

                            public init(socket: StreamingSocket) {
                                this._socket = socket
                            }

                            public mut prop socket: StreamingSocket {
                                get() { _socket }
                                set(value) { _socket = value }
                            }
                        }
                        """.trimIndent(),
                    ),
                    FileWithText(
                        "app/factory.cj",
                        """
                        package app

                        import ext.tls.TlsSocket

                        public func upgrade(connection: AppConnection, tls: TlsSocket): Unit {
                            tls.handshake()
                            connection.socket = tls
                        }
                        """.trimIndent(),
                    ),
                )
            }

            val libRootVf = assertNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(libRoot))
            val libSrcVf = assertNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(libRoot.resolve("src")))
            ApplicationManager.getApplication().runWriteAction {
                val table = LibraryTablesRegistrar.getInstance().getLibraryTable(project)
                val lib = table.createLibrary("ext-source-lib")
                lib.modifiableModel.apply {
                    addRoot(libRootVf, OrderRootType.CLASSES)
                    addRoot(libSrcVf, OrderRootType.SOURCES)
                    commit()
                }
                ModuleRootModificationUtil.addDependency(appModule, lib)
            }
            IndexingTestUtil.waitUntilIndexesAreReady(project)

            val sourceRoot = ModuleRootManager.getInstance(appModule).sourceRoots.single()
            val factoryFile = assertNotNull(
                PsiManager.getInstance(project).findFile(
                    sourceRoot.findFileByRelativePath("app/factory.cj")!!,
                ) as? CjFile,
            )
            val macroCallVf = assertNotNull(
                LocalFileSystem.getInstance().refreshAndFindFileByNioFile(commonMacroCall),
            )
            val macroCallPsi = assertNotNull(
                ApplicationManager.getApplication().runReadAction<CjFile?> {
                    PsiManager.getInstance(project).findFile(macroCallVf) as? CjFile
                },
            )

            assertFalse(
                CjFileElementType.INSTANCE.shouldBuildStubFor(macroCallVf),
                ".cj.macrocall 文件绝不能构建 Stub",
            )
            val diagnosticVisitor = HighlightVisitor.EP_HIGHLIGHT_VISITOR
                .getExtensionList(project)
                .first { it.javaClass.simpleName == "CangJieDiagnosticHighlightVisitor" }
            assertFalse(
                ApplicationManager.getApplication().runReadAction<Boolean> {
                    diagnosticVisitor.suitableForFile(macroCallPsi)
                },
                ".cj.macrocall 文件不应运行源码语义诊断",
            )
            kotlin.test.assertNull(
                ApplicationManager.getApplication().runReadAction<Array<*>?> {
                    CangJieUnusedSymbolInspection().checkFile(macroCallPsi, InspectionManager.getInstance(project), true)
                },
                ".cj.macrocall 文件不应运行未使用声明检查",
            )

            val (classDecls, diagnostics) = ApplicationManager.getApplication().executeOnPooledThread(Callable {
                project.runReadActionInSmartMode {
                    val provider = project.createDeclarationProvider(GlobalSearchScope.allScope(project), contextualModule = null)
                    val declFiles = provider.getAllClassesByClassId(
                        ClassId(FqName("ext.tls.common"), Name.identifier("TlsConnection")),
                    ).map { it.containingFile.name }

                    val fileDiags = analyze(factoryFile) {
                        factoryFile.collectDiagnostics(CaDiagnosticCheckerFilter.ONLY_COMMON_CHECKERS).map { diag ->
                            "[${diag.severity}] ${diag.factoryName}: ${diag.defaultMessage} @ `${diag.psi.text}`"
                        }
                    }
                    declFiles to fileDiags
                }
            }).get(60, TimeUnit.SECONDS)

            assertEquals(
                listOf("tls_common.cj"),
                classDecls,
                "声明提供器只能返回真实 .cj 中的 TlsConnection，不能混入 .cj.macrocall 重复声明",
            )
            assertTrue(
                diagnostics.isEmpty(),
                "TlsSocket <: TlsConnection <: StreamingSocket 赋值不应误报 TYPE_MISMATCH，实际诊断: $diagnostics",
            )
        } finally {
            libRoot.toFile().deleteRecursively()
        }
    }
}
