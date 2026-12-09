package org.cangnova.cangjie.macro.service

import com.intellij.psi.util.PsiTreeUtil
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjMacroExpression

/** 光标只选实际 PSI 的最近宏 owner；没有宏时不从文件内其它调用恢复目标。 */
internal fun CjFile.macroExpressionAtOffset(offset: Int): CjMacroExpression? {
    if (offset !in 0 until textLength) return null
    val element = findElementAt(offset) ?: return null
    return PsiTreeUtil.getParentOfType(element, CjMacroExpression::class.java)
}
