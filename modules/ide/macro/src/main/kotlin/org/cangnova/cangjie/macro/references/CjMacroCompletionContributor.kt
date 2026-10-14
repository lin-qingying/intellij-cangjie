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

import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionProvider
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.completion.InsertHandler
import com.intellij.codeInsight.completion.InsertionContext
import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.patterns.PlatformPatterns
import com.intellij.util.ProcessingContext
import org.cangnova.cangjie.ImportPath
import org.cangnova.cangjie.name.FqName
import org.cangnova.cangjie.psi.CjFile
import org.cangnova.cangjie.psi.CjImportItem
import org.cangnova.cangjie.psi.CjPsiFactory
import org.cangnova.cangjie.lexer.CjTokens
import com.intellij.psi.PsiDocumentManager

/** 在宏名位置提供可见公共宏，并在插入时维护宏包 wildcard import。 */
class CjMacroCompletionContributor : CompletionContributor() {
    init {
        extend(
            CompletionType.BASIC,
            PlatformPatterns.psiElement(),
            object : CompletionProvider<CompletionParameters>() {
                override fun addCompletions(
                    parameters: CompletionParameters,
                    context: ProcessingContext,
                    result: CompletionResultSet,
                ) {
                    val file = parameters.originalFile as? CjFile ?: return
                    val namePrefix = macroNamePrefix(parameters) ?: return
                    val macros = MacroDeclarationIndex.allVisible(parameters.position.project)

                    macros.asSequence()
                        .filter { it.declaration.isPublicMacroPackageDeclaration() }
                        .filter { visible ->
                            val fqName = visible.visibleFqName
                            val name = fqName.shortName().asString().takeIf { it.startsWith(namePrefix) }
                            name != null && !visible.declaration.isDefinedInSameMacroPackage(file)
                        }
                        .distinctBy { it.visibleFqName to it.organizationName }
                        .forEach { visible ->
                            val declaration = visible.declaration
                            val fqName = visible.visibleFqName
                            val name = fqName.shortName().asString()
                            val packageName = fqName.parent()
                            val packageLabel = visible.organizationName?.let { "${it.asString()}::${packageName.asString()}" }
                                ?: packageName.asString()
                            result.addElement(
                                LookupElementBuilder.create(declaration, name)
                                    .withTailText("  $packageLabel", true)
                                    .withInsertHandler(
                                        MacroImportInsertHandler(packageName, visible.organizationName, visible.visibleFqName),
                                    ),
                            )
                        }
                }
            },
        )
    }
}

private fun macroNamePrefix(parameters: CompletionParameters): String? {
    val file = parameters.originalFile
    val offset = parameters.offset
    if (offset <= 0 || offset > file.textLength) return null

    val prefix = file.text.substring(0, offset)
    val atOffset = prefix.lastIndexOf('@')
    if (atOffset < 0) return null
    val atToken = file.findElementAt(atOffset) ?: return null
    if (atToken.node.elementType != CjTokens.AT) return null

    val typedName = prefix.substring(atOffset + 1)
    if (typedName.any { !it.isLetterOrDigit() && it != '_' }) return null
    return typedName
}

private class MacroImportInsertHandler(
    private val macroPackage: FqName,
    private val organizationName: org.cangnova.cangjie.name.Name?,
    private val macroFqName: FqName,
) : InsertHandler<LookupElement> {
    override fun handleInsert(context: InsertionContext, item: LookupElement) {
        val file = context.file as? CjFile ?: return
        PsiDocumentManager.getInstance(context.project).commitDocument(context.document)
        MacroImportEditor.addWildcardImport(file, macroPackage, organizationName, macroFqName)
    }
}

/** 通过上游 PSI 工厂构造 import，且不重复添加已覆盖该宏的导入。 */
internal object MacroImportEditor {
    fun hasEquivalentImport(
        file: CjFile,
        macroPackage: FqName,
        organizationName: org.cangnova.cangjie.name.Name?,
        macroFqName: FqName,
    ): Boolean = file.importDirectivesItem.filterIsInstance<CjImportItem>().any { item ->
        item.isValidImport && item.organizationName == organizationName &&
            ((item.isAllUnder && item.importedFqName == macroPackage) ||
                (!item.isAllUnder && item.importedFqName == macroFqName && item.aliasName == null))
    }

    fun addWildcardImport(
        file: CjFile,
        macroPackage: FqName,
        organizationName: org.cangnova.cangjie.name.Name?,
        macroFqName: FqName,
    ) {
        if (hasEquivalentImport(file, macroPackage, organizationName, macroFqName)) return

        val factory = CjPsiFactory(file.project)
        val directive = factory.createImportDirective(
            ImportPath(macroPackage, isAllUnder = true, alias = null, organizationName = organizationName),
        )
        val importList = file.importList
        if (importList == null) {
            val anchor = file.packageDirective ?: file.featuresDirective ?: file.firstChild
            val separator = factory.createWhiteSpace("\n")
            file.addAfter(separator, anchor)
            file.addAfter(directive, separator)
            return
        }

        val lastImport = importList.imports.lastOrNull()
        if (lastImport == null) {
            importList.add(directive)
        } else {
            val separator = factory.createWhiteSpace("\n")
            importList.addAfter(separator, lastImport)
            importList.addAfter(directive, separator)
        }
    }
}
