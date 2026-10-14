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

import com.intellij.psi.stubs.StubIndexKey
import org.cangnova.cangjie.psi.CjDeclaration

/**
 * 仓颉**宿主符号索引**的键（任务 6.6②，方案见 `design-6.6-persistent-symbol-index.md`）。
 *
 * 四个语义键与 `CaSymbolIndexEntryKind` 一一对应；宏专用键供 IDE 宏解析使用。
 * 键值只放**声明的短名**——包名、所属类型都能从命中元素的 stub/PSI 求出；放进键值只会让
 * 索引变大并增加失效面。
 *
 * **只收顶层**：嵌套与局部声明不进索引（它们不该作为跨包候选被召回，13.1 的裁剪面）。
 */
object CangJieStubIndexKeys {
    /**
     * 索引版本。
     *
     * **任何影响「键 → 元素」映射的改动（写侧钩子语义、短名口径、键的增删）都必须 +1**：
     * 版本是平台重建索引的唯一依据，忘了升级的表现是「候选少或错」而没有任何报错。
     */
    const val VERSION: Int = 2

    /** 类、结构体、接口、枚举等类状顶层声明。 */
    val TOP_LEVEL_CLASS_LIKE: StubIndexKey<String, CjDeclaration> =
        StubIndexKey.createIndexKey("cangjie.toplevel.classlike")

    /** 顶层类型别名。 */
    val TOP_LEVEL_TYPE_ALIAS: StubIndexKey<String, CjDeclaration> =
        StubIndexKey.createIndexKey("cangjie.toplevel.typealias")

    /** 顶层函数、属性与宏（`CaSymbolIndexEntryKind.CALLABLE` 的三类）。 */
    val TOP_LEVEL_CALLABLE: StubIndexKey<String, CjDeclaration> =
        StubIndexKey.createIndexKey("cangjie.toplevel.callable")

    /** 顶层宏声明；与普通可调用声明分开，避免 completion 扫描所有函数和属性。 */
    val TOP_LEVEL_MACRO: StubIndexKey<String, CjDeclaration> =
        StubIndexKey.createIndexKey("cangjie.toplevel.macro")

    /** 枚举构造器（枚举值）。 */
    val ENUM_CONSTRUCTOR: StubIndexKey<String, CjDeclaration> =
        StubIndexKey.createIndexKey("cangjie.enumconstructor")
}
