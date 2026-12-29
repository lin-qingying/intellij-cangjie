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
import org.cangnova.cangjie.psi.CjElement
import org.cangnova.cangjie.psi.CjTypeAlias
import org.cangnova.cangjie.psi.CjTypeStatement
import org.cangnova.cangjie.analysis.api.platform.index.CaSymbolIndexNameFilter

/**
 * 仓颉**宿主符号索引**的键（任务 6.6②，方案见 `design-6.6-persistent-symbol-index.md`）。
 *
 * 四个语义键与 `CaSymbolIndexEntryKind` 一一对应；宏专用键供 IDE 宏解析使用。
 * 名称发现键记录短前缀和至多三个字符的子串；查询直接定位键，不枚举其它项目/库的名称。
 * 包名、完整名字和所属类型从命中的声明/绑定叶子读取，宏专用键仍保存宏的原始短名。
 *
 * **只收顶层**：嵌套与局部声明不进索引（它们不该作为跨包候选被召回，13.1 的裁剪面）。
 */
object CangJieStubIndexKeys {
    /**
     * 索引版本。
     *
     * **任何影响「键 → 元素」映射的改动（写侧钩子语义、短名口径、键的增删）都必须 +1**：
     * [CangJieStubIndexService.stubIndexVersion] 会把此版本号同步并入 `CjFileElementType.getStubVersion()`
     * 与 `.cjo` binary stub builder 版本，确保平台重建二级 StubIndex 时同步重索引存量未编辑文件。
     */
    const val VERSION: Int = 6

    /** 类、结构体、接口、枚举等类状顶层声明。 */
    val TOP_LEVEL_CLASS_LIKE: StubIndexKey<String, CjElement> =
        StubIndexKey.createIndexKey("cangjie.toplevel.classlike")

    /** 顶层类型别名。 */
    val TOP_LEVEL_TYPE_ALIAS: StubIndexKey<String, CjElement> =
        StubIndexKey.createIndexKey("cangjie.toplevel.typealias")

    /** 顶层函数、属性与宏（`CaSymbolIndexEntryKind.CALLABLE` 的三类）。 */
    val TOP_LEVEL_CALLABLE: StubIndexKey<String, CjElement> =
        StubIndexKey.createIndexKey("cangjie.toplevel.callable")

    /** 顶层宏声明；与普通可调用声明分开，避免 completion 扫描所有函数和属性。 */
    val TOP_LEVEL_MACRO: StubIndexKey<String, CjDeclaration> =
        StubIndexKey.createIndexKey("cangjie.toplevel.macro")

    /** 枚举构造器（枚举值）。 */
    val ENUM_CONSTRUCTOR: StubIndexKey<String, CjElement> =
        StubIndexKey.createIndexKey("cangjie.enumconstructor")

    /** 超类型短名 -> 声明该超类型的类/接口/结构体/枚举/`extend`（用于快速查找子类与重写实现）。 */
    val SUPER_TYPE: StubIndexKey<String, CjTypeStatement> =
        StubIndexKey.createIndexKey("cangjie.supertype")

    /** 类型别名右值展开短名 -> `CjTypeAlias`（用于展开 `type Alias = Base` 别名继承链）。 */
    val TYPE_ALIAS_BY_EXPANSION: StubIndexKey<String, CjTypeAlias> =
        StubIndexKey.createIndexKey("cangjie.typealias.expansion")

    /** 完整前缀匹配由查询端复验；短名称片段只负责在持久索引中缩小候选。 */
    internal fun discoveryKeys(name: String): Set<String> = buildSet {
        add("all")
        for (length in 1..minOf(3, name.length)) {
            add("p:" + name.take(length))
            name.windowed(length).forEach { add("s:$it") }
        }
    }

    @OptIn(org.cangnova.cangjie.analysis.api.CaPlatformInterface::class)
    internal fun discoveryQueryKey(filter: CaSymbolIndexNameFilter): String = when {
        filter.prefix.isEmpty() -> "all"
        filter.prefix.length <= 3 && !filter.isRepeatedInvocation -> "p:" + filter.prefix
        else -> "s:" + filter.prefix.take(3)
    }
}
