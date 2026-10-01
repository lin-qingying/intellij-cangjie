package org.cangnova.cangjie.test

import com.intellij.psi.PsiManager
import com.intellij.testFramework.LightVirtualFile
import org.cangnova.cangjie.analysis.decompiled.psi.CangJieDecompiledFileViewProviderFactory
import org.cangnova.cangjie.lang.CangJieLanguage
import org.cangnova.cangjie.lang.declarations.CangJieBuiltInFileType
import kotlin.test.assertEquals as assertEqualsKt
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * 锁定 `.cjo` view provider 工厂的降级契约：读取类失败（截断内容、`!isValid`）时不再抛异常。
 *
 * 该工厂位于平台 `FileManagerImpl.createFileViewProvider` 调用链中且没有 catch，
 * 任何异常都会打断 `openFilesOnStartup` / `CodeFoldingNecromancer` 的标签页恢复，
 * 这正是 §2 里 105 次 `IllegalStateException` 的落点。这里覆盖两个静默失败出口：
 *
 * - 出口 2：`contentsToByteArray()` 拿到的是空内容，flatbuffers 根表解析失败；
 * - 出口 4：VFS 刷新瞬间 `file.isValid == false`，`readSafely` 直接返回 null。
 */
class CangJieDecompiledFileViewProviderFactoryTest : CangJieLightPlatformCodeInsightFixtureTestCase() {
    /**
     * 头部读不出包名的 `.cjo`（这里是空内容）必须得到一个不产出 PSI 的 provider，而不是异常。
     */
    fun testUnreadableHeaderYieldsEmptyProviderInsteadOfException() {
        val file = LightVirtualFile("broken.cjo", CangJieBuiltInFileType, "")

        val provider = CangJieDecompiledFileViewProviderFactory()
            .createFileViewProvider(file, CangJieLanguage, PsiManager.getInstance(project), false)

        assertEqualsKt(file, provider.virtualFile)
        assertNull(provider.getPsi(CangJieLanguage), "unreadable `.cjo` must not produce a decompiled PSI file")
        assertEqualsKt("", provider.contents.toString(), "unreadable `.cjo` must degrade to empty text")
    }

    /**
     * `!isValid` 的 `.cjo`（VFS 刷新瞬间的标签页恢复）同样只降级，不抛异常。
     */
    fun testInvalidFileYieldsEmptyProviderInsteadOfException() {
        val file = object : LightVirtualFile("stale.cjo", CangJieBuiltInFileType, "") {
            override fun isValid(): Boolean = false
        }

        val provider = CangJieDecompiledFileViewProviderFactory()
            .createFileViewProvider(file, null, PsiManager.getInstance(project), false)

        assertNotNull(provider)
        assertNull(provider.getPsi(CangJieLanguage), "invalid `.cjo` must not produce a decompiled PSI file")
    }
}