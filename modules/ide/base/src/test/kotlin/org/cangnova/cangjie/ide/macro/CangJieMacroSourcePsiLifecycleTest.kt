@file:OptIn(org.cangnova.cangjie.analysis.api.CaPlatformInterface::class)

package org.cangnova.cangjie.ide.macro

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.impl.PsiManagerImpl
import com.intellij.psi.impl.file.impl.FileManagerImpl
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiDocumentManager
import org.cangnova.cangjie.analysis.api.platform.declarations.CangJieFileBasedDeclarationProvider
import org.cangnova.cangjie.analysis.low.level.api.cfir.file.builder.LLCfirSourcePsiGeneration
import org.cangnova.cangjie.analysis.low.level.api.cfir.file.builder.LLCfirSourcePsiInvalidatedException
import org.cangnova.cangjie.name.CallableId
import org.cangnova.cangjie.name.ClassId
import org.cangnova.cangjie.name.FqName
import org.cangnova.cangjie.name.Name
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.test.CangJieLightPlatformCodeInsightFixtureTestCase
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 使用正式 FileManagerImpl.forceReload 撤销当前 provider，原 VirtualFile 与源码 bytes 保持不变。 */
class CangJieMacroSourcePsiLifecycleTest : CangJieLightPlatformCodeInsightFixtureTestCase() {
    fun testPhysicalSourceDeclarationProviderRestoresCurrentPsiWithoutTextChanges() {
        val oldFile = configureCangJieByText("package sourcegeneration\nclass Owner {}\nfunc target(): Int64 { return 42 }") as CjFile
        assertTrue(oldFile.isPhysical)
        val oldProvider = oldFile.viewProvider
        val virtualFile = requireNotNull(oldFile.virtualFile)
        val bytes = virtualFile.contentsToByteArray()
        val provider = ReadAction.compute<CangJieFileBasedDeclarationProvider, RuntimeException> {
            CangJieFileBasedDeclarationProvider(oldFile)
        }
        val classId = ClassId(FqName("sourcegeneration"), Name.identifier("Owner"))
        val callableId = CallableId(FqName("sourcegeneration"), Name.identifier("target"))
        val oldClass = provider.getAllClassesByClassId(classId).single()
        val oldFunction = provider.getTopLevelFunctions(callableId).single()
        reloadProvider(virtualFile)
        ReadAction.run<RuntimeException> {
            val current = requireNotNull(PsiManager.getInstance(project).findFile(virtualFile)) as CjFile
            assertNotSame(oldFile, current)
            assertNotSame(oldProvider, current.viewProvider)
            assertTrue(bytes.contentEquals(virtualFile.contentsToByteArray()))
            assertSame(current, provider.cangjieFile)
            assertSame(current, provider.findFilesForFacadeByPackage(FqName("sourcegeneration")).single())
            val currentClass = provider.getAllClassesByClassId(classId).single()
            val currentFunction = provider.getTopLevelFunctions(callableId).single()
            assertNotSame(oldClass, currentClass)
            assertNotSame(oldFunction, currentFunction)
            assertSame(current, currentClass.containingFile)
            assertSame(current, currentFunction.containingFile)
            assertTrue(currentClass.isValid && currentFunction.isValid)
            assertEquals(setOf("sourcegeneration"), provider.computePackageNames())
        }
    }

    fun testProviderGenerationChangeRevokesTheWholeMacroInputBeforeLeafAccess() {
        val oldFile = configureCangJieByText("package sourcegeneration\nfunc target(): Int64 { return 42 }") as CjFile
        assertTrue(oldFile.isPhysical)
        val oldProvider = oldFile.viewProvider
        val virtualFile = requireNotNull(oldFile.virtualFile)
        val bytes = virtualFile.contentsToByteArray()
        val generation = ReadAction.compute<LLCfirSourcePsiGeneration, RuntimeException> {
            LLCfirSourcePsiGeneration.capture(listOf(oldFile))
        }
        assertTrue(generation.isCurrent())
        reloadProvider(virtualFile)
        var leafWasRead = false
        assertFailsWith<LLCfirSourcePsiInvalidatedException> {
            ReadAction.run<RuntimeException> {
                generation.requireCurrent()
                leafWasRead = true
                oldFile.declarations.first().text
            }
        }
        assertFalse(leafWasRead, "失效 generation 必须在读取旧 IDENTIFIER leaf 之前退出")
        val fresh = ReadAction.compute<LLCfirSourcePsiGeneration, RuntimeException> {
            val current = requireNotNull(PsiManager.getInstance(project).findFile(virtualFile)) as CjFile
            assertNotSame(oldFile, current)
            assertNotSame(oldProvider, current.viewProvider)
            assertTrue(bytes.contentEquals(virtualFile.contentsToByteArray()))
            LLCfirSourcePsiGeneration.capture(listOf(current))
        }
        assertTrue(fresh.isCurrent())
        assertNotSame(generation.files.single(), fresh.files.single())
    }

    fun testNonPhysicalSourceCopiesKeepTheirOwnProviderInsteadOfRestoringPhysicalOriginal() {
        val physical = configureCangJieByText("package sourcegeneration\nclass Owner {}") as CjFile
        val copy = physical.copy() as CjFile
        assertFalse(copy.isPhysical)
        val provider = CangJieFileBasedDeclarationProvider(copy)
        val id = ClassId(FqName("sourcegeneration"), Name.identifier("Owner"))
        assertSame(copy, provider.cangjieFile)
        assertSame(copy, provider.getAllClassesByClassId(id).single().containingFile)
        assertNotSame(physical, provider.getAllClassesByClassId(id).single().containingFile)
    }

    fun testASecondFileProviderChangeRevokesAnAlreadyPartiallyReadCohort() {
        val first = configureCangJieByText("package sourcegeneration\nfunc first(): Int64 { return 40 }") as CjFile
        val second = myFixture.addFileToProject("second.cj", "package sourcegeneration\nfunc second(): Int64 { return 2 }") as CjFile
        assertTrue(first.isPhysical && second.isPhysical)
        val firstVirtualFile = requireNotNull(first.virtualFile)
        val secondVirtualFile = requireNotNull(second.virtualFile)
        val firstProvider = first.viewProvider
        val secondProvider = second.viewProvider
        val firstBytes = firstVirtualFile.contentsToByteArray()
        val secondBytes = secondVirtualFile.contentsToByteArray()
        val cohort = ReadAction.compute<LLCfirSourcePsiGeneration, RuntimeException> {
            LLCfirSourcePsiGeneration.capture(listOf(first, second))
        }
        ReadAction.run<RuntimeException> {
            cohort.requireCurrent()
            assertTrue(first.text.contains("return 40"))
        }
        reloadProvider(secondVirtualFile)
        ReadAction.run<RuntimeException> {
            val manager = PsiManager.getInstance(project)
            val currentFirst = requireNotNull(manager.findFile(firstVirtualFile)) as CjFile
            val currentSecond = requireNotNull(manager.findFile(secondVirtualFile)) as CjFile
            assertSame(first, currentFirst)
            assertSame(firstProvider, currentFirst.viewProvider)
            assertNotSame(second, currentSecond)
            assertNotSame(secondProvider, currentSecond.viewProvider)
            assertTrue(firstBytes.contentEquals(firstVirtualFile.contentsToByteArray()))
            assertTrue(secondBytes.contentEquals(secondVirtualFile.contentsToByteArray()))
        }
        var secondFileWasRead = false
        assertFailsWith<LLCfirSourcePsiInvalidatedException> {
            ReadAction.run<RuntimeException> {
                cohort.requireCurrent()
                secondFileWasRead = true
                second.text
            }
        }
        assertFalse(secondFileWasRead, "逐文件读访问不能保留较早的树并拼入另一个 generation")
        val currentCohort = ReadAction.compute<LLCfirSourcePsiGeneration, RuntimeException> {
            val currentSecond = requireNotNull(PsiManager.getInstance(project).findFile(secondVirtualFile)) as CjFile
            LLCfirSourcePsiGeneration.capture(listOf(first, currentSecond))
        }
        assertTrue(currentCohort.isCurrent())
    }

    /** 在实际 file manager 中退役 provider；源码内容与 VirtualFile 身份保留。 */
    private fun reloadProvider(virtualFile: VirtualFile) {
        ApplicationManager.getApplication().runWriteAction {
            val fileManager = (PsiManager.getInstance(project) as PsiManagerImpl).fileManager as FileManagerImpl
            fileManager.forceReload(virtualFile)
        }
    }

    fun testMacroContentLeaseExpiresWhileStructureIdentityLeaseAllowsInBlockReanalysis() {
        val file = configureCangJieByText("package sourcegeneration\nfunc target(): Int64 { return 40 }") as CjFile
        val macroLease = ReadAction.compute<LLCfirSourcePsiGeneration, RuntimeException> {
            LLCfirSourcePsiGeneration.capture(listOf(file))
        }
        val structureLease = ReadAction.compute<LLCfirSourcePsiGeneration, RuntimeException> {
            LLCfirSourcePsiGeneration.capture(listOf(file), compareModificationStamps = false)
        }
        val provider = file.viewProvider
        WriteCommandAction.runWriteCommandAction(project) {
            val manager = PsiDocumentManager.getInstance(project)
            val document = requireNotNull(manager.getDocument(file))
            val offset = document.text.indexOf("40")
            document.replaceString(offset, offset + 2, "42")
            manager.commitDocument(document)
        }
        assertSame(provider, file.viewProvider)
        assertTrue(structureLease.isCurrent(), "同 provider 的 in-block 修改仍由现有 declaration invalidation 处理")
        assertFalse(macroLease.isCurrent(), "宏构造的旧内容输入必须撤销")
        assertFailsWith<LLCfirSourcePsiInvalidatedException> { macroLease.requireCurrent() }
    }
}
