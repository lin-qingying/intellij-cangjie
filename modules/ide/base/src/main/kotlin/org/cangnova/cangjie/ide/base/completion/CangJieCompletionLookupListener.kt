package org.cangnova.cangjie.ide.base.completion

import com.intellij.codeInsight.lookup.Lookup
import com.intellij.codeInsight.lookup.LookupEvent
import com.intellij.codeInsight.lookup.LookupListener
import com.intellij.codeInsight.lookup.LookupManagerListener
import org.cangnova.cangjie.ide.completion.impl.shared.insert.CompletionSelectionContext

/**
 * 把 IntelliJ lookup 选择时序接入仓颉补全插入校验。
 *
 * 监听器随活动 lookup 挂载和移除；只有带仓颉快照的代码补全候选会触发版本校验，
 * 因而不会改变重构、模板或其它插件候选的插入行为。
 */
class CangJieCompletionLookupListener : LookupManagerListener {
    private val lookupListener = object : LookupListener {
        override fun beforeItemSelected(event: LookupEvent): Boolean {
            val lookup = event.lookup
            if (!lookup.isCompletion) return true
            val item = event.item ?: return true
            return CompletionSelectionContext.beforeItemSelected(
                item,
                lookup.editor.document,
            )
        }
    }

    override fun activeLookupChanged(oldLookup: Lookup?, newLookup: Lookup?) {
        if (oldLookup === newLookup) return
        oldLookup?.removeLookupListener(lookupListener)
        newLookup?.addLookupListener(lookupListener)
    }
}
