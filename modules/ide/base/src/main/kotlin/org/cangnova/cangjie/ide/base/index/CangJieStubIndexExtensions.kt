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

import com.intellij.psi.stubs.StringStubIndexExtension
import com.intellij.psi.stubs.StubIndexKey
import org.cangnova.cangjie.psi.CjDeclaration
import org.cangnova.cangjie.psi.CjElement
import org.cangnova.cangjie.psi.CjTypeAlias
import org.cangnova.cangjie.psi.CjTypeStatement

/**
 * 索引扩展：把 [CangJieStubIndexKeys] 的键接到平台的字符串 stub 索引上。
 *
 * 形如「一个类一个文件」是平台的既有形状（`StringStubIndexExtension` 一族），
 * 这里不抽象公共基类：四个类的差异只有键，多一层间接反而让注册 XML 与键对不上号。
 */
class CangJieTopLevelClassLikeIndex : StringStubIndexExtension<CjElement>() {
    override fun getKey(): StubIndexKey<String, CjElement> = CangJieStubIndexKeys.TOP_LEVEL_CLASS_LIKE

    override fun getVersion(): Int = CangJieStubIndexKeys.VERSION
}

/** 顶层类型别名索引。 */
class CangJieTopLevelTypeAliasIndex : StringStubIndexExtension<CjElement>() {
    override fun getKey(): StubIndexKey<String, CjElement> = CangJieStubIndexKeys.TOP_LEVEL_TYPE_ALIAS

    override fun getVersion(): Int = CangJieStubIndexKeys.VERSION
}

/** 顶层可调用（函数 / 属性 / 宏）索引。 */
class CangJieTopLevelCallableIndex : StringStubIndexExtension<CjElement>() {
    override fun getKey(): StubIndexKey<String, CjElement> = CangJieStubIndexKeys.TOP_LEVEL_CALLABLE

    override fun getVersion(): Int = CangJieStubIndexKeys.VERSION
}

/** 顶层宏声明专用索引。 */
class CangJieTopLevelMacroIndex : StringStubIndexExtension<CjDeclaration>() {
    override fun getKey(): StubIndexKey<String, CjDeclaration> = CangJieStubIndexKeys.TOP_LEVEL_MACRO

    override fun getVersion(): Int = CangJieStubIndexKeys.VERSION
}

/** 枚举构造器索引。 */
class CangJieEnumConstructorIndex : StringStubIndexExtension<CjElement>() {
    override fun getKey(): StubIndexKey<String, CjElement> = CangJieStubIndexKeys.ENUM_CONSTRUCTOR

    override fun getVersion(): Int = CangJieStubIndexKeys.VERSION
}

/** 超类型反查索引：超类型短名 -> 声明该超类型的类/接口/结构体/枚举/`extend`。 */
class CangJieSuperTypeIndex : StringStubIndexExtension<CjTypeStatement>() {
    override fun getKey(): StubIndexKey<String, CjTypeStatement> = CangJieStubIndexKeys.SUPER_TYPE

    override fun getVersion(): Int = CangJieStubIndexKeys.VERSION
}

/** 类型别名反查索引：展开右值类型短名 -> `CjTypeAlias`。 */
class CangJieTypeAliasByExpansionIndex : StringStubIndexExtension<CjTypeAlias>() {
    override fun getKey(): StubIndexKey<String, CjTypeAlias> = CangJieStubIndexKeys.TYPE_ALIAS_BY_EXPANSION

    override fun getVersion(): Int = CangJieStubIndexKeys.VERSION
}
