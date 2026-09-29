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
 *
 * The use of this source code is governed by the Apache License 2.0,
 * which allows users to freely use, modify, and distribute the code,
 * provided they adhere to the terms of the license.
 *
 * The software is provided "as-is", and the authors are not responsible for
 * any damages or issues arising from its use.
 *
 */

package org.cangnova.cangjie.ide

import org.cangnova.cangjie.icon.CangJieBaseResourcesIcons
import org.cangnova.cangjie.icon.CangJieIconProviderService
import javax.swing.Icon

/**
 * IDE 侧的仓颉文件类型图标服务。
 *
 * 前端 `psi` 模块的 [CangJieIconProviderService] 是抽象服务，其内置兜底实现
 * （`CompilerCangJieFileIconProviderService`）的 `getFileIcon()` / `getBuiltInFileIcon()`
 * 恒返回 `null`；而 `CangJieFileType.getIcon()` 正是通过 `getInstance().getFileIcon()`
 * 取图标。前端无法感知 IDE 侧图标资源，因此必须由宿主在 plugin.xml 中注册本实现，
 * 否则项目视图、编辑器标签页、导航栏等处的仓颉文件图标会全部缺失。
 *
 * 另注：前端 `CangJieBuiltInFileType.getIcon()` 目前直接写死为 `null`，并未走
 * `getBuiltInFileIcon()`；`.cjo` 图标需待前端改造后才由 [getBuiltInFileIcon] 生效。
 */
class CangJieFileIconProviderService : CangJieIconProviderService() {

    /** `.cj` / `.cj.d` 文件图标。 */
    override fun getFileIcon(): Icon = CangJieBaseResourcesIcons.CangJieFile

    /** `.cjo` 等编译产物文件图标。 */
    override fun getBuiltInFileIcon(): Icon = CangJieBaseResourcesIcons.CangJie
}
