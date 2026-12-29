/*
 * Copyright 2026 LinQingYing. and contributors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.cangnova.cangjie.macro.references

import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import org.cangnova.cangjie.idea.references.CjSimpleNameReference
import org.cangnova.cangjie.name.Name
import org.cangnova.cangjie.name.FqName
import org.cangnova.cangjie.lexer.CjTokens
import org.cangnova.cangjie.psi.CjImportAlias
import org.cangnova.cangjie.psi.CjImportItem
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjMacroDeclaration
import org.cangnova.cangjie.psi.CjMacroExpression
import org.cangnova.cangjie.psi.CjNameReferenceExpression
import org.cangnova.cangjie.psi.CjPsiUtil
import org.cangnova.cangjie.references.CangJiePsiReferenceProviderContributor

/** 把宏 callee 名称 PSI 接入仓颉统一引用服务，使光标引用查找与宏语法节点对齐。 */
class CjMacroReferenceProvider : CangJiePsiReferenceProviderContributor<CjNameReferenceExpression> {
    override val elementClass: Class<CjNameReferenceExpression>
        get() = CjNameReferenceExpression::class.java

    override val referenceProvider: CangJiePsiReferenceProviderContributor.ReferenceProvider<CjNameReferenceExpression>
        get() = CangJiePsiReferenceProviderContributor.ReferenceProvider { referenceExpression ->
            val macroExpression = referenceExpression.macroExpressionOrNull()
            if (macroExpression == null || referenceExpression.macroReferenceName() == null) {
                emptyList()
            } else {
                listOf(CjMacroCallReference(referenceExpression, macroExpression))
            }
        }
}

/** 宏调用引用以光标实际命中的 callee 名称为宿主，并按仓颉 macro-import 语义解析。 */
private class CjMacroCallReference(
    expression: CjNameReferenceExpression,
    private val macroExpression: CjMacroExpression,
) : CjSimpleNameReference(expression) {
    private val macroName: String = requireNotNull(expression.macroReferenceName())

    override val resolvesByNames: Collection<Name>
        get() {
            val targets = resolveTargetElements().filterIsInstance<CjMacroDeclaration>().toSet()
            return buildSet {
                add(Name.identifier(macroName))
                targets.mapNotNullTo(this) { it.name?.let(Name::identifier) }
                MacroDeclarationIndex.allVisible(macroExpression.project)
                    .asSequence()
                    .filter { it.declaration in targets }
                    .mapTo(this) { Name.identifier(it.visibleFqName.shortName().asString()) }
            }
        }

    override fun getCanonicalText(): String = expression.text

    override fun getRangeInElement(): TextRange = TextRange(0, expression.textLength)

    override fun canBeReferenceTo(candidateTarget: PsiElement): Boolean = when (candidateTarget) {
        is CjMacroDeclaration -> true
        is CjImportAlias -> getImportAlias()?.let { alias ->
            alias == candidateTarget || alias.manager.areElementsEquivalent(alias, candidateTarget)
        } == true
        else -> false
    }

    override fun getImportAlias(): CjImportAlias? {
        val targets = resolveTargetElements().filterIsInstance<CjMacroDeclaration>().toSet()
        if (targets.isEmpty()) return null

        val visibleMacros = MacroDeclarationIndex.allVisible(expression.project)
            .filter { it.declaration in targets }
        return macroExpression.containingCjFile.importDirectivesItem
            .filterIsInstance<CjImportItem>()
            .firstOrNull { item ->
                val importedFqName = item.importedFqName ?: return@firstOrNull false
                item.isValidImport &&
                    !item.isAllUnder &&
                    item.alias != null &&
                    item.aliasName == expression.referencedName &&
                    visibleMacros.any { visibleMacro ->
                        visibleMacro.visibleFqName == importedFqName &&
                            (item.organizationName == null || visibleMacro.organizationName == item.organizationName)
                    }
            }
            ?.alias
    }

    override fun resolveTargetElements(): Collection<PsiElement> =
        resolveMacroDeclarations(
            file = macroExpression.containingCjFile,
            sourceName = expression.text,
            expectedParameterCount = if (macroExpression.attr != null) 2 else 1,
        )
}

/** PSI callee 与 token-only 嵌套调用复用同一组织名、别名和导入查询，不创建替代 PSI。 */
internal fun resolveMacroDeclarations(
    file: CjFile,
    sourceName: String,
    expectedParameterCount: Int? = null,
): List<CjMacroDeclaration> {
    val referenceText = normalizeMacroReference(sourceName)
    val macroName = referenceText.substringAfterLast('.')
    val imports = file.importDirectivesItem.filterIsInstance<CjImportItem>()
    val indexNames = buildSet {
        add(macroName)
        if (!referenceText.contains('.')) {
            imports.asSequence()
                .filter { it.isValidImport && it.aliasName == referenceText && !it.isAllUnder }
                .mapNotNull { it.importedFqName?.shortName()?.asString() }
                .forEach { add(it) }
        }
    }
    val candidates = MacroDeclarationIndex.allVisible(file.project)
        .filter { it.visibleFqName.shortName().asString() in indexNames }
    val matched = candidates.filter { candidate ->
        if (!candidate.declaration.isPublicMacroPackageDeclaration()) return@filter false
        val macroFqName = candidate.visibleFqName
        val packageName = macroFqName.parent()
        val declarationIsInCallPackage = candidate.declaration.isDefinedInSameMacroPackage(file)

        if (declarationIsInCallPackage) {
            referenceText == candidate.declaration.name ||
                referenceText == candidate.declaration.fqName?.asString() ||
                referenceText == macroFqName.asString()
        } else if (referenceText.contains('.')) {
            isQualifiedMacroTarget(
                file,
                referenceText,
                packageName,
                macroFqName,
                macroName,
                candidate.organizationName,
            )
        } else {
            isImportedMacroTarget(imports, referenceText, packageName, macroFqName, candidate.organizationName)
        }
    }.map { it.declaration }

    // 仓颉宏支持按是否带属性参数重载（1 参数无属性宏 vs 2 参数属性宏）：
    // 若存在与当前调用形态参数个数匹配的宏重载，精确收敛到该重载，避免 @Test 等双重载宏多目标歧义。
    if (expectedParameterCount != null && matched.size > 1) {
        val arityMatched = matched.filter { it.valueParameters.size == expectedParameterCount }
        if (arityMatched.isNotEmpty()) {
            return arityMatched
        }
    }
    return matched
}

private fun isQualifiedMacroTarget(
    file: CjFile,
    referenceText: String,
    packageName: FqName,
    macroFqName: FqName,
    macroName: String,
    organizationName: Name?,
): Boolean {
    if (referenceText == macroFqName.asString()) {
        if (organizationName == null) return true
        return file.importDirectivesItem
            .filterIsInstance<CjImportItem>()
            .any { item ->
                item.isValidImport &&
                    item.organizationName == organizationName &&
                    item.aliasName == null &&
                    item.importedFqName == packageName
            }
    }

    val parts = referenceText.split('.')
    if (parts.size != 2 || parts.last() != macroName) return false
    return file.importDirectivesItem
        .filterIsInstance<CjImportItem>()
        .any { item ->
            item.isValidImport &&
                item.organizationName == organizationName &&
                !item.isAllUnder &&
                item.aliasName == parts.first() &&
                item.importedFqName == packageName
        }
}

private fun isImportedMacroTarget(
    imports: List<CjImportItem>,
    referenceName: String,
    packageName: FqName,
    macroFqName: FqName,
    organizationName: Name?,
): Boolean = imports.any { item ->
    if (!item.isValidImport ||
        (item.organizationName != null && item.organizationName != organizationName)
    ) return@any false
    val importedName = item.importedFqName ?: return@any false
    if (item.isAllUnder) {
        importedName == packageName
    } else {
        importedName == macroFqName && (item.aliasName ?: importedName.shortName().asString()) == referenceName
    }
}

/** Qualified macro callee 的最后一个 identifier 才是宏名；NameReference 的 name 不是路径解析器。 */
private fun CjNameReferenceExpression.macroReferenceName(): String? =
    text.substringAfterLast('.')
        .let(CjPsiUtil::unquoteIdentifier)
        .takeIf(String::isNotEmpty)

/** 只有宏表达式直接持有的 callee PSI 才由宏引用 provider 处理。 */
private fun CjNameReferenceExpression.macroExpressionOrNull(): CjMacroExpression? =
    (parent as? CjMacroExpression)?.takeIf { it.referenceExpression === this }

private fun normalizeMacroReference(referenceText: String): String =
    referenceText.split('.').joinToString(".", transform = CjPsiUtil::unquoteIdentifier)

internal fun CjMacroDeclaration.isPublicMacroPackageDeclaration(): Boolean =
    hasModifier(CjTokens.PUBLIC_KEYWORD) && containingCjFile.packageDirective?.isMacroPackage == true

/** 宏定义与调用包的身份包含组织名；重导出包名不能替代原始声明包名。 */
internal fun CjMacroDeclaration.isDefinedInSameMacroPackage(file: CjFile): Boolean {
    val declarationPackage = containingCjFile.packageDirective ?: return false
    val callPackage = file.packageDirective ?: return false
    return declarationPackage.isMacroPackage &&
        containingCjFile.packageFqName == file.packageFqName &&
        declarationPackage.organizationName == callPackage.organizationName
}
