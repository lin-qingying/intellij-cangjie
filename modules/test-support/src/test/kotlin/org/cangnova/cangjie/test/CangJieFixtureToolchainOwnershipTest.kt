package org.cangnova.cangjie.test

import com.intellij.openapi.util.Disposer
import org.cangnova.cangjie.toolchain.api.CjProjectSdkConfig
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import kotlin.test.assertEquals as assertEqualsKt
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 测试 SDK 注册清理只拥有自身创建的瘦身目录，不能按系统 Temp 路径或名称推断删除权限。 */
class CangJieFixtureToolchainOwnershipTest : CangJieLightCodeInsightFixtureTestCase() {
    fun testRegisteredExternalTempToolchainSurvivesFixtureDisposal() {
        val externalHome = Files.createTempDirectory("cangjie-plugin-sdk-external-ownership")
        Files.createDirectories(externalHome.resolve("bin"))
        val marker = externalHome.resolve("user-owned.txt")
        Files.writeString(marker, "external SDK must survive registry cleanup", StandardCharsets.UTF_8)
        val parent = Disposer.newDisposable("external-toolchain-registration")
        Disposer.register(testRootDisposable, parent)
        val config = CjProjectSdkConfig.getInstance(project)
        val previousId = config.getProjectSdkId()
        try {
            val sdk = CangJiePluginTestCaseBase.registerProjectToolchain(project, parent, externalHome)
            assertEqualsKt(sdk.id, config.getProjectSdkId())
            Disposer.dispose(parent)
            assertEqualsKt(previousId, config.getProjectSdkId(), "清理必须恢复此前 SDK 配置")
            assertTrue(Files.isDirectory(externalHome), "外部 SDK 即使位于 Temp 且名称匹配旧前缀也不得删除")
            assertEqualsKt(
                "external SDK must survive registry cleanup",
                Files.readString(marker, StandardCharsets.UTF_8),
                "SDK 清理不得修改外部目录内容",
            )
        } finally {
            Disposer.dispose(parent)
            // 这是本测试显式创建的外部目录；此处由创建者清理，不属于 SDK 注册清理动作。
            externalHome.toFile().deleteRecursively()
        }
    }

    fun testFixtureOwnedSlimToolchainIsDeletedWhenRegistrationIsDisposed() {
        val ownedHome = CangJiePluginTestCaseBase.createSlimToolchainHome("std/std.core.cjo")
        val parent = Disposer.newDisposable("owned-toolchain-registration")
        Disposer.register(testRootDisposable, parent)
        val config = CjProjectSdkConfig.getInstance(project)
        val previousId = config.getProjectSdkId()
        try {
            assertTrue(Files.isDirectory(ownedHome), "瘦身工具链必须实际创建目录")
            assertTrue(
                Files.isRegularFile(ownedHome.resolve("modules/windows_x86_64_llvm/std/std.core.cjo")),
                "测试必须使用实际复制的标准库夹具",
            )
            val sdk = CangJiePluginTestCaseBase.registerProjectToolchain(project, parent, ownedHome)
            assertEqualsKt(sdk.id, config.getProjectSdkId())
            Disposer.dispose(parent)
            assertEqualsKt(previousId, config.getProjectSdkId())
            assertFalse(Files.exists(ownedHome), "createSlimToolchainHome 登记的目录必须在 SDK 清理时删除")
        } finally {
            Disposer.dispose(parent)
            ownedHome.toFile().deleteRecursively()
        }
    }
}
