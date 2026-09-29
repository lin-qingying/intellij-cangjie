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

import com.intellij.openapi.application.ApplicationManager
import org.cangnova.cangjie.icon.CangJieBaseResourcesIcons
import org.cangnova.cangjie.icon.CangJieIconProviderService
import org.cangnova.cangjie.lang.CangJieFileType
import org.cangnova.cangjie.lang.declarations.CangJieDeclarationFileType
import org.cangnova.cangjie.test.CangJieLightPlatformCodeInsightFixtureTestCase
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * 仓颉文件类型图标注册回归测试。
 *
 * 背景：`CangJieFileType.getIcon()` 依赖前端 `psi` 包下的 `CangJieIconProviderService`，
 * 一旦宿主注册的是同名不同包的另一个类，图标会落到恒返回 `null` 的兜底实现，
 * 项目视图中的 `.cj` 文件图标即消失。
 */
class CangJieFileIconRegistrationTest : CangJieLightPlatformCodeInsightFixtureTestCase() {

    /** 宿主必须注册前端 psi 包下的服务接口，而不是 ide 包下的同名类。 */
    fun testPsiIconProviderServiceIsRegistered() {
        val service = ApplicationManager.getApplication().getService(CangJieIconProviderService::class.java)
        assertNotNull(service, "CangJieIconProviderService(psi) 未注册，CangJieFileType.getIcon() 将返回 null")
        assert(service is CangJieFileIconProviderService) {
            "注册的图标服务不是 CangJieFileIconProviderService，而是 ${service::class.java.name}"
        }
        assertEquals(CangJieBaseResourcesIcons.CangJieFile, service.getFileIcon())
        assertEquals(CangJieBaseResourcesIcons.CangJie, service.getBuiltInFileIcon())
    }

    /** `.cj` 与 `.cj.d` 的文件类型图标都必须非空。 */
    fun testFileTypeIconsAreNotNull() {
        assertNotNull(CangJieFileType.INSTANCE.icon, ".cj 文件图标缺失")
        assertNotNull(CangJieDeclarationFileType.icon, ".cj.d 文件图标缺失")
    }
}
