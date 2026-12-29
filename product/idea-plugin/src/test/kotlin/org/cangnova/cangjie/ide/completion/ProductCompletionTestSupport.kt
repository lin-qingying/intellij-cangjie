package org.cangnova.cangjie.ide.completion

import com.intellij.codeInsight.completion.CodeCompletionHandlerBase
import com.intellij.codeInsight.completion.CompletionPhase
import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.completion.impl.CompletionServiceImpl
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import org.cangnova.cangjie.ide.references.awaitMacroSnapshotRefresh
import org.cangnova.cangjie.psi.CjFile

/**
 * 宏快照及索引准备完成后，按真实 IDE 的后台补全协议计算候选和执行自动插入。
 * 等待平台进入候选完成或插入完成阶段，同时派发 EDT 事件，让游离副本的宏发布继续执行。
 */
internal fun CodeInsightTestFixture.completeAfterAnalysisReady(
    type: CompletionType = CompletionType.BASIC,
    invocationCount: Int = 1,
): Array<LookupElement>? {
    awaitMacroSnapshotRefresh(file as CjFile)
    CodeCompletionHandlerBase.createHandler(type, true, false, false)
        .invokeCompletion(project, editor, invocationCount)
    PlatformTestUtil.waitWithEventsDispatching(
        "等待产品补全计算和自动插入完成",
        {
            val phase = CompletionServiceImpl.completionPhase
            phase === CompletionPhase.NoCompletion ||
                phase is CompletionPhase.ItemsCalculated || phase is CompletionPhase.ZombiePhase
        },
        100,
    )
    return LookupManager.getActiveLookup(editor)?.items?.toTypedArray()
}
