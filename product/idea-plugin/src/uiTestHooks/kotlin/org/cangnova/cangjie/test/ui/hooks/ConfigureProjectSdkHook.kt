package org.cangnova.cangjie.test.ui.hooks

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.ProjectManager
import org.cangnova.cangjie.toolchain.api.CjProjectSdkConfig
import org.cangnova.cangjie.toolchain.api.CjSdkRegistry
import java.nio.file.Path

/** 为真实 IDEA UI 测试注册 CangJie SDK 并设置当前项目 SDK。 */
class ConfigureProjectSdkHook : UiTestHook {
    override val id: String = "configure-cangjie-sdk"
    private var previousSdkId: String? = null
    private var configuredSdkId: String? = null
    private var ownsRegistration = false

    override fun invoke(payload: String): String {
        val sdkIdReference = java.util.concurrent.atomic.AtomicReference<String>()
        ApplicationManager.getApplication().invokeAndWait {
            val project = ProjectManager.getInstance().openProjects.singleOrNull { !it.isDisposed }
                ?: error("Expected exactly one open project to configure its CangJie SDK")
            val registry = CjSdkRegistry.getInstance()
            val config = CjProjectSdkConfig.getInstance(project)
            if (payload == "restore") {
                val id = checkNotNull(configuredSdkId)
                config.setProjectSdkId(previousSdkId)
                if (ownsRegistration) check(registry.unregisterSdk(id))
                configuredSdkId = null
                previousSdkId = null
                ownsRegistration = false
                sdkIdReference.set(id)
                return@invokeAndWait
            }
            check(configuredSdkId == null) { "A project SDK fixture is already active" }
            val sdkHome = Path.of(payload).toAbsolutePath().normalize()
            require(sdkHome.toFile().isDirectory) { "CangJie SDK home does not exist: $sdkHome" }
            val existingSdk = registry.getSdkByPath(sdkHome)
            val sdk = existingSdk ?: registry.registerSdkPath(sdkHome)
                ?: error("The CangJie SDK is invalid or could not be registered: $sdkHome")
            previousSdkId = config.getProjectSdkId()
            configuredSdkId = sdk.id
            ownsRegistration = existingSdk == null
            config.setProjectSdkId(sdk.id)
            sdkIdReference.set(sdk.id)
        }
        return checkNotNull(sdkIdReference.get()) { "The CangJie project SDK was not configured" }
    }
}
