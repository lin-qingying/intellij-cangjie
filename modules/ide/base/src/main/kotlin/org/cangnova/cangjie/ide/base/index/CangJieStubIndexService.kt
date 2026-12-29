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
package org.cangnova.cangjie.ide.base.index

import com.intellij.psi.stubs.IndexSink
import com.intellij.psi.stubs.NamedStub
import com.intellij.psi.stubs.PsiFileStub
import com.intellij.psi.stubs.StubElement
import com.intellij.psi.stubs.StubIndexKey
import org.cangnova.cangjie.psi.CjElement
import org.cangnova.cangjie.psi.psiUtil.extractExpandedShortName
import org.cangnova.cangjie.psi.psiUtil.extractIndexedSuperTypeShortNames
import org.cangnova.cangjie.psi.stubs.CangJieClassStub
import org.cangnova.cangjie.psi.stubs.CangJieEnumConstructorStub
import org.cangnova.cangjie.psi.stubs.CangJieEnumStub
import org.cangnova.cangjie.psi.stubs.CangJieExtendStub
import org.cangnova.cangjie.psi.stubs.CangJieInterfaceStub
import org.cangnova.cangjie.psi.stubs.CangJieMacroStub
import org.cangnova.cangjie.psi.stubs.CangJieMainFunctionStub
import org.cangnova.cangjie.psi.stubs.CangJieNamedFunctionStub
import org.cangnova.cangjie.psi.stubs.CangJiePropertyStub
import org.cangnova.cangjie.psi.stubs.CangJieStructStub
import org.cangnova.cangjie.psi.stubs.CangJieTypeAliasStub
import org.cangnova.cangjie.psi.stubs.CangJieTypeStatementStub
import org.cangnova.cangjie.psi.stubs.CangJieVariableStub
import org.cangnova.cangjie.psi.stubs.CangJieBindingPatternStub
import org.cangnova.cangjie.psi.stubs.CangJieTypePatternStub
import org.cangnova.cangjie.psi.stubs.CangJieVarOrEnumPatternStub
import org.cangnova.cangjie.psi.stubs.elements.StubIndexService

/**
 * 宿主符号索引的**写侧**（任务 6.6② 的 S2）。
 *
 * 前端已经把钩子接好了：`psi` 的 [StubIndexService] 是**全空实现**的开放类，每个 stub 元素类型的
 * `indexStub(stub, sink)` 都会调它的 `indexXxx`，取用端还有 `NO_INDEX` 兜底。
 * 本类只做一件事：把**顶层声明**的短名写进 [CangJieStubIndexKeys] 的四个键。
 *
 * 三条边界：
 * 1. **只写顶层**：嵌套与局部声明不进索引——它们不该作为跨包候选被召回；
 * 2. **不写成员**：`indexFieldVariable` / `indexParameter` 不覆写，模式叶子必须有顶层变量 owner，
 *    成员候选由作用域路径负责；
 * 3. **不吞异常**：名称取不到就跳过该元素，绝不让整份文件因为一个元素而失去索引且没有任何观测。
 *
 * `extend` 块内的声明同样不进索引（`indexExtend` 不覆写）：extend 成员按作用域语义只有在
 * extend 可见处才成立，走索引召回会把它们变成全局名字。
 */
class CangJieStubIndexService : StubIndexService() {
    override val stubIndexVersion: Int
        get() = CangJieStubIndexKeys.VERSION

    override fun indexClass(stub: CangJieClassStub, sink: IndexSink) {
        indexTopLevelDeclaration(stub, sink, CangJieStubIndexKeys.TOP_LEVEL_CLASS_LIKE)
        indexSuperTypes(stub, sink)
    }

    override fun indexStruct(stub: CangJieStructStub, sink: IndexSink) {
        indexTopLevelDeclaration(stub, sink, CangJieStubIndexKeys.TOP_LEVEL_CLASS_LIKE)
        indexSuperTypes(stub, sink)
    }

    override fun indexEnum(stub: CangJieEnumStub, sink: IndexSink) {
        indexTopLevelDeclaration(stub, sink, CangJieStubIndexKeys.TOP_LEVEL_CLASS_LIKE)
        indexSuperTypes(stub, sink)
    }

    override fun indexInterface(stub: CangJieInterfaceStub, sink: IndexSink) {
        indexTopLevelDeclaration(stub, sink, CangJieStubIndexKeys.TOP_LEVEL_CLASS_LIKE)
        indexSuperTypes(stub, sink)
    }

    /**
     * `extend` 声明不进入顶层名称发现键，但带 `<:` 接口列表的 `extend` 必须写入 `SUPER_TYPE` 反查索引，
     * 以便查找接口实现与重写方法时能够召回 `extend T <: I`。
     */
    override fun indexExtend(stub: CangJieExtendStub, sink: IndexSink) {
        indexSuperTypes(stub, sink)
    }

    override fun indexTypeAlias(stub: CangJieTypeAliasStub, sink: IndexSink) {
        indexTopLevelDeclaration(stub, sink, CangJieStubIndexKeys.TOP_LEVEL_TYPE_ALIAS)
        stub.extractExpandedShortName()?.let { expandedShortName ->
            sink.occurrence(CangJieStubIndexKeys.TYPE_ALIAS_BY_EXPANSION, expandedShortName)
        }
    }

    /** 将类型声明或 `extend` 的全部规范化超类型短名写入 `SUPER_TYPE` 反查索引。 */
    private fun indexSuperTypes(stub: CangJieTypeStatementStub<*>, sink: IndexSink) {
        for (superShortName in stub.extractIndexedSuperTypeShortNames()) {
            sink.occurrence(CangJieStubIndexKeys.SUPER_TYPE, superShortName)
        }
    }

    override fun indexFunction(stub: CangJieNamedFunctionStub, sink: IndexSink) =
        indexTopLevelDeclaration(stub, sink, CangJieStubIndexKeys.TOP_LEVEL_CALLABLE)

    override fun indexMainFunction(stub: CangJieMainFunctionStub, sink: IndexSink) =
        indexTopLevelDeclaration(stub, sink, CangJieStubIndexKeys.TOP_LEVEL_CALLABLE)

    override fun indexMacroFunction(stub: CangJieMacroStub, sink: IndexSink) {
        indexTopLevelDeclaration(stub, sink, CangJieStubIndexKeys.TOP_LEVEL_CALLABLE)
        if (stub.isTopLevelStub()) stub.name?.let { sink.occurrence(CangJieStubIndexKeys.TOP_LEVEL_MACRO, it) }
    }

    /**
     * 顶层 `let` / `var` 也属 `CALLABLE`（契约把「顶层函数、属性与宏」归在同一类）。
     */
    override fun indexProperty(stub: CangJiePropertyStub, sink: IndexSink) =
        indexTopLevelDeclaration(stub, sink, CangJieStubIndexKeys.TOP_LEVEL_CALLABLE)

    override fun indexBindingPattern(stub: CangJieBindingPatternStub, sink: IndexSink) = indexPatternLeaf(stub, sink)

    override fun indexTypePattern(stub: CangJieTypePatternStub, sink: IndexSink) = indexPatternLeaf(stub, sink)

    override fun indexVarOrEnumPattern(stub: CangJieVarOrEnumPatternStub, sink: IndexSink) = indexPatternLeaf(stub, sink)

    /** 只有顶层变量的名字叶子参与名称发现；枚举模式标签和局部声明由语义作用域负责。 */
    private fun indexPatternLeaf(stub: NamedStub<*>, sink: IndexSink) {
        val owner = generateSequence(stub.parentStub) { it.parentStub }
            .firstOrNull { it is CangJieVariableStub } as? CangJieVariableStub ?: return
        if (!owner.isTopLevel()) return
        val name = stub.name?.takeUnless { it == "_" } ?: return
        indexDiscoveryName(sink, CangJieStubIndexKeys.TOP_LEVEL_CALLABLE, name)
    }

    /**
     * 枚举构造器是**枚举的成员**：只要所属枚举是顶层，它就是跨包可召回的顶层名字。
     */
    override fun indexEnumConstructor(stub: CangJieEnumConstructorStub, sink: IndexSink) {
        // 构造器与枚举之间还隔着枚举体一层（实测 parentStub 是体桩而不是枚举桩），
        // 因此按「向上找到最近的类型声明桩，要求**它**顶层」判定，而不是看直接父桩。
        val owner = generateSequence(stub.parentStub) { it.parentStub }
            .firstOrNull { it is CangJieTypeStatementStub<*> }
            ?: return
        if (!owner.isTopLevelStub()) return
        val name = stub.name ?: return
        indexDiscoveryName(sink, CangJieStubIndexKeys.ENUM_CONSTRUCTOR, name)
    }

    /**
     * 把一个顶层声明的短名写进指定键。
     *
     * 非顶层（父桩不是文件桩）或没有名字的元素**直接跳过**：这是裁剪，不是失败。
     */
    private fun indexTopLevelDeclaration(
        stub: StubElement<*>,
        sink: IndexSink,
        key: StubIndexKey<String, CjElement>,
    ) {
        if (!stub.isTopLevelStub()) return
        val name = (stub as? NamedStub<*>)?.name ?: return
        indexDiscoveryName(sink, key, name)
    }

    /** 写入与短前缀/重复触发子串规则同源的有限名称片段键。 */
    private fun indexDiscoveryName(sink: IndexSink, key: StubIndexKey<String, CjElement>, name: String) {
        CangJieStubIndexKeys.discoveryKeys(name).forEach { sink.occurrence(key, it) }
    }

    /**
     * 父桩是**文件桩**即顶层。
     *
     * 用 `PsiFileStub` 而不是具体文件桩类型：文件桩的元素类型是 `IStubFileElementType`（不是
     * `IStubElementType`），按具体类型判会漏掉（本仓在 stub/AST 一致性诊断里踩过同一类坑）。
     */
    private fun StubElement<*>.isTopLevelStub(): Boolean = parentStub is PsiFileStub<*>
}
