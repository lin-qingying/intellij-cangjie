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

/**
 * 索引扩展：把 [CangJieStubIndexKeys] 的键接到平台的字符串 stub 索引上。
 *
 * 形如「一个类一个文件」是平台的既有形状（`StringStubIndexExtension` 一族），
 * 这里不抽象公共基类：四个类的差异只有键，多一层间接反而让注册 XML 与键对不上号。
 */
class CangJieTopLevelClassLikeIndex : StringStubIndexExtension<CjDeclaration>() {
    override fun getKey(): StubIndexKey<String, CjDeclaration> = CangJieStubIndexKeys.TOP_LEVEL_CLASS_LIKE

    override fun getVersion(): Int = CangJieStubIndexKeys.VERSION
}

/** 顶层类型别名索引。 */
class CangJieTopLevelTypeAliasIndex : StringStubIndexExtension<CjDeclaration>() {
    override fun getKey(): StubIndexKey<String, CjDeclaration> = CangJieStubIndexKeys.TOP_LEVEL_TYPE_ALIAS

    override fun getVersion(): Int = CangJieStubIndexKeys.VERSION
}

/** 顶层可调用（函数 / 属性 / 宏）索引。 */
class CangJieTopLevelCallableIndex : StringStubIndexExtension<CjDeclaration>() {
    override fun getKey(): StubIndexKey<String, CjDeclaration> = CangJieStubIndexKeys.TOP_LEVEL_CALLABLE

    override fun getVersion(): Int = CangJieStubIndexKeys.VERSION
}

/** 顶层宏声明专用索引。 */
class CangJieTopLevelMacroIndex : StringStubIndexExtension<CjDeclaration>() {
    override fun getKey(): StubIndexKey<String, CjDeclaration> = CangJieStubIndexKeys.TOP_LEVEL_MACRO

    override fun getVersion(): Int = CangJieStubIndexKeys.VERSION
}

/** 枚举构造器索引。 */
class CangJieEnumConstructorIndex : StringStubIndexExtension<CjDeclaration>() {
    override fun getKey(): StubIndexKey<String, CjDeclaration> = CangJieStubIndexKeys.ENUM_CONSTRUCTOR

    override fun getVersion(): Int = CangJieStubIndexKeys.VERSION
}
