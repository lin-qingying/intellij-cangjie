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
import org.cangnova.cangjie.psi.CjDeclaration
import org.cangnova.cangjie.psi.stubs.CangJieClassStub
import org.cangnova.cangjie.psi.stubs.CangJieEnumConstructorStub
import org.cangnova.cangjie.psi.stubs.CangJieEnumStub
import org.cangnova.cangjie.psi.stubs.CangJieInterfaceStub
import org.cangnova.cangjie.psi.stubs.CangJieMacroStub
import org.cangnova.cangjie.psi.stubs.CangJieMainFunctionStub
import org.cangnova.cangjie.psi.stubs.CangJieNamedFunctionStub
import org.cangnova.cangjie.psi.stubs.CangJiePropertyStub
import org.cangnova.cangjie.psi.stubs.CangJieStructStub
import org.cangnova.cangjie.psi.stubs.CangJieTypeAliasStub
import org.cangnova.cangjie.psi.stubs.CangJieTypeStatementStub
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
 * 2. **不写成员**：`indexFieldVariable` / `indexParameter` / `indexPatternVariable` 一律不覆写，
 *    成员候选由作用域路径负责（成员级索引是另一件事，没有消费方）；
 * 3. **不吞异常**：名称取不到就跳过该元素，绝不让整份文件因为一个元素而失去索引且没有任何观测。
 *
 * `extend` 块内的声明同样不进索引（`indexExtend` 不覆写）：extend 成员按作用域语义只有在
 * extend 可见处才成立，走索引召回会把它们变成全局名字。
 */
class CangJieStubIndexService : StubIndexService() {
    override fun indexClass(stub: CangJieClassStub, sink: IndexSink) =
        indexTopLevelDeclaration(stub, sink, CangJieStubIndexKeys.TOP_LEVEL_CLASS_LIKE)

    override fun indexStruct(stub: CangJieStructStub, sink: IndexSink) =
        indexTopLevelDeclaration(stub, sink, CangJieStubIndexKeys.TOP_LEVEL_CLASS_LIKE)

    override fun indexEnum(stub: CangJieEnumStub, sink: IndexSink) =
        indexTopLevelDeclaration(stub, sink, CangJieStubIndexKeys.TOP_LEVEL_CLASS_LIKE)

    override fun indexInterface(stub: CangJieInterfaceStub, sink: IndexSink) =
        indexTopLevelDeclaration(stub, sink, CangJieStubIndexKeys.TOP_LEVEL_CLASS_LIKE)

    override fun indexTypeAlias(stub: CangJieTypeAliasStub, sink: IndexSink) =
        indexTopLevelDeclaration(stub, sink, CangJieStubIndexKeys.TOP_LEVEL_TYPE_ALIAS)

    override fun indexFunction(stub: CangJieNamedFunctionStub, sink: IndexSink) =
        indexTopLevelDeclaration(stub, sink, CangJieStubIndexKeys.TOP_LEVEL_CALLABLE)

    override fun indexMainFunction(stub: CangJieMainFunctionStub, sink: IndexSink) =
        indexTopLevelDeclaration(stub, sink, CangJieStubIndexKeys.TOP_LEVEL_CALLABLE)

    override fun indexMacroFunction(stub: CangJieMacroStub, sink: IndexSink) {
        indexTopLevelDeclaration(stub, sink, CangJieStubIndexKeys.TOP_LEVEL_CALLABLE)
        indexTopLevelDeclaration(stub, sink, CangJieStubIndexKeys.TOP_LEVEL_MACRO)
    }

    /**
     * 顶层 `let` / `var` 也属 `CALLABLE`（契约把「顶层函数、属性与宏」归在同一类）。
     */
    override fun indexProperty(stub: CangJiePropertyStub, sink: IndexSink) =
        indexTopLevelDeclaration(stub, sink, CangJieStubIndexKeys.TOP_LEVEL_CALLABLE)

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
        sink.occurrence(CangJieStubIndexKeys.ENUM_CONSTRUCTOR, name)
    }

    /**
     * 把一个顶层声明的短名写进指定键。
     *
     * 非顶层（父桩不是文件桩）或没有名字的元素**直接跳过**：这是裁剪，不是失败。
     */
    private fun indexTopLevelDeclaration(
        stub: StubElement<*>,
        sink: IndexSink,
        key: StubIndexKey<String, CjDeclaration>,
    ) {
        if (!stub.isTopLevelStub()) return
        val name = (stub as? NamedStub<*>)?.name ?: return
        sink.occurrence(key, name)
    }

    /**
     * 父桩是**文件桩**即顶层。
     *
     * 用 `PsiFileStub` 而不是具体文件桩类型：文件桩的元素类型是 `IStubFileElementType`（不是
     * `IStubElementType`），按具体类型判会漏掉（本仓在 stub/AST 一致性诊断里踩过同一类坑）。
     */
    private fun StubElement<*>.isTopLevelStub(): Boolean = parentStub is PsiFileStub<*>
}
