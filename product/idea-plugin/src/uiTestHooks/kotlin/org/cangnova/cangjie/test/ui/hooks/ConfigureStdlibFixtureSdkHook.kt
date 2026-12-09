package org.cangnova.cangjie.test.ui.hooks

import com.intellij.openapi.application.ApplicationManager
import org.cangnova.cangjie.toolchain.api.CjSdk
import org.cangnova.cangjie.toolchain.api.CjSdkRegistry
import org.cangnova.cangjie.toolchain.api.CjProjectSdkConfig
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/** 注册仅供 IDE 分析的标准库夹具；不伪造编译器或宏执行能力。 */
class ConfigureStdlibFixtureSdkHook : UiTestHook {
    override val id: String = "configure-cangjie-stdlib-fixture-sdk"
    private var ownedId: String? = null
    private var previousId: String? = null
    override fun invoke(payload: String): String {
        val result = AtomicReference<String>()
        ApplicationManager.getApplication().invokeAndWait {
            val project = UiTestEditorStateProbe.project()
            val config = CjProjectSdkConfig.getInstance(project)
            val registry = CjSdkRegistry.getInstance()
            if (payload == "restore") {
                val owned = checkNotNull(ownedId)
                config.setProjectSdkId(previousId)
                check(registry.unregisterSdk(owned))
                ownedId = null
                previousId = null
                result.set(owned)
            } else {
                check(ownedId == null) { "A stdlib SDK fixture is already active" }
                val home = Path.of(payload).toAbsolutePath().normalize()
                check(home.fileName.toString() == ".ui-sdk")
                check(home.startsWith(Path.of(checkNotNull(project.basePath)).toAbsolutePath().normalize()))
                val sdk = CjSdk("ui-stdlib-${UUID.randomUUID()}", "UI stdlib fixture", home, null, true)
                check(Files.isRegularFile(sdk.stdlibPath.resolve("std.cjo")))
                previousId = config.getProjectSdkId()
                check(registry.registerSdk(sdk))
                ownedId = sdk.id
                config.setProjectSdkId(sdk.id)
                result.set(sdk.id)
            }
        }
        return checkNotNull(result.get())
    }
}
