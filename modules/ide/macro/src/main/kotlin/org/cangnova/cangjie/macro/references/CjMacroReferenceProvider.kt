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
import org.cangnova.cangjie.idea.references.CjSimpleReference
import org.cangnova.cangjie.name.Name
import org.cangnova.cangjie.name.FqName
import org.cangnova.cangjie.psi.CjImportItem
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjMacroDeclaration
import org.cangnova.cangjie.psi.CjMacroExpression
import org.cangnova.cangjie.psi.CjPsiUtil
import org.cangnova.cangjie.lexer.CjTokens
import org.cangnova.cangjie.references.CangJiePsiReferenceProviderContributor

/** 把宏表达式的 callee 接入仓颉统一引用服务。 */
class CjMacroReferenceProvider : CangJiePsiReferenceProviderContributor<CjMacroExpression> {
    override val elementClass: Class<CjMacroExpression>
        get() = CjMacroExpression::class.java

    override val referenceProvider: CangJiePsiReferenceProviderContributor.ReferenceProvider<CjMacroExpression>
        get() = CangJiePsiReferenceProviderContributor.ReferenceProvider { expression ->
            if (expression.macroReferenceName() == null) {
                emptyList()
            } else {
                listOf(CjMacroCallReference(expression))
            }
        }
}

/** 宏调用引用以宏表达式为宿主，范围精确覆盖 callee，解析按仓颉 macro-import 语义裁剪。 */
private class CjMacroCallReference(
    expression: CjMacroExpression,
) : CjSimpleReference<CjMacroExpression>(expression) {
    private val macroName: String = requireNotNull(expression.macroReferenceName())

    override val resolvesByNames: Collection<Name>
        get() {
            val targets = resolveTargetElements().filterIsInstance<CjMacroDeclaration>().toSet()
            return buildSet {
                add(Name.identifier(macroName))
                targets.mapNotNullTo(this) { it.name?.let(Name::identifier) }
                MacroDeclarationIndex.allVisible(expression.project)
                    .asSequence()
                    .filter { it.declaration in targets }
                    .mapTo(this) { Name.identifier(it.visibleFqName.shortName().asString()) }
            }
        }

    override fun getCanonicalText(): String = expression.referenceExpression?.text.orEmpty()

    override fun getRangeInElement(): TextRange {
        val reference = requireNotNull(expression.referenceExpression)
        return reference.textRange.shiftRight(-expression.textRange.startOffset)
    }

    override fun canBeReferenceTo(candidateTarget: PsiElement): Boolean = candidateTarget is CjMacroDeclaration

    override fun resolveTargetElements(): Collection<PsiElement> {
        val file = expression.containingCjFile
        val referenceText = expression.referenceExpression?.text?.let(::normalizeMacroReference) ?: return emptyList()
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
        val candidates = MacroDeclarationIndex.allVisible(expression.project)
            .filter { it.visibleFqName.shortName().asString() in indexNames }
        return candidates.filter { candidate ->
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
    }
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
private fun CjMacroExpression.macroReferenceName(): String? =
    referenceExpression?.text?.substringAfterLast('.')?.let(CjPsiUtil::unquoteIdentifier)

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
