package org.cangnova.cangjie.toolchain.impl

import com.intellij.openapi.util.SystemInfo
import com.intellij.util.text.SemVer
import org.cangnova.cangjie.toolchain.CangJieSdkVersion
import org.cangnova.cangjie.toolchain.api.CjSdk
import org.cangnova.cangjie.toolchain.api.CjSdkDetector
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.createDirectories
import kotlin.io.path.writeBytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 回归锁：验证 [CjSdkRegistryImpl] 在冷启动 `loadState()` 阶段绝不阻塞执行 `cjc --version` 外部进程。
 */
class CjSdkRegistryImplMetadataCacheTest {

    @Test
    fun `loadState restores full SDK from cached metadata without invoking detector createSdk`() {
        val sdkHome = createFakeSdkHome("cjc-v1".toByteArray())
        try {
            val fingerprint = CjSdkRegistryImpl.readCjcBinaryFingerprint(sdkHome)
            assertNotNull(fingerprint)

            val createSdkCalls = AtomicInteger(0)
            val backgroundTasks = mutableListOf<() -> Unit>()
            val detector = FakeSdkDetector(
                version = CangJieSdkVersion(SemVer("1.1.3", 1, 1, 3), "x86_64-w64-mingw32", "cjnative"),
                createSdkCalls = createSdkCalls,
            )
            val registry = CjSdkRegistryImpl(
                detectorProvider = { detector },
                backgroundExecutor = { task -> backgroundTasks += task },
            )

            registry.loadState(
                CjSdkRegistryState(
                    sdkPaths = mutableMapOf("CangJie-1.1.3-cjnative" to sdkHome.toString()),
                    customNames = mutableMapOf(),
                    sdkMetadata = mutableMapOf(
                        "CangJie-1.1.3-cjnative" to CjSdkMetadataState(
                            name = "CangJie 1.1.3 (cjnative) - x86_64-w64-mingw32",
                            versionText = "1.1.3",
                            targetPlatform = "x86_64-w64-mingw32",
                            type = "cjnative",
                            cjcLastModifiedMillis = fingerprint.lastModifiedMillis,
                            cjcFileSize = fingerprint.fileSize,
                        ),
                    ),
                ),
            )

            assertEquals(0, createSdkCalls.get(), "缓存命中时 loadState 不应同步探测 cjc --version")
            assertTrue(backgroundTasks.isEmpty(), "缓存命中时不应调度后台探测任务")

            val sdk = registry.getSdk("CangJie-1.1.3-cjnative")
            assertNotNull(sdk)
            assertEquals(sdkHome, sdk.homePath)
            assertEquals("1.1.3", sdk.version?.semver?.parsedVersion)
            assertEquals("x86_64-w64-mingw32", sdk.version?.targetPlatform)
            assertEquals("cjnative", sdk.version?.type)
        } finally {
            sdkHome.toFile().deleteRecursively()
        }
    }

    @Test
    fun `loadState with legacy state returns immediately and refreshes metadata in background`() {
        val sdkHome = createFakeSdkHome("cjc-legacy".toByteArray())
        try {
            val createSdkCalls = AtomicInteger(0)
            val backgroundTasks = mutableListOf<() -> Unit>()
            val detector = FakeSdkDetector(
                version = CangJieSdkVersion(SemVer("1.1.3", 1, 1, 3), "x86_64-w64-mingw32", "cjnative"),
                createSdkCalls = createSdkCalls,
            )
            val registry = CjSdkRegistryImpl(
                detectorProvider = { detector },
                backgroundExecutor = { task -> backgroundTasks += task },
            )

            // 模拟旧版 cangjie-sdks.xml：仅有 sdkPaths，无 sdkMetadata
            registry.loadState(
                CjSdkRegistryState(
                    sdkPaths = mutableMapOf("CangJie-1.1.3-cjnative" to sdkHome.toString()),
                    customNames = mutableMapOf(),
                ),
            )

            assertEquals(0, createSdkCalls.get(), "旧版配置首次加载时也绝不能在 loadState 中同步执行 cjc --version")
            assertEquals(1, backgroundTasks.size, "缺少元数据时应调度后台异步探测任务")

            val provisional = registry.getSdk("CangJie-1.1.3-cjnative")
            assertNotNull(provisional, "后台探测完成前即可读取 homePath / stdlibPath 供 .cjo 反编译使用")
            assertEquals(sdkHome, provisional.homePath)
            assertTrue(provisional.isValid)

            // 执行后台探测后应写入完整版本并持久化 sdkMetadata
            backgroundTasks.single().invoke()
            assertEquals(1, createSdkCalls.get())

            val refreshed = registry.getSdk("CangJie-1.1.3-cjnative")
            assertNotNull(refreshed)
            assertEquals("1.1.3", refreshed.version?.semver?.parsedVersion)
            assertEquals("x86_64-w64-mingw32", refreshed.version?.targetPlatform)

            val persistedMeta = registry.getState().sdkMetadata["CangJie-1.1.3-cjnative"]
            assertNotNull(persistedMeta)
            assertEquals("1.1.3", persistedMeta.versionText)
            assertEquals("x86_64-w64-mingw32", persistedMeta.targetPlatform)
        } finally {
            sdkHome.toFile().deleteRecursively()
        }
    }

    @Test
    fun `loadState invalidates stale fingerprint asynchronously without blocking`() {
        val sdkHome = createFakeSdkHome("cjc-v1".toByteArray())
        try {
            val oldFingerprint = CjSdkRegistryImpl.readCjcBinaryFingerprint(sdkHome)!!
            // 模拟原地升级 cjc 二进制文件（长度与修改时间均变化）
            val cjcFile = sdkHome.resolve("bin").resolve(if (SystemInfo.isWindows) "cjc.exe" else "cjc")
            cjcFile.writeBytes("cjc-v2-upgraded-binary".toByteArray())
            Files.setLastModifiedTime(cjcFile, FileTime.fromMillis(oldFingerprint.lastModifiedMillis + 5_000L))

            val createSdkCalls = AtomicInteger(0)
            val backgroundTasks = mutableListOf<() -> Unit>()
            val detector = FakeSdkDetector(
                version = CangJieSdkVersion(SemVer("1.2.0", 1, 2, 0), "x86_64-w64-mingw32", "cjnative"),
                createSdkCalls = createSdkCalls,
            )
            val registry = CjSdkRegistryImpl(
                detectorProvider = { detector },
                backgroundExecutor = { task -> backgroundTasks += task },
            )

            registry.loadState(
                CjSdkRegistryState(
                    sdkPaths = mutableMapOf("CangJie-1.1.3-cjnative" to sdkHome.toString()),
                    sdkMetadata = mutableMapOf(
                        "CangJie-1.1.3-cjnative" to CjSdkMetadataState(
                            name = "CangJie 1.1.3 (cjnative) - x86_64-w64-mingw32",
                            versionText = "1.1.3",
                            targetPlatform = "x86_64-w64-mingw32",
                            type = "cjnative",
                            cjcLastModifiedMillis = oldFingerprint.lastModifiedMillis,
                            cjcFileSize = oldFingerprint.fileSize,
                        ),
                    ),
                ),
            )

            assertEquals(0, createSdkCalls.get(), "指纹变化时也不应在 loadState 中同步启动子进程")
            assertEquals(1, backgroundTasks.size)

            backgroundTasks.single().invoke()
            assertEquals("1.2.0", registry.getSdk("CangJie-1.1.3-cjnative")?.version?.semver?.parsedVersion)
        } finally {
            sdkHome.toFile().deleteRecursively()
        }
    }

    @Test
    fun `stale sdks are probed in independent background tasks and transient timeout does not poison cache`() {
        val sdk105 = createFakeSdkHome("cjc-1.0.5".toByteArray())
        val sdk113 = createFakeSdkHome("cjc-1.1.3".toByteArray())
        try {
            val probeCounts = mutableMapOf<Path, Int>()
            val backgroundTasks = mutableListOf<() -> Unit>()
            var fail113 = true
            val detector = object : CjSdkDetector {
                override val requiredExecutables: List<String> = listOf("cjc")
                override fun isValidSdk(homePath: Path): Boolean = Files.isDirectory(homePath.resolve("bin"))
                override fun detectVersion(homePath: Path): CangJieSdkVersion? = createSdk(homePath, null)?.version
                override fun checkRequiredExecutables(homePath: Path): List<String> = emptyList()
                override fun createSdk(homePath: Path, customName: String?): CjSdk {
                    probeCounts[homePath] = (probeCounts[homePath] ?: 0) + 1
                    if (homePath == sdk113 && fail113) {
                        // 模拟冷启动 cjc --version 超时：返回 isValid=false, version=null
                        return CjSdk(
                            id = "CangJie-Unknown",
                            name = "CangJie SDK (Unknown)",
                            homePath = homePath,
                            version = null,
                            isValid = false,
                        )
                    }
                    val ver = if (homePath == sdk105) {
                        CangJieSdkVersion(SemVer("1.0.5", 1, 0, 5), "x86_64-w64-mingw32", "cjnative")
                    } else {
                        CangJieSdkVersion(SemVer("1.1.3", 1, 1, 3), "x86_64-w64-mingw32", "cjnative")
                    }
                    return CjSdk(
                        id = "CangJie-${ver.semver}-${ver.type}",
                        name = customName ?: "CangJie ${ver.semver} (${ver.type}) - ${ver.targetPlatform}",
                        homePath = homePath,
                        version = ver,
                        isValid = true,
                    )
                }
            }

            val registry = CjSdkRegistryImpl(
                detectorProvider = { detector },
                backgroundExecutor = { task -> backgroundTasks += task },
            )
            registry.loadState(
                CjSdkRegistryState(
                    sdkPaths = linkedMapOf(
                        "CangJie-1.0.5-cjnative" to sdk105.toString(),
                        "CangJie-1.1.3-cjnative" to sdk113.toString(),
                    ),
                ),
            )

            assertEquals(2, backgroundTasks.size, "多个陈旧 SDK 应独立派发并行后台探测任务")
            backgroundTasks.forEach { it.invoke() }

            // 1.0.5 成功探测并写入元数据
            assertEquals("1.0.5", registry.getSdk("CangJie-1.0.5-cjnative")?.version?.semver?.parsedVersion)
            // 1.1.3 瞬时超时绝不能用 `CangJie SDK (Unknown)` / `isValid=false` 毒化缓存
            val sdkAfterTimeout = registry.getSdk("CangJie-1.1.3-cjnative")
            assertNotNull(sdkAfterTimeout)
            assertTrue(sdkAfterTimeout.isValid, "结构健康 SDK 在后台探测瞬时超时时不得被毒化为 isValid=false")
            assertEquals("CangJie-1.1.3-cjnative", sdkAfterTimeout.name)

            // 后续用户重新选择该路径（registerSdkPath）应自动触发 refreshSdk 自愈拿到 1.1.3
            fail113 = false
            val healed = registry.registerSdkPath(sdk113)
            assertNotNull(healed)
            assertTrue(healed.isValid)
            assertEquals("1.1.3", healed.version?.semver?.parsedVersion)
            assertEquals("1.1.3", registry.getSdk("CangJie-1.1.3-cjnative")?.version?.semver?.parsedVersion)
            assertEquals(2, probeCounts[sdk113], "registerSdkPath 应对缺失版本的已注册条目重新探测自愈")
        } finally {
            sdk105.toFile().deleteRecursively()
            sdk113.toFile().deleteRecursively()
        }
    }

    private fun createFakeSdkHome(cjcBytes: ByteArray): Path {
        val home = Files.createTempDirectory("cangjie-sdk-registry-cache-test")
        val binDir = home.resolve("bin").createDirectories()
        val cjcFile = binDir.resolve(if (SystemInfo.isWindows) "cjc.exe" else "cjc")
        cjcFile.writeBytes(cjcBytes)
        cjcFile.toFile().setExecutable(true)
        return home
    }

    private class FakeSdkDetector(
        private val version: CangJieSdkVersion,
        private val createSdkCalls: AtomicInteger,
    ) : CjSdkDetector {
        override val requiredExecutables: List<String> = listOf("cjc")

        override fun isValidSdk(homePath: Path): Boolean =
            Files.isDirectory(homePath.resolve("bin"))

        override fun detectVersion(homePath: Path): CangJieSdkVersion {
            createSdkCalls.incrementAndGet()
            return version
        }

        override fun createSdk(homePath: Path, customName: String?): CjSdk {
            createSdkCalls.incrementAndGet()
            return CjSdk(
                id = "CangJie-${version.semver}-${version.type}",
                name = customName ?: "CangJie ${version.semver} (${version.type}) - ${version.targetPlatform}",
                homePath = homePath,
                version = version,
                isValid = true,
            )
        }

        override fun checkRequiredExecutables(homePath: Path): List<String> = emptyList()
    }
}
