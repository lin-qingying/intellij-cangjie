package org.cangnova.cangjie.lsp

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.lsp.api.LspIntegrationProvider
import com.intellij.platform.lsp.api.LspServerListener
import com.intellij.platform.lsp.api.ProjectWideLspClientDescriptor
import com.intellij.platform.lsp.api.customization.LspCustomization
import com.intellij.platform.lsp.api.customization.LspDocumentSymbolSupport
import com.intellij.platform.lsp.api.customization.LspFormattingDisabled
import com.intellij.platform.lsp.api.customization.LspSemanticTokensCustomizer
import com.intellij.platform.lsp.api.customization.LspSemanticTokensSupport
import org.cangnova.cangjie.ide.base.settings.CangJieSemanticEngine
import org.cangnova.cangjie.ide.base.settings.CangJieSemanticEngineService
import org.eclipse.lsp4j.InitializeParams

/** 仓颉项目级原生 LSP 接线；仅在项目选择 LSP 时创建客户端。 */
class CangJieLspIntegrationProvider : LspIntegrationProvider {
    override fun fileOpened(project: Project, file: VirtualFile, clientStarter: LspIntegrationProvider.LspClientStarter) {
        if (file.extension != CANGJIE_EXTENSION) return
        if (CangJieSemanticEngineService.getInstance(project).engine != CangJieSemanticEngine.LSP) return

        clientStarter.ensureClientStarted(CangJieLspClientDescriptor(project))
    }

    private companion object {
        const val CANGJIE_EXTENSION = "cj"
    }
}

private class CangJieLspClientDescriptor(project: Project) :
    ProjectWideLspClientDescriptor(project, "CangJie") {

    private val initializationOptions = CangJieLspInitializationOptions(project)

    override fun isSupportedFile(file: VirtualFile): Boolean = file.extension == "cj"

    override fun createCommandLine(): GeneralCommandLine =
        CangJieLspServerManager.getInstance(project).getCommandLine()

    override fun createInitializeParams(): InitializeParams =
        initializationOptions.configureInitializeParams(super.createInitializeParams())

    override val lspServerListener: LspServerListener = object : LspServerListener {
        override fun serverStopped(shutdownNormally: Boolean) {
            if (!shutdownNormally) {
                CangJieLspServerManager.getInstance(project)
//                    Cangjie Compiler: 1.1.3 (cjnative)
//Target: x86_64-w64-mingw32
//Internal Compiler Error: Windows unexpected exception code (22) received.
//Please report this to Cangjie team and include the project. Error Code: -3
//libc++abi: terminating due to uncaught exception of type std::bad_optional_access: bad_optional_access
//Exit code: 150
//Command line: C:\Users\lin17\.cangjie\sdks\cangjie-sdk-windows-x64-1.1.3\cangjie\tools\bin\LSPServer.exe --enable-log=true --log-path=C:\Users\lin17\IdeaProjects\mariadb-driver\.idea\log
//StdIO connection closed
                    .reportStartupFailure("官方仓颉 LSPServer 意外退出。")
            }
        }
    }
    override val lspCustomization: LspCustomization = object : LspCustomization() {
        override val semanticTokensCustomizer: LspSemanticTokensCustomizer = CangJieNativeSemanticTokensSupport()
        override val formattingCustomizer = LspFormattingDisabled
        override val documentSymbolCustomizer = LspDocumentSymbolSupport()
    }
}

/** 原生 IntelliJ LSP 使用的 token 类型、modifier 和仓颉配色方案映射。 */
private class CangJieNativeSemanticTokensSupport : LspSemanticTokensSupport() {
    private val tokenMapping = CangJieSemanticTokensSupport()

    override val tokenTypes: List<String> = tokenMapping.tokenTypes
    override val tokenModifiers: List<String> = tokenMapping.tokenModifiers

    override fun getTextAttributesKey(tokenType: String, modifiers: List<String>) =
        tokenMapping.getTextAttributesKey(tokenType, modifiers)
}
